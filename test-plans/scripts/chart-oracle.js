#!/usr/bin/env node
'use strict';
/*
 * chart-oracle.js: what the report's charts should draw, worked out from a run's results file alone
 * (M-WIR-DISPLAY-01). chart-values.spec.ts holds each chart's drawn series to it.
 *
 * It reads the JTL (and, for a k6 run's timing parts, k6's own CSV) and nothing else: no report.js, no plugin class,
 * no chart data. Each rule is the one WIR's docs write down, with the page that says so:
 *
 *   - a request counts in the second it ended, its start + elapsed, except on Throughput, where it counts in the
 *     second it started (docs/Tutorial/03-Timeline-Tab.md:9-10); a transaction's idle time does not move it
 *     (docs/FEATURES.md:172-178), as JMeter's HTML report reads a results file;
 *   - a second is an epoch second; a coarser view's window is a multiple of its width from the epoch, drawn at its
 *     start; means, percentiles and error rates are weighted by the samples, rates are the window's sum over its
 *     width, Max is the max (03-Timeline-Tab.md:172-178);
 *   - a percentile is JMeter's Aggregate Report's: the first value at which the running count reaches round(n x p)
 *     (StatCalculator.getPercentPoint), the rule R07 holds the Samplers table to, with p as JMeter holds it: the median
 *     at 0.5, the 90, 95 and 99 lines as floats (aggregate_rpt_pct1..3, 90f/100), so at a tie round(35 x 0.9f) is 31;
 *   - the heatmap and the distribution count in eight bins [from, to): 0-50, 50-100, 100-200, 200-500, 500-1K,
 *     1K-2K, 2K-5K, 5K+ (03-Timeline-Tab.md:145; the inventory's WIR-C-017);
 *   - the Error Timeline keeps the first 500 failed samples (05-Errors-Tab.md:71), and the Errors tab counts every
 *     sample but a Transaction Controller's own result, the row whose message reads "Number of samples in
 *     transaction" (05-Errors-Tab.md:100-103, FEATURES.md:305);
 *   - an error's type is JMeter's HTML report's: "code/message", or a failed assertion's message when the code is a
 *     success code (05-Errors-Tab.md:94);
 *   - the Top 5 ranks top-level samplers by P95, highest first (02-Summary-Tab.md:101-112);
 *   - the Compare charts put each run's seconds at elapsed time from that run's first second (06-Compare-Tab.md:56).
 *
 * As a command: node chart-oracle.js <results.jtl> prints the whole-run figures per sampler as JSON.
 *
 * made with love for performance testing
 */
const fs = require('fs');
const zlib = require('zlib');

/* ---------------------------------------------------------------- reading */

/** RFC 4180 CSV: quoted cells, doubled quotes, line breaks inside quotes. */
function parseCsv(text) {
  const rows = [];
  let row = [], cell = '', i = 0, quoted = false;
  if (text.charCodeAt(0) === 0xfeff) i = 1;
  for (; i < text.length; i++) {
    const c = text[i];
    if (quoted) {
      if (c === '"') {
        if (text[i + 1] === '"') { cell += '"'; i++; } else quoted = false;
      } else cell += c;
    } else if (c === '"') quoted = true;
    else if (c === ',') { row.push(cell); cell = ''; }
    else if (c === '\n' || c === '\r') {
      if (c === '\r' && text[i + 1] === '\n') i++;
      row.push(cell); cell = '';
      if (row.length > 1 || row[0] !== '') rows.push(row);
      row = [];
    } else cell += c;
  }
  if (cell !== '' || row.length) { row.push(cell); rows.push(row); }
  return rows;
}

/** A JMeter CSV results file, with its header: one record per row, in the file's order. */
function readJtl(file) {
  const rows = parseCsv(fs.readFileSync(file, 'utf8'));
  const head = rows[0];
  const at = (name) => head.indexOf(name);
  const col = {
    ts: at('timeStamp'), elapsed: at('elapsed'), label: at('label'), code: at('responseCode'),
    message: at('responseMessage'), thread: at('threadName'), success: at('success'),
    failure: at('failureMessage'), bytes: at('bytes'), sent: at('sentBytes'), latency: at('Latency'),
    idle: at('IdleTime'), connect: at('Connect'),
  };
  if (col.ts < 0 || col.elapsed < 0 || col.label < 0) throw new Error(file + ': not a JMeter CSV with a header');
  const num = (r, k) => (col[k] >= 0 && r[col[k]] !== '' && r[col[k]] !== undefined ? Number(r[col[k]]) : 0);
  const str = (r, k) => (col[k] >= 0 && r[col[k]] !== undefined ? r[col[k]] : '');
  return rows.slice(1).map((r, index) => ({
    index,
    ts: num(r, 'ts'), elapsed: num(r, 'elapsed'), idle: num(r, 'idle'), label: str(r, 'label'),
    code: str(r, 'code'), message: str(r, 'message'), thread: str(r, 'thread'),
    success: str(r, 'success') === 'true', failure: str(r, 'failure'),
    bytes: num(r, 'bytes'), sent: num(r, 'sent'), latency: num(r, 'latency'), connect: num(r, 'connect'),
  }));
}

/** The labels a listener in the test plan received (the in-test-plan file: sub-results off), in first-seen order. */
function topLevelLabels(file) {
  const seen = [];
  readJtl(file).forEach((r) => { if (seen.indexOf(r.label) < 0) seen.push(r.label); });
  return seen;
}

/* ---------------------------------------------------------------- rules */

const SECOND = 1000;
const endOf = (r) => r.ts + r.elapsed;
const secondOf = (t) => Math.floor(t / SECOND) * SECOND;
const BIN_EDGES = [50, 100, 200, 500, 1000, 2000, 5000];
const BIN_LABELS = ['0-50', '50-100', '100-200', '200-500', '500-1K', '1K-2K', '2K-5K', '5K+'];
const binOf = (v) => { for (let i = 0; i < BIN_EDGES.length; i++) if (v < BIN_EDGES[i]) return i; return BIN_EDGES.length; };
const javaRound = (x) => Math.floor(x + 0.5);
/* JMeter's percent points: the median as a double, the three lines as floats widened to double */
const LEVEL = { p50: 0.5, p90: Math.fround(0.9), p95: Math.fround(0.95), p99: Math.fround(0.99) };

/** JMeter's StatCalculator.getPercentPoint over a list of values. */
function percentile(values, p) {
  if (!values.length) return 0;
  const sorted = values.slice().sort((a, b) => a - b);
  if (p >= 1) return sorted[sorted.length - 1];
  let target = javaRound(sorted.length * p);
  for (let i = 0; i < sorted.length; i++) {
    target -= 1;
    if (target <= 0) return sorted[i];
  }
  return 0;
}

/** A Transaction Controller's own result, as a results file writes it. */
const isTransaction = (r) => /^Number of samples in transaction/.test(r.message);

/** JMeter's HTML report's error type: "code/message", or the failure message under a success code. */
function errorType(r) {
  const success = /^[23]\d\d$/.test(r.code) || (r.code === '' && r.failure !== '');
  if (success) return r.failure !== '' ? r.failure : 'Assertion failed';
  return r.code + (r.message !== '' ? '/' + r.message : '');
}

/* ---------------------------------------------------------------- figures */

function labelsOf(rows) {
  const out = [];
  rows.forEach((r) => { if (out.indexOf(r.label) < 0) out.push(r.label); });
  return out;
}

/** The seconds the run has: every second a request started or ended in, sorted. */
function runSeconds(rows) {
  const s = new Set();
  rows.forEach((r) => { s.add(secondOf(r.ts)); s.add(secondOf(endOf(r))); });
  return Array.from(s).sort((a, b) => a - b);
}

/** Per sampler, per second it ended in: the requests' figures. */
function bySamplerAndEndSecond(rows) {
  const out = {};
  rows.forEach((r) => {
    const m = out[r.label] || (out[r.label] = new Map());
    const t = secondOf(endOf(r));
    let b = m.get(t);
    if (!b) m.set(t, b = { n: 0, sum: 0, errors: 0, connect: 0, latency: 0, received: 0, sent: 0, values: [] });
    b.n++; b.sum += r.elapsed; b.errors += r.success ? 0 : 1; b.connect += r.connect; b.latency += r.latency;
    b.received += r.bytes; b.sent += r.sent; b.values.push(r.elapsed);
  });
  return out;
}

/** Per sampler, per second it started in: the request count (Throughput). */
function bySamplerAndStartSecond(rows) {
  const out = {};
  rows.forEach((r) => {
    const m = out[r.label] || (out[r.label] = new Map());
    const t = secondOf(r.ts);
    m.set(t, (m.get(t) || 0) + 1);
  });
  return out;
}

/** One sampler's series of one metric, as a Map second -> value: what a 1 s chart draws. */
function series(rows, label, metric) {
  if (metric === 'throughput') return new Map(bySamplerAndStartSecond(rows)[label] || []);
  const m = bySamplerAndEndSecond(rows)[label] || new Map();
  const out = new Map();
  m.forEach((b, t) => {
    let v;
    switch (metric) {
      case 'responseTime': v = b.sum / b.n; break;
      case 'errorRate': v = (b.errors / b.n) * 100; break;
      case 'connectTime': v = b.connect / b.n; break;
      case 'latency': v = b.latency / b.n; break;
      case 'receivedBytes': v = b.received; break;
      case 'sentBytes': v = b.sent; break;
      case 'p50': v = percentile(b.values, LEVEL.p50); break;
      case 'p90': v = percentile(b.values, LEVEL.p90); break;
      case 'p95': v = percentile(b.values, LEVEL.p95); break;
      case 'p99': v = percentile(b.values, LEVEL.p99); break;
      case 'max': v = Math.max.apply(null, b.values); break;
      case 'samples': v = b.n; break;
      default: throw new Error('no rule for metric ' + metric);
    }
    out.set(t, v);
  });
  return out;
}

/** A 1 s series at a coarser granularity: epoch windows drawn at their start, by the metric's rule. */
function coarser(rows, label, metric, widthMs) {
  const perSecond = series(rows, label, metric);
  const weights = metric === 'throughput' ? null : series(rows, label, 'samples');
  const out = new Map();
  const acc = new Map();
  perSecond.forEach((v, t) => {
    const w = Math.floor(t / widthMs) * widthMs;
    const a = acc.get(w) || { sum: 0, weight: 0, max: -Infinity };
    if (metric === 'throughput' || metric === 'receivedBytes' || metric === 'sentBytes') a.sum += v;
    else if (metric === 'max') a.max = Math.max(a.max, v);
    else { const n = weights.get(t); a.sum += v * n; a.weight += n; }
    acc.set(w, a);
  });
  acc.forEach((a, w) => {
    if (metric === 'throughput' || metric === 'receivedBytes' || metric === 'sentBytes') out.set(w, a.sum / (widthMs / SECOND));
    else if (metric === 'max') out.set(w, a.max);
    else out.set(w, a.sum / a.weight);
  });
  return out;
}

/** Per sampler, the whole run: count, mean, P50, P90, P95, P99, Max (the Percentiles Comparison's bars). */
function wholeRun(rows, labels) {
  const out = {};
  (labels || labelsOf(rows)).forEach((label) => {
    const v = rows.filter((r) => r.label === label).map((r) => r.elapsed);
    out[label] = {
      n: v.length, mean: v.reduce((a, b) => a + b, 0) / v.length, errors: rows.filter((r) => r.label === label && !r.success).length,
      p50: percentile(v, LEVEL.p50), p90: percentile(v, LEVEL.p90), p95: percentile(v, LEVEL.p95), p99: percentile(v, LEVEL.p99),
      max: Math.max.apply(null, v),
    };
  });
  return out;
}

/** The Σ Total group: the same five over every request a listener in the plan received. */
function wholeRunTotal(topRows) {
  const v = topRows.map((r) => r.elapsed);
  return { p50: percentile(v, LEVEL.p50), p90: percentile(v, LEVEL.p90), p95: percentile(v, LEVEL.p95), p99: percentile(v, LEVEL.p99), max: Math.max.apply(null, v) };
}

/** Heatmap: second (ended) -> bin -> count, over the samplers named. */
function heatmap(rows, labels) {
  const out = new Map();
  rows.forEach((r) => {
    if (labels && labels.indexOf(r.label) < 0) return;
    const t = secondOf(endOf(r));
    const bins = out.get(t) || new Array(BIN_LABELS.length).fill(0);
    bins[binOf(r.elapsed)]++;
    out.set(t, bins);
  });
  return out;
}

/** Response Time Distribution: per sampler, the count in each bin over the whole run. */
function distribution(rows, label) {
  const bins = new Array(BIN_LABELS.length).fill(0);
  rows.forEach((r) => { if (r.label === label) bins[binOf(r.elapsed)]++; });
  return bins;
}

/** The Error Timeline's records: the first `cap` failed samples in the file's order. */
function keptErrors(rows, cap) {
  return rows.filter((r) => !r.success && !isTransaction(r)).slice(0, cap === undefined ? 500 : cap)
    .map((r) => ({ label: r.label, code: r.code, start: r.ts, end: endOf(r), type: errorType(r) }));
}

/** Every error counted, by type and by sampler (the breakdown charts once the records are cut). */
function errorCounts(rows) {
  const byType = {}, bySampler = {}, byCode = {};
  const failed = rows.filter((r) => !r.success && !isTransaction(r));
  failed.forEach((r) => {
    const t = errorType(r);
    byType[t] = (byType[t] || 0) + 1;
    byCode[r.code] = (byCode[r.code] || 0) + 1;
    bySampler[r.label] = (bySampler[r.label] || 0) + 1;
  });
  return { byType, bySampler, byCode, total: failed.length };
}

/** The Top 5: top-level samplers by P95, highest first; a tie is returned as a group, in no claimed order. */
function topFive(rows, topLabels) {
  const w = wholeRun(rows, topLabels);
  const ranked = topLabels.map((l) => ({ label: l, p95: w[l].p95, mean: w[l].mean, errors: w[l].errors, n: w[l].n }))
    .sort((a, b) => b.p95 - a.p95);
  return ranked;
}

/** The Compare charts: one run's series at elapsed time from its first second. */
function elapsedSeries(rows, label, metric) {
  const first = runSeconds(rows)[0];
  const s = series(rows, label, metric);
  const out = new Map();
  s.forEach((v, t) => out.set(t - first, v));
  return out;
}

/* ---------------------------------------------------------------- k6 */

const K6_PARTS = { blocked: 'http_req_blocked', connecting: 'http_req_connecting', tlsHandshaking: 'http_req_tls_handshaking',
  sending: 'http_req_sending', waiting: 'http_req_waiting', receiving: 'http_req_receiving' };

/** k6's CSV output: per request name, per second the request ended in (k6 stamps a request's metrics at its end,
 *  as test-plans/run-data/tools/k6_to_jtl.py reads it), the mean of each of the six timing parts, each request's part
 *  first kept to the hundredth of a ms, half up, the resolution run data holds timing parts at (18-Run-Data.md:83). */
function k6TimingParts(gzFile) {
  const rows = parseCsv(zlib.gunzipSync(fs.readFileSync(gzFile)).toString('utf8'));
  const head = rows[0];
  const iMetric = head.indexOf('metric_name'), iTime = head.indexOf('timestamp'), iValue = head.indexOf('metric_value'),
    iName = head.indexOf('name');
  const byMetric = {};
  Object.keys(K6_PARTS).forEach((k) => { byMetric[K6_PARTS[k]] = k; });
  const out = {};
  rows.slice(1).forEach((r) => {
    const part = byMetric[r[iMetric]];
    if (!part) return;
    const label = r[iName];
    const t = secondOf(Number(r[iTime]));
    const perLabel = out[label] || (out[label] = {});
    const m = perLabel[part] || (perLabel[part] = new Map());
    const a = m.get(t) || { sum: 0, n: 0 };
    a.sum += javaRound(Number(r[iValue]) * 100) / 100; a.n++;
    m.set(t, a);
  });
  Object.keys(out).forEach((label) => Object.keys(out[label]).forEach((part) => {
    const m = out[label][part];
    m.forEach((a, t) => m.set(t, a.sum / a.n));
  }));
  return out;
}

/* ---------------------------------------------------------------- the response-time axis */

/** The unit a response-time axis names for its largest value (03-Timeline-Tab.md:131-134: under 1,000 ms, then seconds
 *  to 60,000, minutes to 3,600,000, then hours; each edge read as the start of the next range), and its decimals. */
function responseTimeUnit(maxMs) {
  if (maxMs < 1000) return { suffix: 'ms', divisor: 1, decimals: 0 };
  if (maxMs < 60000) return { suffix: 'sec', divisor: 1000, decimals: 1 };
  if (maxMs < 3600000) return { suffix: 'min', divisor: 60000, decimals: 1 };
  return { suffix: 'hr', divisor: 3600000, decimals: 1 };
}

module.exports = {
  parseCsv, readJtl, topLevelLabels, LEVEL, endOf, secondOf, BIN_EDGES, BIN_LABELS, binOf, percentile, errorType, isTransaction, labelsOf,
  runSeconds, bySamplerAndEndSecond, bySamplerAndStartSecond, series, coarser, wholeRun, wholeRunTotal, heatmap,
  distribution, keptErrors, errorCounts, topFive, elapsedSeries, k6TimingParts, responseTimeUnit, K6_PARTS,
};

if (require.main === module) {
  const file = process.argv[2];
  if (!file) { console.error('usage: node chart-oracle.js <results.jtl>'); process.exit(2); }
  console.log(JSON.stringify(wholeRun(readJtl(file)), null, 2));
}
