#!/usr/bin/env node
// Web Insight Report display check: what the Timeline charts actually draw, and screenshots beside JMeter's charts.
//
//   node scripts/jmeter/web-insight-report-display-check.mjs <caseDir> [--granularities=1000,10000,60000] [--no-screenshots] [--no-tooltips]
//                                          [--sample-limit=20000] [--report=<web-insight-report.html>]
//                                          [--jmeter-report-1s=<dir>] [--out=<dir>]
// --report, --jmeter-report-1s and --out name the inputs and the output folder when the run folder is not laid out
// as a campaign case (run-jmeter.sh's Results/jmeter/<plan>/); --out defaults to <caseDir>/comparison/display.
//
// Opens the case's Web Insight Report page in headless Chromium (file:// URL) and reads what every Timeline chart DRAWS
// (echarts.getInstanceByDom(el).getOption().series[*].data). Each drawn point is compared with a value this script
// computes on its own from chartData's per-second arrays, parsed from the HTML file here in Node (not read from the
// page's memory):
//   1. at 1 s granularity every drawn point must equal the per-second value;
//   2. at the default granularity and others, a point drawn at x stands for the window [x - G/2, x + G/2): rates are
//      sum / covered seconds (the window, clipped to the run: first second .. last second + 1 s), means are weighted by
//      the per-second sample counts, Max is the max, Active Threads the plain mean of the seconds in the window. A point
//      whose window holds no data of its own series, a data second no point stands for, and a point past the x axis are
//      reported. Where the drawn value follows one of WIR's own rules instead, the issue names that rule;
//   3. with the Sigma Total checkbox ticked the total lines must equal chartData's totals;
//   4. three points per chart are hovered and the tooltip text must equal the expected value formatted as the page does;
//   5. level C: a screenshot of every WIR Timeline chart at its default view, and of JMeter's matching chart from the
//      case's jmeter-html-report-1s.
// Output: <caseDir>/comparison/display/display-check.json and the PNG files beside it.
// Exit 0: every drawn point correct; 1: issues found; 2: could not run.

import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const ISSUE_LIST_LIMIT = 50;
const startedAt = Date.now();

// ---------------------------------------------------------------- arguments
const argv = process.argv.slice(2);
const options = { granularities: null, screenshots: true, tooltips: true, sampleLimit: 20000, report: null, jmeterReport1s: null, out: null };
let caseDirArgument = null;
for (const a of argv) {
  if (a.startsWith('--granularities=')) options.granularities = a.split('=')[1].split(',').map(Number).filter(n => n > 0);
  else if (a === '--no-screenshots') options.screenshots = false;
  else if (a === '--no-tooltips') options.tooltips = false;
  else if (a.startsWith('--sample-limit=')) options.sampleLimit = Number(a.split('=')[1]) || 20000;
  else if (a.startsWith('--report=')) options.report = a.slice('--report='.length);
  else if (a.startsWith('--jmeter-report-1s=')) options.jmeterReport1s = a.slice('--jmeter-report-1s='.length);
  else if (a.startsWith('--out=')) options.out = a.slice('--out='.length);
  else if (!caseDirArgument) caseDirArgument = a;
}

function couldNotRun(message, extra) {
  console.error('display-check: could not run: ' + message);
  if (extra && extra.outputDir) {
    try {
      fs.mkdirSync(extra.outputDir, { recursive: true });
      fs.writeFileSync(path.join(extra.outputDir, 'display-check.json'), JSON.stringify({
        case_id: extra.caseId || null, could_not_run: message, exit_code: 2,
        seconds: (Date.now() - startedAt) / 1000,
      }, null, 2));
    } catch (e) { /* nothing more to do */ }
  }
  process.exit(2);
}

if (!caseDirArgument) couldNotRun('usage: node scripts/jmeter/web-insight-report-display-check.mjs <caseDir>');
const caseDir = path.resolve(caseDirArgument);
const caseId = path.basename(caseDir);
const outputDir = options.out ? path.resolve(options.out) : path.join(caseDir, 'comparison', 'display');
if (!fs.existsSync(caseDir)) couldNotRun('case folder not found: ' + caseDir);

let reportKind = 'web-insight-report';
let reportPath = options.report ? path.resolve(options.report) : path.join(caseDir, 'web-insight-report', 'web-insight-report.html');
if (!options.report && !fs.existsSync(reportPath)) {
  reportKind = 'web-insight-report-rebuilt';
  reportPath = path.join(caseDir, 'web-insight-report-rebuilt', 'web-insight-report.html');
}
// A report named by --report is the run's own unless it sits in a rebuilt-report folder (run-jmeter.sh keeps it in report/).
if (options.report) reportKind = /rebuilt/.test(path.basename(path.dirname(reportPath))) ? 'web-insight-report-rebuilt' : 'web-insight-report';
if (!fs.existsSync(reportPath)) couldNotRun('no Web Insight Report page in ' + caseDir, { outputDir, caseId });

// ---------------------------------------------------------------- chartData, parsed here from the HTML file
// Inline:   var chartData = "<JSON as a JS string literal>";
// External: var chartData = "{}"; plus a sidecar <script src> holding window.__WIR_DATA__=<JSON>;
function extractChartData(htmlPath) {
  const html = fs.readFileSync(htmlPath, 'utf8');
  const marker = 'var chartData = ';
  const at = html.indexOf(marker);
  if (at < 0) throw new Error('no chartData in ' + htmlPath);
  const from = at + marker.length;
  let data = JSON.parse(html.slice(from, html.indexOf(';\n', from)));
  if (typeof data === 'string') data = JSON.parse(data);
  if (data && typeof data === 'object' && Object.keys(data).length === 0) {
    const tags = html.match(/<script src="([^"]+\.js)"><\/script>/g) || [];
    for (const tag of tags) {
      const src = tag.match(/src="([^"]+)"/)[1];
      if (/echarts/i.test(src)) continue;
      const sidecar = path.join(path.dirname(htmlPath), src);
      if (!fs.existsSync(sidecar)) continue;
      const text = fs.readFileSync(sidecar, 'utf8');
      const prefix = 'window.__WIR_DATA__=';
      if (!text.startsWith(prefix)) continue;
      return JSON.parse(text.slice(prefix.length, text.lastIndexOf(';')).replace(/\["__proto__"\]:/g, '"__proto__":'));
    }
    throw new Error('inline chartData is empty and no sidecar data file was found');
  }
  return data;
}

let chartData;
try { chartData = extractChartData(reportPath); } catch (e) { couldNotRun('chartData: ' + e.message, { outputDir, caseId }); }
const TS = chartData.timestamps || [];
if (TS.length === 0) couldNotRun('chartData has no timestamps', { outputDir, caseId });
const PER_SAMPLER = chartData.perSamplerSeries || {};
const ALL_SAMPLER_NAMES = (chartData.samplers || []).map(s => s.name);
const RUN_START = TS[0];
const RUN_END = TS[TS.length - 1] + 1000;
const TOTAL_NAME = 'Σ Total';

// Expected visible samplers, from chartData alone: every sampler except hiddenSamplers and transaction-controller
// children (the page hides children by default).
const hiddenNames = new Set(Array.isArray(chartData.hiddenSamplers) ? chartData.hiddenSamplers : []);
const childNames = new Set();
for (const children of Object.values(chartData.transactionHierarchy || {})) if (Array.isArray(children)) children.forEach(c => childNames.add(c));
const EXPECTED_VISIBLE = ALL_SAMPLER_NAMES.filter(n => !hiddenNames.has(n) && !childNames.has(n));

// The default granularity rule (research/wir-side-map.md 2.1), from the span of the stored seconds.
function expectedDefaultGranularity() {
  if (TS.length < 2) return 1000;
  const span = TS[TS.length - 1] - TS[0];
  if (span > 7200000) return 600000;
  if (span > 3600000) return 300000;
  if (span > 1800000) return 60000;
  if (span > 900000) return 30000;
  if (span > 300000) return 10000;
  return 1000;
}

// ---------------------------------------------------------------- formatting, as the page formats tooltips
function formatResponseTime(ms) {
  if (ms == null || Number.isNaN(ms)) return '0 ms';
  const abs = Math.abs(ms);
  if (abs < 1000) return Math.round(ms) + ' ms';
  if (abs < 60000) return (ms / 1000).toFixed(2) + 's';
  if (abs < 3600000) return Math.floor(ms / 60000) + 'm ' + Math.round((ms % 60000) / 1000) + 's';
  return Math.floor(ms / 3600000) + 'h ' + Math.round((ms % 3600000) / 60000) + 'm';
}
function formatBytesPerSecond(v) {
  let val = v, unit = 'B/s';
  if (val > 1048576) { val /= 1048576; unit = 'MB/s'; } else if (val > 1024) { val /= 1024; unit = 'KB/s'; }
  return val.toFixed(1) + ' ' + unit;
}
const FORMATTERS = {
  response_time: v => formatResponseTime(v),
  active_threads: v => String(Math.round(v)),
  requests_per_second: v => v.toFixed(1) + '/s',
  error_percent: v => v.toFixed(2) + '%',
  bytes_per_second: v => formatBytesPerSecond(v),
  count: v => String(Math.round(v)),
};
function sameNumber(a, b) {
  if (a == null || b == null) return a == null && b == null;
  return Math.abs(a - b) <= 1e-9 * Math.max(1, Math.abs(a), Math.abs(b));
}
function sameAtDisplay(a, b, format) {
  if (a == null || b == null) return a == null && b == null;
  return FORMATTERS[format](a) === FORMATTERS[format](b);
}
const clock = t => (t == null ? null : new Date(t).toTimeString().slice(0, 8));
const isoTime = t => (t == null ? null : new Date(t).toISOString());
const round6 = v => (v == null || !Number.isFinite(v) ? v : Math.round(v * 1e6) / 1e6);

// ---------------------------------------------------------------- expected series definitions per chart
// A definition knows its per-second value at index i (null when that series had no data in that second) and its
// window value over indices [i0, i1). Every value is computed here from chartData's per-second arrays.
function simpleSeries(name, values, counts, mode, format, extra = {}) {
  const has = i => values && values[i] != null;
  return {
    name, mode, format, ...extra,
    perSecond: i => (has(i) ? values[i] : null),
    hasData: has,
    window(i0, i1, coveredSeconds) {
      let sum = 0, weight = 0, n = 0, max = -Infinity;
      for (let i = i0; i < i1; i++) {
        if (!has(i)) continue;
        const v = values[i];
        n++;
        if (mode === 'wavg') { const w = counts && counts[i] != null ? counts[i] : 1; sum += v * w; weight += w; }
        else { sum += v; if (v > max) max = v; }
      }
      if (n === 0) return null;
      if (mode === 'rate') return sum / coveredSeconds;
      if (mode === 'wavg') return weight > 0 ? sum / weight : 0;
      if (mode === 'max') return max;
      return sum / n; // avg
    },
  };
}

// Connect Time / Latency (excl. Connect) / Processing: the chart's per-second definition (research 2.2, T5) combined
// over the shown samplers, each sampler weighted by its own per-second sample count. Over a window the same weights
// are summed over every second in it.
function breakdownSeries(name, component, names) {
  const perSecondParts = i => {
    let sum = 0, weight = 0;
    for (const s of names) {
      const ps = PER_SAMPLER[s];
      if (!ps) continue;
      const ct = ps.connectTime, lat = ps.latency, rt = ps.responseTime, cnt = ps.throughput;
      if (!ct && !lat) continue;
      const hasC = ct && ct[i] != null, hasL = lat && lat[i] != null, hasE = rt && rt[i] != null;
      if (!hasC && !hasL) continue;
      const w = cnt && cnt[i] != null && cnt[i] > 0 ? cnt[i] : 1;
      const c = hasC ? ct[i] : 0, l = hasL ? lat[i] : 0;
      if (component === 'connect' && hasC) { sum += c * w; weight += w; }
      if (component === 'latency' && hasL) { sum += Math.max(0, l - c) * w; weight += w; }
      if (component === 'processing' && hasE && hasL) { sum += Math.max(0, rt[i] - l) * w; weight += w; }
    }
    return { sum, weight };
  };
  const cache = new Map();
  const parts = i => { if (!cache.has(i)) cache.set(i, perSecondParts(i)); return cache.get(i); };
  return {
    name, mode: 'wavg', format: 'response_time', breakdown: component,
    perSecond: i => { const p = parts(i); return p.weight > 0 ? p.sum / p.weight : null; },
    hasData: i => parts(i).weight > 0,
    window(i0, i1) {
      let sum = 0, weight = 0;
      for (let i = i0; i < i1; i++) { const p = parts(i); sum += p.sum; weight += p.weight; }
      return weight > 0 ? sum / weight : null;
    },
    // WIR's own rule over a window: each second's combined value weighted by ALL samples' count (chartData.throughputs).
    wirRuleWindow(i0, i1) {
      let sum = 0, weight = 0;
      for (let i = i0; i < i1; i++) {
        const p = parts(i);
        if (p.weight <= 0) continue;
        const w = chartData.throughputs && chartData.throughputs[i] != null ? chartData.throughputs[i] : 1;
        sum += (p.sum / p.weight) * w; weight += w;
      }
      return weight > 0 ? sum / weight : null;
    },
  };
}

function summedBytes(metric) {
  const out = new Array(TS.length).fill(0);
  for (const n of ALL_SAMPLER_NAMES) {
    const arr = PER_SAMPLER[n] && PER_SAMPLER[n][metric];
    if (!arr) continue;
    for (let i = 0; i < TS.length; i++) if (arr[i] != null) out[i] += arr[i];
  }
  return out;
}

const CHARTS = [
  { id: 'summary-response-time-chart', chart: 'Summary tab: Response Time Over Time', file: 'summary-response-time-over-time' },
  { id: 'response-time-chart', chart: 'Response Time Over Time', file: 'response-time-over-time' },
  { id: 'throughput-chart', chart: 'Throughput Over Time', file: 'throughput-over-time' },
  { id: 'error-rate-chart', chart: 'Error Rate Over Time', file: 'error-rate-over-time' },
  { id: 'bytes-throughput-chart', chart: 'Bytes Throughput Over Time', file: 'bytes-throughput-over-time' },
  { id: 'connect-latency-chart', chart: 'Connect Time vs Latency vs Processing', file: 'connect-latency-processing' },
  { id: 'response-codes-chart', chart: 'Response Codes Over Time', file: 'response-codes-over-time' },
];

function expectedSeriesFor(chartId, totalTicked) {
  const visible = EXPECTED_VISIBLE;
  const list = [];
  if (chartId === 'summary-response-time-chart' || chartId === 'response-time-chart') {
    for (const n of visible) {
      const ps = PER_SAMPLER[n];
      if (ps && ps.responseTime) list.push(simpleSeries(n, ps.responseTime, ps.throughput, 'wavg', 'response_time'));
    }
    if (totalTicked) list.push(simpleSeries(TOTAL_NAME, chartData.meanResponseTimes, chartData.throughputs, 'wavg', 'response_time', { total: true }));
    if (list.length === 0) list.push(simpleSeries('Mean Response Time', chartData.meanResponseTimes, chartData.throughputs, 'wavg', 'response_time'));
    if ((chartData.activeThreads || []).some(v => v > 0)) list.push(simpleSeries('Active Threads', chartData.activeThreads, null, 'avg', 'active_threads', { threads: true }));
    return { drawn: true, list };
  }
  if (chartId === 'throughput-chart') {
    for (const n of visible) { const ps = PER_SAMPLER[n]; if (ps && ps.throughput) list.push(simpleSeries(n, ps.throughput, null, 'rate', 'requests_per_second')); }
    if (totalTicked) list.push(simpleSeries(TOTAL_NAME, chartData.throughputs, null, 'rate', 'requests_per_second', { total: true }));
    if (list.length === 0) list.push(simpleSeries('Throughput', chartData.throughputs, null, 'rate', 'requests_per_second'));
    return { drawn: true, list };
  }
  if (chartId === 'error-rate-chart') {
    if (!(chartData.errorRates || []).some(v => v > 0)) return { drawn: false, list, why: 'every per-second error rate is 0' };
    for (const n of visible) { const ps = PER_SAMPLER[n]; if (ps && ps.errorRate) list.push(simpleSeries(n, ps.errorRate, ps.throughput, 'wavg', 'error_percent')); }
    if (totalTicked) list.push(simpleSeries(TOTAL_NAME, chartData.errorRates, chartData.throughputs, 'wavg', 'error_percent', { total: true }));
    if (list.length === 0) list.push(simpleSeries('Error Rate', chartData.errorRates, chartData.throughputs, 'wavg', 'error_percent'));
    return { drawn: true, list };
  }
  if (chartId === 'bytes-throughput-chart') {
    for (const n of visible) {
      const ps = PER_SAMPLER[n];
      if (!ps) continue;
      if (ps.receivedBytes) list.push(simpleSeries(n + ' (Recv)', ps.receivedBytes, null, 'rate', 'bytes_per_second'));
      if (ps.sentBytes) list.push(simpleSeries(n + ' (Sent)', ps.sentBytes, null, 'rate', 'bytes_per_second'));
    }
    if (totalTicked) {
      list.push(simpleSeries(TOTAL_NAME + ' (Recv)', summedBytes('receivedBytes'), null, 'rate', 'bytes_per_second', { total: true }));
      list.push(simpleSeries(TOTAL_NAME + ' (Sent)', summedBytes('sentBytes'), null, 'rate', 'bytes_per_second', { total: true }));
    }
    return { drawn: list.length > 0, list, why: list.length ? undefined : 'no bytes series for the shown samplers' };
  }
  if (chartId === 'connect-latency-chart') {
    const names = totalTicked ? ALL_SAMPLER_NAMES : visible;
    const parts = [breakdownSeries('Connect Time', 'connect', names), breakdownSeries('Latency (excl. Connect)', 'latency', names),
      breakdownSeries('Processing (Response)', 'processing', names)];
    parts.forEach(p => { p.total = totalTicked; });
    const any = TS.some((_, i) => parts[0].hasData(i) || parts[1].hasData(i));
    return { drawn: any, list: any ? parts : [], why: any ? undefined : 'no connect or latency data for the shown samplers' };
  }
  if (chartId === 'response-codes-chart') return { drawn: null, list: [], codes: true };
  return { drawn: false, list };
}

// ---------------------------------------------------------------- comparison
function lowerBound(t) { let lo = 0, hi = TS.length; while (lo < hi) { const m = (lo + hi) >> 1; if (TS[m] < t) lo = m + 1; else hi = m; } return lo; }

function newChartResult(chartDef, granularity, totalTicked) {
  return {
    chart: chartDef.chart, chart_element: chartDef.id, granularity_ms: granularity, sigma_total_ticked: totalTicked,
    drawn: true, series_checked: 0, points_checked: 0, points_equal: 0, points_equal_exactly: 0,
    issues_total: 0, issues_by_reason: {}, issues: [], notes: [],
  };
}
function addIssue(result, issue) {
  if (issue.reason === 'other' && !issue.other_kind) {
    const d = issue.detail || '';
    issue.other_kind = d.includes('after the x axis ends') ? 'drawn_past_x_axis_end'
      : d.startsWith('missing_series') ? 'missing_series'
      : d.startsWith('unexpected_series') ? 'unexpected_series'
      : d.includes('before the x axis starts') ? 'drawn_before_x_axis_start'
      : d.includes('drawn windows') ? 'window_overlap'
      : d.startsWith('drawn at') ? 'drawn_at_wrong_second'
      : d.startsWith('chart not drawn') ? 'chart_not_drawn'
      : d.startsWith('chart drawn') ? 'chart_drawn_without_data' : 'unclassified';
    result.other_kinds = result.other_kinds || {};
    result.other_kinds[issue.other_kind] = (result.other_kinds[issue.other_kind] || 0) + 1;
  }
  result.issues_total++;
  result.issues_by_reason[issue.reason] = (result.issues_by_reason[issue.reason] || 0) + 1;
  if (result.issues.length < ISSUE_LIST_LIMIT) result.issues.push(issue);
}

// A deterministic sample of point indices when a chart has more points than the limit.
function sampleIndices(length, stride) {
  if (stride <= 1) return null;
  const keep = [];
  for (let i = 0; i < length; i++) if (i < 3 || i >= length - 3 || i % stride === 0) keep.push(i);
  return keep;
}

// Returns, per series, the expected value of every checked drawn point (used for tooltips).
function compareChart(chartDef, drawnChart, granularity, totalTicked, totals, expectedValues) {
  const result = newChartResult(chartDef, granularity, totalTicked);
  const expected = expectedSeriesFor(chartDef.id, totalTicked);
  if (expected.codes) return compareResponseCodes(chartDef, drawnChart, granularity, totalTicked, result);
  if (!drawnChart.drawn) {
    result.drawn = false;
    result.notes.push('not drawn; the page shows: ' + JSON.stringify(drawnChart.text || ''));
    if (expected.drawn) addIssue(result, { chart: chartDef.chart, series: null, x: null, x_time: null, drawn: null, expected: 'a chart', reason: 'other', detail: 'chart not drawn although chartData has data for it' });
    else result.notes.push('expected not drawn: ' + expected.why);
    return result;
  }
  if (expected.drawn === false) addIssue(result, { chart: chartDef.chart, series: null, x: null, x_time: null, drawn: 'a chart', expected: null, reason: 'other', detail: 'chart drawn although ' + expected.why });

  // Match drawn series to expected ones by name (in order, for repeated names).
  const drawnByName = new Map();
  drawnChart.series.forEach((s, index) => { if (!drawnByName.has(s.name)) drawnByName.set(s.name, []); drawnByName.get(s.name).push({ ...s, index }); });
  const pairs = [];
  for (const def of expected.list) {
    const queue = drawnByName.get(def.name);
    if (!queue || queue.length === 0) {
      addIssue(result, { chart: chartDef.chart, series: def.name, x: null, x_time: null, drawn: null, expected: 'a series', reason: 'other', detail: 'missing_series: chartData calls for this series but the chart does not draw it' });
      continue;
    }
    pairs.push({ def, drawn: queue.shift() });
  }
  for (const [name, rest] of drawnByName) for (const s of rest) addIssue(result, { chart: chartDef.chart, series: name, x: null, x_time: null, drawn: 'a series', expected: null, reason: 'other', detail: 'unexpected_series: drawn but chartData does not call for it' });

  const totalPoints = pairs.reduce((a, p) => a + p.drawn.data.length, 0);
  const stride = totalPoints > options.sampleLimit ? Math.ceil(totalPoints / options.sampleLimit) : 1;
  if (stride > 1) {
    result.sampled = { points_drawn: totalPoints, every_nth_point: stride, plus: 'the first and last 3 points of each series',
      note: 'more than ' + options.sampleLimit + ' drawn points in this chart, so a sample is checked; missing-point detection is off for sampled series' };
  }

  const axisMin = drawnChart.xmin, axisMax = drawnChart.xmax;
  for (const { def, drawn } of pairs) {
    result.series_checked++;
    const values = new Map();
    expectedValues.set(chartDef.id + '|' + drawn.index, values);
    const data = drawn.data;
    // Not an issue (JMeter's charts join their points the same way), recorded for the eye: the line is drawn straight
    // across idle time where two neighbouring drawn points are more than one window apart.
    for (let k = 1; k < data.length; k++) {
      if (data[k][1] == null || data[k - 1][1] == null) continue;
      const gap = data[k][0] - data[k - 1][0];
      if (gap > Math.max(granularity, 1000)) {
        const b = result.lines_drawn_across_idle_time || (result.lines_drawn_across_idle_time = { gaps: 0, longest_seconds: 0, first_at: clock(data[k - 1][0]) });
        b.gaps++; b.longest_seconds = Math.max(b.longest_seconds, gap / 1000);
      }
    }
    const indices = sampleIndices(data.length, stride);
    const pointCount = indices ? indices.length : data.length;
    const issueBase = { chart: chartDef.chart, series: def.name };
    const tally = (ok, okExact, isTotal) => {
      result.points_checked++;
      if (ok) result.points_equal++;
      if (okExact) result.points_equal_exactly++;
      if (isTotal) { totals.checked++; if (ok) totals.equal++; else totals.differs++; }
    };

    if (granularity <= 1000) {
      // Check 1: drawn point k must be [timestamps[k], per-second value k].
      if (data.length !== TS.length) addIssue(result, { ...issueBase, x: null, x_time: null, drawn: data.length + ' points', expected: TS.length + ' points (one per stored second)', reason: data.length < TS.length ? 'missing_point' : 'extra_point', detail: 'point count differs from chartData.timestamps' });
      for (let c = 0; c < pointCount; c++) {
        const k = indices ? indices[c] : c;
        if (k >= TS.length) { tally(false, false, def.total); addIssue(result, { ...issueBase, x: data[k][0], x_time: clock(data[k][0]), drawn: data[k][1], expected: null, reason: 'extra_point', detail: 'point beyond the last stored second' }); continue; }
        const [x, y] = data[k];
        const exp = def.perSecond(k);
        values.set(k, exp);
        if (x !== TS[k]) {
          tally(false, false, def.total);
          addIssue(result, { ...issueBase, x, x_time: clock(x), drawn: y, expected: exp, reason: 'other', detail: 'drawn at ' + isoTime(x) + ' but chartData second ' + k + ' is ' + isoTime(TS[k]) });
          continue;
        }
        const exact = sameNumber(y, exp), display = exact || sameAtDisplay(y, exp, def.format);
        tally(display, exact, def.total);
        if (!display) {
          const reason = exp == null ? 'extra_point' : (y == null ? 'missing_point' : 'value');
          addIssue(result, { ...issueBase, x, x_time: clock(x), drawn: round6(y), expected: round6(exp), reason, detail: 'per-second value differs from chartData' });
        }
      }
      continue;
    }

    // Check 2: aggregated points.
    const half = Math.floor(granularity / 2);
    let firstData = -1, lastData = -1;
    for (let i = 0; i < TS.length; i++) if (def.hasData(i)) { if (firstData < 0) firstData = i; lastData = i; }
    const covered = new Int32Array(TS.length);
    let lateExplained = null; // [fromIndex, toIndex) of data seconds a late first point actually holds
    for (let c = 0; c < pointCount; c++) {
      const k = indices ? indices[c] : c;
      const [x, y] = data[k];
      const wStart = x - half, wEnd = x + half;
      const i0 = lowerBound(wStart), i1 = lowerBound(wEnd);
      for (let i = i0; i < i1; i++) covered[i]++;
      let dataInWindow = false;
      for (let i = i0; i < i1; i++) if (def.hasData(i)) { dataInWindow = true; break; }
      const coveredSeconds = (Math.min(wEnd, RUN_END) - Math.max(wStart, RUN_START)) / 1000;
      const exp = dataInWindow ? def.window(i0, i1, Math.max(coveredSeconds, 0.001)) : null;
      values.set(k, exp);
      const point = { ...issueBase, x, x_time: clock(x), window: [clock(wStart), clock(wEnd)] };

      if (!dataInWindow) {
        tally(false, false, def.total);
        if (y == null) continue;
        if (firstData >= 0 && TS[firstData] >= wEnd && k === 0) {
          // What WIR put in it: its bucket opens at the run's first second and closes before the next drawn window.
          const nextStart = data.length > 1 ? data[1][0] - half : Infinity;
          const holdTo = lowerBound(nextStart);
          lateExplained = [firstData, holdTo];
          const held = def.window(firstData, holdTo, granularity / 1000);
          addIssue(result, { ...point, drawn: round6(y), expected: null, reason: 'late_first_point',
            detail: 'first point drawn at ' + clock(x) + ', ' + ((TS[firstData] - x) / 1000) + ' s before the series\' first sample second ' + clock(TS[firstData])
              + '; its window ' + clock(wStart) + '-' + clock(wEnd) + ' holds no data of this series'
              + (sameNumber(held, y) ? '; the drawn value equals the data from ' + clock(TS[firstData]) + ' to ' + clock(nextStart) + ' (WIR anchors the bucket at the run\'s first second)' : '') });
        } else {
          addIssue(result, { ...point, drawn: round6(y), expected: null, reason: 'extra_point', detail: 'point drawn in a window where this series has no data' });
        }
        continue;
      }
      const exact = sameNumber(y, exp), display = exact || sameAtDisplay(y, exp, def.format);
      let ok = display;
      if (!ok) {
        const issue = { ...point, drawn: round6(y), expected: round6(exp), reason: y == null ? 'missing_point' : 'value', detail: '' };
        if (y != null && def.mode === 'rate' && k === data.length - 1) {
          let lastInBucket = -1;
          for (let i = i0; i < i1; i++) if (def.hasData(i)) lastInBucket = i;
          const span = Math.min(granularity, TS[lastInBucket] - wStart + 1000) / 1000;
          const wirValue = def.window(i0, i1, Math.max(1, span));
          if (sameNumber(wirValue, y) || sameAtDisplay(wirValue, y, def.format)) {
            issue.reason = 'partial_last_window';
            issue.detail = 'WIR\'s rule divides the last window by the time the series covered (' + span + ' s, up to its last sample second ' + clock(TS[lastInBucket])
              + '); the window the point stands for covers ' + coveredSeconds + ' s of the run';
            issue.wir_rule_value = round6(wirValue);
          }
        }
        if (issue.reason === 'value' && def.breakdown) {
          const wirValue = def.wirRuleWindow(i0, i1);
          if (sameNumber(wirValue, y) || sameAtDisplay(wirValue, y, def.format)) {
            issue.detail = 'WIR weights each second by the count of ALL samples (chartData.throughputs, hidden and child samplers included), not by the shown samplers\' own counts';
            issue.wir_rule_value = round6(wirValue);
          }
        }
        if (!issue.detail) issue.detail = 'drawn value differs from the window value computed from chartData';
        addIssue(result, issue);
      }
      tally(ok, exact, def.total);
      if (axisMax != null && x > axisMax) addIssue(result, { ...point, drawn: round6(y), expected: round6(exp), reason: 'other', detail: 'point drawn at ' + clock(x) + ', after the x axis ends at ' + clock(axisMax) + ', so it is cut off and not visible' });
      if (axisMin != null && x < axisMin) addIssue(result, { ...point, drawn: round6(y), expected: round6(exp), reason: 'other', detail: 'point drawn before the x axis starts at ' + clock(axisMin) });
    }
    if (!indices) {
      // Data seconds no drawn point stands for, and seconds two points claim.
      let run = null;
      const flush = () => { if (run) addIssue(result, { ...issueBase, x: TS[run.from], x_time: clock(TS[run.from]), drawn: null, expected: run.count + ' data second(s) from ' + clock(TS[run.from]) + ' to ' + clock(TS[run.to]), reason: 'missing_point', detail: 'data seconds that no drawn point\'s window covers' }); run = null; };
      for (let i = 0; i < TS.length; i++) {
        const explained = lateExplained && i >= lateExplained[0] && i < lateExplained[1];
        if (def.hasData(i) && covered[i] === 0 && !explained) { if (run) { run.to = i; run.count++; } else run = { from: i, to: i, count: 1 }; }
        else flush();
        if (covered[i] > 1 && def.hasData(i)) addIssue(result, { ...issueBase, x: TS[i], x_time: clock(TS[i]), drawn: null, expected: null, reason: 'other', detail: 'data second covered by ' + covered[i] + ' drawn windows' });
      }
      flush();
    }
  }
  return result;
}

// Response Codes Over Time: bars per 1 s and response code from chartData.errorRecords (the shown samplers' records,
// every record with Sigma Total ticked). The granularity selector does not apply to it (WIR's rule). Each second's bars
// are also compared with the true error count of that second (perSamplerSeries errorRate x count), which shows what
// the first-500 cap leaves out.
function compareResponseCodes(chartDef, drawnChart, granularity, totalTicked, result) {
  const names = totalTicked ? ALL_SAMPLER_NAMES : EXPECTED_VISIBLE;
  const nameSet = new Set(names);
  const records = (chartData.errorRecords || []).filter(r => totalTicked || nameSet.has(r.sampler));
  const buckets = new Map(); const codes = new Set();
  for (const r of records) {
    const t = Math.floor(r.timestamp / 1000) * 1000;
    if (!buckets.has(t)) buckets.set(t, new Map());
    buckets.get(t).set(r.code, (buckets.get(t).get(r.code) || 0) + 1);
    codes.add(r.code);
  }
  result.notes.push('drawn per 1 s whatever the granularity selector says (WIR\'s rule); built from chartData.errorRecords: failed samples only'
    + (chartData.errorRecordsTruncated ? ', the first 500 only (finding F8)' : ''));
  if (!drawnChart.drawn) {
    result.drawn = false;
    result.notes.push('not drawn; the page shows: ' + JSON.stringify(drawnChart.text || ''));
    if (records.length > 0) addIssue(result, { chart: chartDef.chart, series: null, x: null, x_time: null, drawn: null, expected: records.length + ' error records', reason: 'other', detail: 'chart not drawn although there are error records for the shown samplers' });
    return result;
  }
  const drawnCodes = new Map(drawnChart.series.map(s => [String(s.name), s]));
  for (const code of codes) if (!drawnCodes.has(String(code))) addIssue(result, { chart: chartDef.chart, series: code, x: null, x_time: null, drawn: null, expected: 'a bar series', reason: 'other', detail: 'missing_series' });
  const drawnPerSecond = new Map();
  for (const [code, s] of drawnCodes) {
    result.series_checked++;
    if (!codes.has(code)) addIssue(result, { chart: chartDef.chart, series: code, x: null, x_time: null, drawn: 'a bar series', expected: null, reason: 'other', detail: 'unexpected_series' });
    for (const [t, y] of s.data) {
      const exp = (buckets.get(t) && buckets.get(t).get(code)) || 0;
      result.points_checked++;
      drawnPerSecond.set(t, (drawnPerSecond.get(t) || 0) + (y || 0));
      if (exp === y) { result.points_equal++; result.points_equal_exactly++; }
      else addIssue(result, { chart: chartDef.chart, series: code, x: t, x_time: clock(t), drawn: y, expected: exp, reason: buckets.has(t) ? 'value' : 'extra_point', detail: 'bar differs from the count of error records in that second' });
    }
  }
  for (const t of buckets.keys()) if (!drawnPerSecond.has(t)) addIssue(result, { chart: chartDef.chart, series: null, x: t, x_time: clock(t), drawn: null, expected: [...buckets.get(t).values()].reduce((a, b) => a + b, 0), reason: 'missing_point', detail: 'second with error records but no bars' });
  // Bars against every failed sample of the shown samplers.
  let secondsShort = 0, errorsNotDrawn = 0, firstShort = null;
  for (let i = 0; i < TS.length; i++) {
    let errors = 0;
    for (const n of names) {
      const ps = PER_SAMPLER[n];
      if (!ps || !ps.errorRate || ps.errorRate[i] == null || !ps.throughput) continue;
      errors += Math.round(ps.errorRate[i] * ps.throughput[i] / 100);
    }
    const drawn = drawnPerSecond.get(TS[i]) || 0;
    if (errors > drawn) { secondsShort++; errorsNotDrawn += errors - drawn; if (firstShort == null) firstShort = TS[i]; }
  }
  if (secondsShort > 0) {
    addIssue(result, { chart: chartDef.chart, series: null, x: firstShort, x_time: clock(firstShort), drawn: null,
      expected: errorsNotDrawn + ' failed samples in ' + secondsShort + ' second(s) have no bar', reason: 'missing_point',
      detail: chartData.errorRecordsTruncated ? 'the chart counts only the first 500 error records (finding F8); later errors are not drawn (the page says so under the chart)'
        : 'failed samples in perSamplerSeries that have no error record' });
  }
  result.error_bars_against_all_failed_samples = { seconds_with_errors_not_drawn: secondsShort, failed_samples_not_drawn: errorsNotDrawn };
  return result;
}

// ---------------------------------------------------------------- browser side
const READ_CHARTS = (ids) => ids.map(id => {
  const el = document.getElementById(id);
  const inst = el && window.echarts && window.echarts.getInstanceByDom(el);
  if (!inst) return { id, drawn: false, text: el ? (el.innerText || '').trim().slice(0, 200) : 'element missing' };
  const o = inst.getOption();
  const xa = (o.xAxis && o.xAxis[0]) || {};
  return {
    id, drawn: true, xmin: xa.min == null ? null : xa.min, xmax: xa.max == null ? null : xa.max,
    series: (o.series || []).map(s => ({
      name: s.name, type: s.type,
      data: (s.data || []).map(p => (Array.isArray(p) ? [p[0], p[1] == null ? null : p[1]] : (p && Array.isArray(p.value) ? [p.value[0], p.value[1] == null ? null : p.value[1]] : [null, p]))),
    })),
  };
});

async function waitForRefresh(page, previousId) {
  await page.waitForFunction(prev => {
    const el = document.getElementById('summary-response-time-chart');
    const c = el && window.echarts.getInstanceByDom(el);
    return !!c && c.id !== prev;
  }, previousId, { timeout: 60000 });
}
const currentSummaryChartId = page => page.evaluate(() => {
  const el = document.getElementById('summary-response-time-chart');
  const c = el && window.echarts.getInstanceByDom(el);
  return c ? c.id : null;
});

async function setGranularity(page, granularity) {
  const current = await page.evaluate(() => window.chartGranularity);
  if (current === granularity) return;
  const previous = await currentSummaryChartId(page);
  const hasOption = await page.evaluate(g => !!document.querySelector('#granularitySelect option[value="' + g + '"]'), granularity);
  if (hasOption) await page.selectOption('#granularitySelect', String(granularity));
  else await page.evaluate(g => window.changeGranularity(String(g)), granularity);
  await waitForRefresh(page, previous);
}

async function setTotalTicked(page, ticked) {
  const current = await page.evaluate(() => window.isTotalVisible());
  if (current === ticked) return 'already';
  const previous = await currentSummaryChartId(page);
  let how = 'clicked the Σ Total label';
  try {
    const label = page.locator('#samplerFilterList label[data-sampler-name="σ total"]');
    await label.click({ timeout: 3000 });
  } catch (e) {
    how = 'set the Σ Total checkbox through its change event (label not clickable: filter row collapsed)';
    await page.evaluate(t => {
      const cb = document.querySelector('#samplerFilterList input[value="Σ Total"]');
      cb.checked = t; cb.dispatchEvent(new Event('change'));
    }, ticked);
  }
  await waitForRefresh(page, previous);
  const now = await page.evaluate(() => window.isTotalVisible());
  if (now !== ticked) throw new Error('could not set Σ Total to ' + ticked);
  return how;
}

async function readTooltip(page, chartId) {
  return page.evaluate(id => {
    const el = document.getElementById(id);
    if (!el) return null;
    for (const d of el.querySelectorAll('div')) {
      const st = d.style;
      if (st.zIndex === '9999999' && st.display !== 'none' && st.visibility !== 'hidden' && st.opacity !== '0' && (d.innerText || '').trim()) return d.innerText;
    }
    return null;
  }, chartId);
}

// The value a tooltip shows for one series: "<name>: <value>" lines (WIR's formatters), or ECharts' default axis
// tooltip (Response Codes) where the name and the value are on one line or on two.
function tooltipValueFor(text, name, defaultFormatter) {
  if (!text) return null;
  const lines = text.split(/\r?\n/).map(l => l.replace(/\u00a0/g, ' ').trim()).filter(Boolean);
  if (defaultFormatter) {
    const at = lines.findIndex(l => l === name || l.startsWith(name + ' ') || l.startsWith(name + '\t'));
    if (at < 0) return null;
    const rest = lines[at].slice(name.length).trim();
    return rest || lines[at + 1] || null;
  }
  const line = lines.find(l => l.startsWith(name + ': '));
  return line ? line.slice(name.length + 2).trim() : null;
}

async function checkTooltips(page, readCharts, expectedValues, granularity, tooltips) {
  const formatsByChart = {};
  for (const def of CHARTS) {
    const exp = expectedSeriesFor(def.id, false);
    formatsByChart[def.id] = new Map(exp.list.map(s => [s.name, s.format]));
  }
  for (const chart of readCharts) {
    if (!chart.drawn || chart.id === 'summary-response-time-chart') continue;
    const def = CHARTS.find(c => c.id === chart.id);
    // The first series with three points that have an expected value.
    let picked = null;
    for (let si = 0; si < chart.series.length && !picked; si++) {
      const s = chart.series[si];
      const values = expectedValues.get(chart.id + '|' + si);
      const usable = s.data.map((p, k) => k).filter(k => s.data[k][1] != null && (chart.id === 'response-codes-chart' ? s.data[k][1] > 0 : values && values.get(k) != null));
      if (usable.length >= 3) picked = { si, s, values, ks: [usable[Math.floor(usable.length / 4)], usable[Math.floor(usable.length / 2)], usable[Math.floor(3 * usable.length / 4)]] };
    }
    if (!picked) continue;
    for (const k of picked.ks) {
      const [x, y] = picked.s.data[k];
      const format = chart.id === 'response-codes-chart' ? 'count' : formatsByChart[chart.id].get(picked.s.name);
      const expectedValue = chart.id === 'response-codes-chart' ? y : picked.values.get(k);
      const expectedText = FORMATTERS[format](expectedValue);
      const record = { chart: def.chart, series: picked.s.name, granularity_ms: granularity, x, x_time: clock(x), expected_text: expectedText, tooltip_text: null };
      tooltips.checked++;
      // Where the point is on screen, and how far (in pixels) the same series' neighbouring points are.
      const pixel = await page.evaluate(({ id, si, k }) => {
        const el = document.getElementById(id);
        const inst = window.echarts.getInstanceByDom(el);
        el.scrollIntoView({ block: 'center' });
        const data = inst.getOption().series[si].data;
        const at = j => { const p = data[j]; if (!p || p[1] == null) return null; const q = inst.convertToPixel({ seriesIndex: si }, [p[0], p[1]]); return q && Number.isFinite(q[0]) ? q : null; };
        const p = at(k);
        if (!p) return null;
        const neighbours = [at(k - 1), at(k + 1)].filter(Boolean).map(q => Math.abs(q[0] - p[0]));
        const r = el.getBoundingClientRect();
        return { px: r.left + p[0], py: r.top + Math.min(Math.max(p[1], 45), r.height - 95), nearestNeighbourPixels: neighbours.length ? Math.min(...neighbours) : 999 };
      }, { id: chart.id, si: picked.si, k });
      if (!pixel) { record.problem = 'point not on screen'; tooltips.issues.push(record); continue; }
      let text = null, shown = null, method = null;
      if (pixel.nearestNeighbourPixels >= 3) {
        // A real hover: the mouse on the point.
        await page.mouse.move(pixel.px - 3, pixel.py);
        await page.mouse.move(pixel.px, pixel.py);
        for (let attempt = 0; attempt < 10 && !text; attempt++) { await page.waitForTimeout(60); text = await readTooltip(page, chart.id); }
        shown = tooltipValueFor(text, picked.s.name, chart.id === 'response-codes-chart');
        if (shown != null) method = 'mouse hover';
      }
      if (shown == null) {
        // The pixel cannot single the point out (neighbours closer than 3 px, or another series' point nearer to the
        // pointer), so ECharts is asked to show the tooltip of exactly this data point.
        await page.mouse.move(2, 2);
        await page.evaluate(({ id, si, k }) => { const inst = window.echarts.getInstanceByDom(document.getElementById(id)); inst.dispatchAction({ type: 'showTip', seriesIndex: si, dataIndex: k }); }, { id: chart.id, si: picked.si, k });
        text = null;
        for (let attempt = 0; attempt < 10 && !text; attempt++) { await page.waitForTimeout(60); text = await readTooltip(page, chart.id); }
        shown = tooltipValueFor(text, picked.s.name, chart.id === 'response-codes-chart');
        method = 'showTip on the data point (' + (pixel.nearestNeighbourPixels < 3 ? 'neighbouring points ' + pixel.nearestNeighbourPixels.toFixed(1) + ' px apart' : 'hover tooltip did not list this series') + ')';
        await page.evaluate(id => window.echarts.getInstanceByDom(document.getElementById(id)).dispatchAction({ type: 'hideTip' }), chart.id);
      }
      record.tooltip_text = text;
      record.tooltip_value = shown;
      record.method = method;
      tooltips.by_method[method.startsWith('mouse') ? 'mouse_hover' : 'show_tip'] = (tooltips.by_method[method.startsWith('mouse') ? 'mouse_hover' : 'show_tip'] || 0) + 1;
      if (tooltips.examples.length < 8) tooltips.examples.push({ chart: record.chart, series: record.series, x_time: record.x_time, expected_text: expectedText, tooltip_value: shown, method });
      if (shown === expectedText) tooltips.equal++;
      else { record.problem = text ? 'tooltip value differs' : 'no tooltip appeared'; tooltips.issues.push(record); }
    }
  }
  await page.mouse.move(2, 2);
}

// ---------------------------------------------------------------- JMeter's charts (level C)
const JMETER_CHARTS = [
  { page: 'OverTime.html', body: 'bodyResponseTimeOverTime', flot: 'flotResponseTimesOverTime', title: 'Response Times Over Time', file: 'jmeter-response-times-over-time.png' },
  { page: 'OverTime.html', body: 'bodyActiveThreadsOverTime', flot: 'flotActiveThreadsOverTime', title: 'Active Threads Over Time', file: 'jmeter-active-threads-over-time.png' },
  { page: 'OverTime.html', body: 'bodyBytesThroughputOverTime', flot: 'flotBytesThroughputOverTime', title: 'Bytes Throughput Over Time', file: 'jmeter-bytes-throughput-over-time.png' },
  { page: 'OverTime.html', body: 'bodyLatenciesOverTime', flot: 'flotLatenciesOverTime', title: 'Latencies Over Time', file: 'jmeter-latencies-over-time.png' },
  { page: 'OverTime.html', body: 'bodyConnectTimeOverTime', flot: 'flotConnectTimeOverTime', title: 'Connect Time Over Time', file: 'jmeter-connect-time-over-time.png' },
  { page: 'Throughput.html', body: 'bodyHitsPerSecond', flot: 'flotHitsPerSecond', title: 'Hits Per Second', file: 'jmeter-hits-per-second.png' },
  { page: 'Throughput.html', body: 'bodyCodesPerSecond', flot: 'flotCodesPerSecond', title: 'Codes Per Second', file: 'jmeter-codes-per-second.png' },
  { page: 'Throughput.html', body: 'bodyTransactionsPerSecond', flot: 'flotTransactionsPerSecond', title: 'Transactions Per Second', file: 'jmeter-transactions-per-second.png' },
];
const SCREENSHOT_PAIRS = [
  { wir: 'summary-response-time-over-time', jmeter: 'jmeter-response-times-over-time.png', title: 'Response Times Over Time' },
  { wir: 'response-time-over-time', jmeter: 'jmeter-response-times-over-time.png', title: 'Response Times Over Time' },
  { wir: 'response-time-over-time', jmeter: 'jmeter-active-threads-over-time.png', title: 'Active Threads Over Time (WIR draws Active Threads on the Response Time chart)' },
  { wir: 'throughput-over-time', jmeter: 'jmeter-transactions-per-second.png', title: 'Transactions Per Second' },
  { wir: 'throughput-over-time', jmeter: 'jmeter-hits-per-second.png', title: 'Hits Per Second' },
  { wir: 'error-rate-over-time', jmeter: 'jmeter-transactions-per-second.png', title: 'Transactions Per Second (its failure series)' },
  { wir: 'bytes-throughput-over-time', jmeter: 'jmeter-bytes-throughput-over-time.png', title: 'Bytes Throughput Over Time' },
  { wir: 'connect-latency-processing', jmeter: 'jmeter-latencies-over-time.png', title: 'Latencies Over Time' },
  { wir: 'connect-latency-processing', jmeter: 'jmeter-connect-time-over-time.png', title: 'Connect Time Over Time' },
  { wir: 'response-codes-over-time', jmeter: 'jmeter-codes-per-second.png', title: 'Codes Per Second' },
];

async function screenshotJmeterCharts(browser, screenshotErrors) {
  const reportDir = options.jmeterReport1s ? path.resolve(options.jmeterReport1s) : path.join(caseDir, 'jmeter-html-report-1s');
  const done = new Set();
  if (!fs.existsSync(path.join(reportDir, 'content', 'pages'))) { screenshotErrors.push('no jmeter-html-report-1s/content/pages in the case folder'); return done; }
  const page = await browser.newPage({ viewport: { width: 1400, height: 1000 } });
  try {
    for (const pageName of [...new Set(JMETER_CHARTS.map(c => c.page))]) {
      const file = path.join(reportDir, 'content', 'pages', pageName);
      await page.goto(pathToFileURL(file).href, { waitUntil: 'load', timeout: 60000 });
      for (const c of JMETER_CHARTS.filter(j => j.page === pageName)) {
        try {
          await page.evaluate(body => { const $b = window.jQuery('#' + body); if (!$b.hasClass('in')) $b.collapse('show'); }, c.body);
          await page.waitForFunction(({ body, flot }) => {
            const b = document.getElementById(body);
            return b && b.classList.contains('in') && !b.classList.contains('collapsing') && window.jQuery('#' + flot).data('plot') !== undefined;
          }, { body: c.body, flot: c.flot }, { timeout: 20000 });
          await page.waitForTimeout(150);
          const panel = page.locator('#' + c.flot).locator('xpath=ancestor::div[contains(concat(" ", normalize-space(@class), " "), " panel ")][1]');
          await panel.screenshot({ path: path.join(outputDir, c.file) });
          done.add(c.file);
        } catch (e) { screenshotErrors.push('JMeter ' + c.title + ': ' + e.message.split('\n')[0]); }
      }
    }
  } finally { await page.close(); }
  return done;
}

// ---------------------------------------------------------------- main
async function main() {
  fs.mkdirSync(outputDir, { recursive: true });
  let chromium;
  try { ({ chromium } = await import('playwright')); } catch (e) { couldNotRun('playwright is not installed in scripts/jmeter/ (npm ci there): ' + e.message, { outputDir, caseId }); }
  let browser;
  try { browser = await chromium.launch(); } catch (e) { couldNotRun('Chromium did not start (npx playwright install chromium in scripts/jmeter/): ' + e.message.split('\n')[0], { outputDir, caseId }); }
  const pageErrors = [];
  const out = {
    case_id: caseId,
    report: reportKind,
    report_file: path.relative(caseDir, reportPath).split(path.sep).join('/'),
    checked_at: new Date().toISOString(),
    stored_seconds: TS.length,
    span_seconds: (TS[TS.length - 1] - TS[0]) / 1000,
    default_granularity_ms: null,
    default_granularity_expected_ms: expectedDefaultGranularity(),
    granularities_checked: [],
    samplers_shown_by_default: EXPECTED_VISIBLE,
    totals: { checked: 0, equal: 0, differs: 0 },
    charts: [],
    tooltips: { checked: 0, equal: 0, by_method: {}, issues: [], examples: [] },
    screenshots: [],
    rules: {
      at_1_second: 'drawn point k must be [chartData.timestamps[k], the per-second value k]; null where the series had no sample',
      above_1_second: 'a point drawn at x stands for [x - G/2, x + G/2); rates = sum / covered seconds (window clipped to the run: first stored second to last + 1 s); response times, error % and connect/latency/processing = weighted by the per-second sample counts; Max = max; Active Threads = plain mean of the stored seconds in the window',
      equal: 'equal exactly (1e-9 relative) or equal at the precision the tooltip shows (whole ms below 1 s, x.xxs above; /s 1 decimal; % 2 decimals; B/s, KB/s, MB/s 1 decimal; whole threads)',
      issue_reasons: 'late_first_point: the series\' first point is drawn in a window holding none of its data, before its first sample; value: drawn value differs; missing_point: data seconds no drawn point stands for (or a bar missing); extra_point: a point where the series has no data; partial_last_window: the last point follows WIR\'s rule (divide by the time the series covered) instead of the window it stands for; other: see detail',
    },
    times: 'x is epoch ms; x_time and window are local clock times, as the page shows them',
    page_errors: pageErrors,
    screenshot_errors: [],
  };
  try {
    const page = await browser.newPage({ viewport: { width: 1400, height: 1000 } });
    page.on('pageerror', e => pageErrors.push(e.message.split('\n')[0]));
    await page.goto(pathToFileURL(reportPath).href, { waitUntil: 'load', timeout: 120000 });
    await page.waitForFunction(() => window.globalChartData && window.echarts && document.getElementById('summary-response-time-chart'), null, { timeout: 60000 });
    const defaultGranularity = await page.evaluate(() => window.chartGranularity);
    out.default_granularity_ms = defaultGranularity;
    const selectShows = await page.evaluate(() => { const s = document.getElementById('granularitySelect'); return s ? Number(s.value) : null; });
    if (defaultGranularity !== out.default_granularity_expected_ms || (selectShows != null && selectShows !== defaultGranularity)) {
      out.default_granularity_issue = { page_uses_ms: defaultGranularity, selector_shows_ms: selectShows, expected_ms: out.default_granularity_expected_ms };
    }
    if (await page.evaluate(() => window.isTotalVisible())) out.notes_total = 'Sigma Total was ticked on load';

    // Level C, WIR side: the Summary chart at load (its tab is the default one), then the Timeline tab.
    const wirShots = new Set();
    if (options.screenshots) {
      await page.waitForTimeout(1200);
      try {
        await page.locator('#summary-response-time-chart').locator('xpath=..').screenshot({ path: path.join(outputDir, 'wir-summary-response-time-over-time.png') });
        wirShots.add('summary-response-time-over-time');
      } catch (e) { out.screenshot_errors.push('WIR summary chart: ' + e.message.split('\n')[0]); }
    }
    await page.click('.tab-btn[data-tab="timeline"]');
    await page.waitForFunction(() => window.echarts.getInstanceByDom(document.getElementById('throughput-chart')) || (document.getElementById('throughput-chart').innerText || '').trim(), null, { timeout: 60000 });
    await page.waitForTimeout(150);

    const ids = CHARTS.map(c => c.id);
    const passes = [];
    const others = options.granularities || (defaultGranularity === 1000 ? [10000, 60000] : [1000, defaultGranularity === 60000 ? 10000 : 60000]);
    passes.push({ granularity: defaultGranularity, total: false, defaultView: true });
    for (const g of others) if (g !== defaultGranularity) passes.push({ granularity: g, total: false });
    passes.push({ granularity: 1000, total: true });
    passes.push({ granularity: defaultGranularity === 1000 ? 10000 : defaultGranularity, total: true });

    for (const pass of passes) {
      await setGranularity(page, pass.granularity);
      const how = await setTotalTicked(page, pass.total);
      if (pass.total && how !== 'already') out.sigma_total_how = how;
      const drawn = await page.evaluate(READ_CHARTS, ids);
      if (!out.granularities_checked.includes(pass.granularity)) out.granularities_checked.push(pass.granularity);
      const expectedValues = new Map();
      for (const def of CHARTS) {
        const chart = drawn.find(d => d.id === def.id);
        const totalsSink = pass.total ? out.totals : { checked: 0, equal: 0, differs: 0 };
        const r = compareChart(def, chart, pass.granularity, pass.total, totalsSink, expectedValues);
        if (pass.defaultView) r.default_view = true;
        out.charts.push(r);
      }
      if (pass.defaultView) {
        if (options.screenshots) {
          await page.waitForTimeout(1100); // ECharts' entry animation
          for (const def of CHARTS.slice(1)) {
            try {
              await page.locator('section[data-chart-id="' + def.id + '"]').screenshot({ path: path.join(outputDir, 'wir-' + def.file + '.png') });
              wirShots.add(def.file);
            } catch (e) { out.screenshot_errors.push('WIR ' + def.chart + ': ' + e.message.split('\n')[0]); }
          }
        }
        if (options.tooltips) await checkTooltips(page, drawn, expectedValues, pass.granularity, out.tooltips);
      }
    }
    if (options.screenshots) {
      const jmeterShots = await screenshotJmeterCharts(browser, out.screenshot_errors);
      for (const p of SCREENSHOT_PAIRS) {
        const wirFile = 'wir-' + p.wir + '.png';
        const chartName = (CHARTS.find(c => c.file === p.wir) || {}).chart;
        out.screenshots.push({ chart: chartName, wir: wirShots.has(p.wir) ? 'display/' + wirFile : null, jmeter: jmeterShots.has(p.jmeter) ? 'display/' + p.jmeter : null, jmeter_chart_title: p.title });
      }
    }
  } catch (e) {
    await browser.close().catch(() => {});
    couldNotRun('browser step failed: ' + e.message.split('\n')[0], { outputDir, caseId });
  }
  await browser.close();

  // Summary.
  const byReason = {}, otherKinds = {};
  let issues = 0, points = 0, equal = 0;
  for (const c of out.charts) {
    issues += c.issues_total; points += c.points_checked; equal += c.points_equal;
    for (const [k, v] of Object.entries(c.issues_by_reason)) byReason[k] = (byReason[k] || 0) + v;
    for (const [k, v] of Object.entries(c.other_kinds || {})) otherKinds[k] = (otherKinds[k] || 0) + v;
  }
  if (out.default_granularity_issue) { issues++; byReason.other = (byReason.other || 0) + 1; otherKinds.default_granularity = 1; }
  issues += out.tooltips.issues.length;
  if (out.tooltips.issues.length) byReason.tooltip = out.tooltips.issues.length;
  out.summary = { points_checked: points, points_equal: equal, issues_total: issues, issues_by_reason: byReason, other_kinds: otherKinds,
    sampled: out.charts.some(c => c.sampled) ? 'yes: charts with more than ' + options.sampleLimit + ' drawn points were checked on a sample (see each chart\'s "sampled")' : 'no' };
  // One line for the comparison page: drawn points plus tooltips; "differs" = checked - equal. issues_total also counts
  // findings that are not a wrong value (a point cut off past the x axis, error bars left out by the first-500 cap).
  out.verdict = { checked: points + out.tooltips.checked, equal: equal + out.tooltips.equal,
    differs: (points - equal) + (out.tooltips.checked - out.tooltips.equal), issues_total: issues };
  out.exit_code = issues > 0 ? 1 : 0;
  out.seconds = (Date.now() - startedAt) / 1000;
  fs.writeFileSync(path.join(outputDir, 'display-check.json'), JSON.stringify(out, null, 2));

  console.log(`display-check ${caseId} (${reportKind}): default granularity ${out.default_granularity_ms} ms, checked ${out.granularities_checked.join(', ')} ms; `
    + `${equal}/${points} drawn points equal; Sigma Total ${out.totals.equal}/${out.totals.checked}; tooltips ${out.tooltips.equal}/${out.tooltips.checked}; `
    + `issues ${issues} ${JSON.stringify(byReason)}; ${out.seconds.toFixed(1)} s`);
  for (const c of out.charts) if (c.issues_total) console.log(`  ${c.chart} @ ${c.granularity_ms} ms${c.sigma_total_ticked ? ' (Sigma Total)' : ''}: ${c.issues_total} issue(s) ${JSON.stringify(c.issues_by_reason)}`);
  process.exit(out.exit_code);
}

main().catch(e => couldNotRun(e.stack || e.message, { outputDir, caseId }));
