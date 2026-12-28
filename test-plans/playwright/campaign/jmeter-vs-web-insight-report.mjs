#!/usr/bin/env node
// JMeter vs Web Insight Report: the comparison page for one finished run (a run-jmeter.sh run folder, Results/jmeter/<plan>/).
//
//   node scripts/jmeter/jmeter-vs-web-insight-report.mjs <caseDir>
//
// Every Web Insight Report present in <caseDir> is compared with JMeter's own HTML report, tab by tab, in the order
// the Web Insight Report shows its tabs (Summary, Timeline, Samplers, Errors), plus the display check and a list of
// where the two Web Insight Reports differ from each other:
//   web-insight-report/              written by the plan's listener during the run (absent for replayed fixtures)
//   web-insight-report-rebuilt/      rebuilt from results.jtl with `jmeter -g`
// against
//   jmeter-html-report/              Statistics, APDEX, Requests Summary, Errors, Top 5 Errors by sampler, Start/End
//   jmeter-html-report-1s/           per-second chart data as JMeter ships it (charts placed by END time, Hits/s by start)
//   jmeter-html-report-1s-by-start/  per-second chart data placed by START time (only its over-time charts are used)
//   results.jtl                      for the items JMeter's report has no counterpart for, computed JMeter's way
//
// Verdicts are taken at the precision the Web Insight Report DISPLAYS, rounding both sides the same way: times whole
// ms (Math.round), %, /s and KB/s 2 decimals (HALF_EVEN, Java DecimalFormat), Apdex 2 decimals, counts exact. Both
// exact values, the difference and the difference in % are always listed.
// A report from Web Insight Report 4.4.0 on writes its Samplers table differently, and is read as it writes: a rate
// as JMeter's Aggregate Report writes it (1 decimal, per s, min or hour), Apdex at 3 decimals, and the Σ Total row
// from the whole run's figures (see readReportFormat).
// Statuses: equal | differs | no_counterpart (JMeter's report has none; checked against results.jtl instead, and
// "differs" when that check fails) | not_applicable.
//
// Writes <caseDir>/comparison/: jmeter-vs-web-insight-report.html / .json / .csv and summary.txt.
// Exit 0 = everything equal, 1 = something differs, 2 = could not run. Node built-ins only.
//
// WIR's copy (test-plans/playwright/campaign/, run by R09, test-plans/scripts/check-display-against-jmeter.sh): the test beds'
// scripts/jmeter/jmeter-vs-web-insight-report.mjs at tails ff050d0 (= petstore_ms 88579fc; its last change tails 02b90ee),
// changed only where WIR's CodeQL raised an alert on it (M-WIR-DISPLAY-02, WIR PR #87; the beds run no code scanning).
// `git diff` against the first commit of this file is the whole change, and what the beds' copy needs:
//   - HTML comments are stripped until none is left (stripHtmlComments), where one pass left a comment its removal
//     had joined (js/incomplete-multi-character-sanitization);
//   - an Error Summary key "sampler|code" is written "sampler | code" at its LAST "|" (keyLabel), where replacing the
//     first one split a sampler name that holds a "|" (js/incomplete-sanitization). No fixture WIR runs has one, so
//     every result is the same as the beds' copy's.
// Since then changed together with the beds' copies, on 2026-12-27 and 28: what Error Details is held to (expectedErrorRecords,
// changedPlaces, missedEarlier), whole numbers compared exactly in "Run report vs rebuilt", and two notes;
// ../../js-unit/error-list-comparison.test.js holds this copy to it.
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const TOOLS_DIR = path.dirname(fileURLToPath(import.meta.url));
const CAMPAIGN_DIR = path.dirname(TOOLS_DIR);
const OUTPUT_BASENAME = 'jmeter-vs-web-insight-report';

const WEB_INSIGHT_REPORT_SOURCES = [
  { id: 'web-insight-report', title: 'Web Insight Report written during the run (listener)', short: 'Report written during the run' },
  { id: 'web-insight-report-rebuilt', title: 'Web Insight Report rebuilt from results.jtl (jmeter -g)', short: 'Report rebuilt with jmeter -g' },
];
const RUN_REPORT_VS_REBUILT = 'run_report_vs_rebuilt';
const JMETER_REPORT_DIR = 'jmeter-html-report';
const JMETER_1S_DIR = 'jmeter-html-report-1s';
const JMETER_1S_BY_START_DIR = 'jmeter-html-report-1s-by-start';
// Where each input and the output live. Defaults: the campaign layout (<caseDir>/<name>). A run folder laid out
// another way (run-jmeter.sh's Results/jmeter/<plan>/) names them with options after <caseDir>:
//   --run-report=<dir> --rebuilt-report=<dir> --jmeter-report=<dir> --jmeter-report-1s=<dir>
//   --jmeter-report-1s-by-start=<dir> --out=<dir> --jmeter-args="<the run's -J arguments>"
const LAYOUT = { dirs: {}, out: null, jmeterArgs: [] };
function readLayout(caseDir, options) {
  const opt = name => { const o = options.find(a => a.startsWith(`--${name}=`)); return o ? path.resolve(o.slice(name.length + 3)) : null; };
  LAYOUT.dirs['web-insight-report'] = opt('run-report') ?? path.join(caseDir, 'web-insight-report');
  LAYOUT.dirs['web-insight-report-rebuilt'] = opt('rebuilt-report') ?? path.join(caseDir, 'web-insight-report-rebuilt');
  LAYOUT.dirs[JMETER_REPORT_DIR] = opt('jmeter-report') ?? path.join(caseDir, JMETER_REPORT_DIR);
  LAYOUT.dirs[JMETER_1S_DIR] = opt('jmeter-report-1s') ?? path.join(caseDir, JMETER_1S_DIR);
  LAYOUT.dirs[JMETER_1S_BY_START_DIR] = opt('jmeter-report-1s-by-start') ?? path.join(caseDir, JMETER_1S_BY_START_DIR);
  LAYOUT.out = opt('out') ?? path.join(caseDir, 'comparison');
  const args = options.find(a => a.startsWith('--jmeter-args='));
  LAYOUT.jmeterArgs = args ? args.slice('--jmeter-args='.length).trim().split(/\s+/).filter(Boolean) : [];
}
const FIRST_ERRORS_KEPT = 500;
const EXAMPLES_PER_SERIES = 3;

// ============================================================================================ rounding and formatting
// Exact decimal rounding of a double (what java.text.DecimalFormat does on the binary value): 'half_even' (Java's
// DecimalFormat default) or 'half_up' (away from zero; JavaScript toFixed / toLocaleString).
function decimalRound(x, decimals, mode) {
  if (typeof x !== 'number' || !Number.isFinite(x)) return x;
  if (x === 0) return 0;
  const negative = x < 0, a = Math.abs(x), scale = 10 ** decimals;
  const scaled = a * scale;
  if (scaled < 1e9) { // fast path: far from a tie, floating error cannot change the result
    const f = scaled - Math.floor(scaled);
    if (Math.abs(f - 0.5) > 1e-6) { const q = f < 0.5 ? Math.floor(scaled) : Math.floor(scaled) + 1; return (negative ? -q : q) / scale; }
  }
  const view = new DataView(new ArrayBuffer(8)); view.setFloat64(0, a);
  const bits = view.getBigUint64(0);
  const exponentBits = Number((bits >> 52n) & 0x7ffn), fraction = bits & 0xfffffffffffffn;
  let mantissa, exponent;
  if (exponentBits === 0) { mantissa = fraction; exponent = -1074; } else { mantissa = fraction | (1n << 52n); exponent = exponentBits - 1075; }
  let numerator = mantissa * 10n ** BigInt(decimals), denominator = 1n;
  if (exponent >= 0) numerator <<= BigInt(exponent); else denominator <<= BigInt(-exponent);
  let q = numerator / denominator; const twiceRemainder = (numerator - q * denominator) * 2n;
  if (twiceRemainder > denominator || (twiceRemainder === denominator && (mode === 'half_up' || (q & 1n) === 1n))) q += 1n;
  const v = Number(q) / scale;
  return negative ? -v : v;
}
// JMeter's means are running sums (commons-math FirstMoment), so an exact 114.5 can arrive as 114.49999999999997 and
// round down where the true value rounds up. Twelve significant digits keep every real difference and drop that noise.
const dropFloatNoise = x => (Number.isFinite(x) && x !== 0 ? +x.toPrecision(12) : x);
// The plugin stores per-second values (and its per-sampler figures without an exact.* twin) as Math.round(x*100)/100.
const storedTwoDecimals = x => (typeof x === 'number' && Number.isFinite(x) ? Math.round(dropFloatNoise(x * 100)) / 100 : x);

function formatDurationLikeWebInsightReport(millis) { // FormatUtil.formatDuration
  if (typeof millis !== 'number' || !Number.isFinite(millis)) return String(millis);
  const ms = Math.round(millis);
  if (ms < 1000) return ms + 'ms';
  const hours = Math.floor(ms / 3600000), minutes = Math.floor(ms / 60000) % 60, seconds = Math.floor(ms / 1000) % 60;
  if (hours > 0) return `${hours}h ${minutes}m ${seconds}s`;
  if (minutes > 0) return `${minutes}m ${seconds}s`;
  return `${seconds}.${Math.floor((ms % 1000) / 100)}s`;
}
// FormatUtil.formatDuration, Web Insight Report 5.2.0 on: rounded to the unit it ends on, never cut off, and a
// rounded 60 carries (299,605 ms is "5m 0s"): < 1 s "N ms", < 1 min "S.d s", then "Xm Ys" and "Xh Ym Zs".
function formatDurationRounded(millis) {
  if (typeof millis !== 'number' || !Number.isFinite(millis)) return String(millis);
  const ms = Math.round(millis);
  if (ms < 1000) return ms + ' ms';
  const tenths = Math.round(ms / 100);
  if (tenths < 600) return `${Math.floor(tenths / 10)}.${tenths % 10} s`;
  const total = Math.round(ms / 1000);
  const hours = Math.floor(total / 3600), minutes = Math.floor(total / 60) % 60, seconds = total % 60;
  return hours > 0 ? `${hours}h ${minutes}m ${seconds}s` : `${minutes}m ${seconds}s`;
}
const groupThousands = n => String(n).replace(/\B(?=(\d{3})+(?!\d))/g, ',');
function formatPlain(v) {
  if (v === undefined || v === null) return '';
  if (typeof v !== 'number') return String(v);
  if (Number.isNaN(v)) return 'NaN';
  if (!Number.isFinite(v)) return v > 0 ? 'Infinity' : '-Infinity';
  if (Number.isInteger(v)) return String(v);
  return String(+v.toPrecision(12));
}

// A rate as JMeter's Aggregate Report writes its Throughput column (RateRenderer, pattern "#.0"): one decimal, per
// second, and per minute or per hour when fewer than one a second or a minute (34.2/s, 20.7/min, 43.0/hour). The
// unit is "/s", as the Web Insight Report writes it, where JMeter writes "/sec". Twin of report.js formatRate.
function aggregateReportRate(perSecond) {
  if (typeof perSecond !== 'number' || !Number.isFinite(perSecond)) return '#N/A';
  let rate = perSecond, unit = 's';
  if (rate < 1) { rate *= 60; unit = 'min'; }
  if (rate < 1) { rate *= 60; unit = 'hour'; }
  let digits = decimalRound(rate, 1, 'half_even').toFixed(1);
  if (digits.startsWith('0.')) digits = digits.slice(1); // "#.0" writes 0.5 as ".5"
  return `${digits}/${unit}`;
}

// What each kind of value is rounded to before the verdict (both sides), and how its displayed text is read back.
const KINDS = {
  count: { round: x => x, precision: 'exact count' },
  ms: { round: x => (Number.isFinite(x) ? Math.round(dropFloatNoise(x)) : x), precision: 'whole ms' },
  percent: { round: x => decimalRound(x, 2, 'half_even'), precision: '2 decimals' },
  rate: { round: x => decimalRound(x, 2, 'half_even'), precision: '2 decimals' },
  // Web Insight Report 4.4.0 on: the Samplers table writes a rate as JMeter's Aggregate Report writes its Throughput
  // column, and an Apdex at 3 decimals as JMeter's HTML report does (stored as Math.round(x*1000)/1000).
  rate_as_aggregate_report: { round: x => aggregateReportRate(x), text: true, precision: 'as the Aggregate Report writes a rate: 1 decimal, per s, min or hour' },
  apdex_three_decimals: { round: x => (typeof x === 'number' && Number.isFinite(x) ? Math.round(dropFloatNoise(x * 1000)) / 1000 : x), precision: '3 decimals' },
  // The plugin's Math.round(x*100)/100 (SamplerAggregator): its multiply lands exact ties such as 39/40 = 0.975 on 97.5,
  // so they round up as on paper; an exact decimal rounding of the stored double 0.97499999... would give 0.97.
  apdex: { round: x => storedTwoDecimals(x), precision: '2 decimals' },
  // the Samplers tab's Σ Total row is built by report.js: toLocaleString(maximumFractionDigits 2) and toFixed(2)
  total_row_two_decimals: { round: x => decimalRound(x, 2, 'half_up'), precision: '2 decimals (Σ Total row)' },
  // per-second values: stored at 2 decimals by the plugin, drawn whole ms (times) or 2 decimals (rates, %)
  per_second_ms: { round: x => (Number.isFinite(x) ? Math.round(storedTwoDecimals(x)) : x), precision: 'whole ms' },
  per_second_two_decimals: { round: x => storedTwoDecimals(x), precision: '2 decimals' },
  per_second_kilobytes: { round: x => decimalRound(x / 1024, 2, 'half_even'), precision: 'KB/s, 2 decimals' },
  duration: { round: x => formatDurationLikeWebInsightReport(x), text: true, precision: 'as the Duration tile shows it' },
  duration_rounded: { round: x => formatDurationRounded(x), text: true, precision: 'as the Duration tile shows it (5.2.0 on: rounded)' },
  text: { round: x => x, text: true, precision: 'text' },
};
// The Summary tiles' Duration and Throughput as the page writes them, for the run's window (ms) and its rate (/s).
export function summaryTileTexts(format, { durationMs, throughput }) {
  const kinds = summaryTileKinds(format);
  const text = (kind, x) => (KINDS[kind].text ? KINDS[kind].round(x) : formatPlain(KINDS[kind].round(x)));
  return { duration: text(kinds.duration, durationMs), throughput: text(kinds.throughput, throughput) };
}
// Web Insight Report 5.2.0 on writes them as its tables do (F-010, F-017): a duration rounded to the unit it ends on,
// with a space ("6.2 s", "5m 0s"), and the rate as the Samplers Σ Total row writes it ("6.5/s", JMeter's "#.0").
// Up to 5.1.0: the tenths and the seconds cut off ("6.1s", "4m 59s") and the rate at 2 decimals.
function summaryTileKinds(format) {
  return format && format.tilesAsTables
    ? { duration: 'duration_rounded', throughput: 'rate_as_aggregate_report' }
    : { duration: 'duration', throughput: 'rate' };
}

function readShownNumber(text) {
  const t = String(text).replace(/[,\s]/g, '').replace(/ms$|\/s$|%$/i, '');
  if (t === '' || t === 'N/A') return NaN;
  return Number(t);
}
const bothMissingOrSame = (a, b) => a === b || (typeof a === 'number' && typeof b === 'number' && Number.isNaN(a) && Number.isNaN(b));
const hasValue = v => v !== undefined && v !== null && !(typeof v === 'number' && Number.isNaN(v));

// ============================================================================================ HTML / text helpers
const LATIN1_ENTITY_NAMES = 'nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml'.split(' ');
const NAMED_ENTITIES = Object.assign(Object.fromEntries(LATIN1_ENTITY_NAMES.map((n, i) => [n, String.fromCharCode(160 + i)])), {
  amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", euro: '€', ne: '≠', le: '≤', ge: '≥', hellip: '…', mdash: '—', ndash: '–',
  lsquo: '‘', rsquo: '’', ldquo: '“', rdquo: '”', bull: '•', trade: '™', larr: '←', rarr: '→', minus: '−', infin: '∞',
});
function decodeHtml(s) {
  return String(s).replace(/&(#x[0-9a-fA-F]+|#\d+|[A-Za-z][A-Za-z0-9]*);/g, (m, e) => {
    if (e[0] === '#') { const cp = e[1] === 'x' || e[1] === 'X' ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10); return Number.isFinite(cp) ? String.fromCodePoint(cp) : m; }
    return NAMED_ENTITIES[e] ?? m;
  });
}
function stripHtmlComments(s) {
  let previous, out = String(s);
  do { previous = out; out = out.replace(/<!--[\s\S]*?-->/g, ''); } while (out !== previous);
  return out;
}
const keyLabel = wk => { const i = wk.lastIndexOf('|'); return i < 0 ? wk : wk.slice(0, i) + ' | ' + wk.slice(i + 1); };
const htmlText = s => decodeHtml(stripHtmlComments(s).replace(/<[^>]*>/g, ' ')).replace(/\s+/g, ' ').trim();
const escapeHtml = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
// JMeter's error texts are escapeHtml4 + JSON-quoted, then written again as a JS string: undo both.
function decodeJmeterErrorText(s) {
  const once = String(s).replace(/\\(u[0-9a-fA-F]{4}|["\\/bfnrt])/g, (m, c) => (c[0] === 'u' ? String.fromCharCode(parseInt(c.slice(1), 16)) : { '"': '"', '\\': '\\', '/': '/', b: '\b', f: '\f', n: '\n', r: '\r', t: '\t' }[c]));
  return decodeHtml(once);
}
function sliceFrom(text, startMarker, endMarker) {
  const i = text.indexOf(startMarker);
  if (i < 0) return '';
  const j = text.indexOf(endMarker, i + startMarker.length);
  return text.slice(i, j < 0 ? undefined : j);
}
const attribute = (attrs, name) => { const m = attrs.match(new RegExp(`${name}="([^"]*)"`)); return m ? decodeHtml(m[1]) : null; };
const evalJsLiteral = t => vm.runInNewContext('(' + t + ')'); // JMeter's report JS holds bare NaN

// ============================================================================================ Web Insight Report side
function extractChartData(html, htmlPath) {
  const marker = 'var chartData = ';
  const at = html.indexOf(marker);
  if (at < 0) throw new Error('no chartData in ' + htmlPath);
  const from = at + marker.length;
  let data = JSON.parse(html.slice(from, html.indexOf(';\n', from)));
  if (typeof data === 'string') data = JSON.parse(data);
  if (data && typeof data === 'object' && Object.keys(data).length === 0) {
    // External-data mode: the inline value is "{}" and the page loads a sidecar holding window.__WIR_DATA__=<JSON>;
    const sources = (html.match(/<script src="([^"]+\.js)"><\/script>/g) || []).map(s => s.match(/src="([^"]+)"/)[1]).filter(s => !/echarts/i.test(s));
    for (const src of sources) {
      const p = path.join(path.dirname(htmlPath), src);
      if (!fs.existsSync(p)) continue;
      const t = fs.readFileSync(p, 'utf8');
      const prefix = 'window.__WIR_DATA__=';
      if (!t.startsWith(prefix)) continue;
      return { data: JSON.parse(t.slice(prefix.length, t.lastIndexOf(';')).replace(/\["__proto__"\]:/g, '"__proto__":')), storage: `external data file ${src}` };
    }
    throw new Error('inline chartData is empty and no data file was found next to ' + htmlPath);
  }
  return { data, storage: 'inline in the page' };
}

// What the page itself shows (server-rendered by Thymeleaf from the same data): Summary tiles, Top 5, Samplers table,
// Error Summary table, header duration.
function readShownValues(html) {
  const summary = sliceFrom(html, 'id="tab-summary"', 'id="tab-timeline"');
  const tiles = {};
  for (const chunk of summary.split(/class="summary-card(?:\s[^"]*)?"/).slice(1)) {
    const value = chunk.match(/class="card-value"[^>]*>([\s\S]*?)<\/div>/);
    const label = chunk.match(/class="card-label"[^>]*>([\s\S]*?)<\/div>/);
    if (!value || !label) continue;
    const labelText = decodeHtml(stripHtmlComments(label[1]).split('<')[0]).replace(/\s+/g, ' ').trim();
    tiles[labelText] = htmlText(value[1]);
  }
  const topSlowest = [];
  for (const chunk of summary.split('class="top-sampler-row"').slice(1)) {
    const g = re => { const m = chunk.match(re); return m ? htmlText(m[1]) : ''; };
    const nameTitle = chunk.match(/class="top-sampler-name"\s+title="([^"]*)"/);
    topSlowest.push({ name: nameTitle ? decodeHtml(nameTitle[1]) : g(/class="top-sampler-name"[^>]*>([\s\S]*?)<\/span>/), p95: g(/class="top-sampler-value"[^>]*>([\s\S]*?)<\/span>/), mean: g(/class="top-sampler-subvalue"[^>]*>([\s\S]*?)<\/span>/), errors: g(/class="top-sampler-error[^"]*"[^>]*>([\s\S]*?)<\/span>/) });
  }
  const headerDuration = (html.match(/<span>\s*\|\s*Duration:\s*([^<]+)<\/span>/) || [])[1]?.trim() ?? '';
  const tableRows = (tableId) => {
    const table = sliceFrom(html, `id="${tableId}"`, '</table>');
    const body = table.slice(Math.max(0, table.indexOf('<tbody')));
    return [...body.matchAll(/<tr(\s[^>]*)?>([\s\S]*?)<\/tr>/g)].map(m => ({ attrs: m[1] || '', raw: m[2], cells: [...m[2].matchAll(/<td[^>]*>([\s\S]*?)<\/td>/g)].map(c => htmlText(c[1])) }));
  };
  // A cell is found by its column's title, not by its position. Web Insight Report 4.2.14 added "Sent KB/s"
  // before "Apdex" and "Type of error" before "Class"; read by position, every later column was the wrong one
  // and the page showed differences that were not there.
  const tableColumnTitles = (tableId) => {
    const table = sliceFrom(html, `id="${tableId}"`, '</table>');
    const head = table.slice(0, Math.max(0, table.indexOf('<tbody')));
    return [...head.matchAll(/<th[^>]*>([\s\S]*?)<\/th>/g)].map(h => htmlText(h[1]));
  };
  // The titles are JMeter's Aggregate Report words from the release after 5.2.1 on; an older report's follow them here.
  const cellUnder = (titles, row, ...named) => { const i = titles.findIndex(t => named.includes(t)); return i < 0 ? undefined : row.cells[i]; };
  const SAMPLER_COLUMN_TITLES = {
    samples: ['# Samples', 'Samples'], errors: ['Errors'], errorPercent: ['Error %'], mean: ['Average (ms)', 'Mean (ms)'], median: ['Median (ms)'],
    p90: ['90% Line (ms)', 'P90 (ms)'], p95: ['95% Line (ms)', 'P95 (ms)'], p99: ['99% Line (ms)', 'P99 (ms)'], min: ['Min (ms)'], max: ['Max (ms)'],
    throughput: ['Throughput'], receivedKilobytes: ['Received KB/sec', 'Recv KB/s'], sentKilobytes: ['Sent KB/sec', 'Sent KB/s'], apdex: ['Apdex'],
  };
  const samplerColumnTitles = tableColumnTitles('samplerTable');
  const errorColumnTitles = tableColumnTitles('errorSummaryTable');
  const samplerRows = new Map();
  for (const r of tableRows('samplerTable')) {
    // Thymeleaf leaves out an empty attribute, so an empty label has no data-sampler: read its name cell instead.
    let name = attribute(r.attrs, 'data-sampler');
    if (name === null) {
      const span = r.raw.match(/class="sampler-name-text"[^>]*>([\s\S]*?)<\/span>/);
      if (!span || r.cells.length < 14) continue;
      name = htmlText(span[1]);
    }
    samplerRows.set(name, Object.fromEntries(Object.entries(SAMPLER_COLUMN_TITLES).map(([key, named]) => [key, cellUnder(samplerColumnTitles, r, ...named)])));
  }
  const errorRows = [];
  for (const r of tableRows('errorSummaryTable')) {
    let sampler = attribute(r.attrs, 'data-sampler');
    if (sampler === null) {
      if (r.cells.length < 6 || attribute(r.attrs, 'data-error-class') === null) continue;
      sampler = r.cells[0];
    }
    const errorCell = (...named) => cellUnder(errorColumnTitles, r, ...named) ?? '';
    errorRows.push({ sampler, code: errorCell('Response Code'), count: errorCell('Number of errors', 'Count'), percentOfErrors: errorCell('% in errors', '% of Errors'), percentOfAllSamples: errorCell('% in all samples', '% of All Samples') });
  }
  return { tiles, topSlowest, headerDuration, samplerRows, errorRows };
}

// How the page's own script writes a rate, an Apdex and the Σ Total row. All three changed in Web Insight Report
// 4.4.0 (4.2.x: 2 decimals per second, Apdex at 2 decimals, a Σ Total row that adds up the rows). The page carries
// its script, so the answer is read from the report being judged, not from a version number. A page that loads its
// script from a separate file would read as the old format.
export function readReportFormat(html) {
  return {
    ratesAsAggregateReport: html.includes('function formatRate('),
    apdexThreeDecimals: html.includes('function formatApdex('),
    totalRowFromOverall: html.includes('function totalRowFigures('),
    // 5.2.0's tiles are written by Java, not by the script, so its own mark is the footer, which names the version
    // from 5.2.0 on ("Generated by JMeter Web Insight Suite 5.2.0", "JMeter Web Insight Report" from the release after 5.2.1 on)
    tilesAsTables: /Generated by JMeter Web Insight (?:Suite|Report) \d/.test(html),
  };
}

function readWebInsightReport(caseDir, source) {
  const dir = LAYOUT.dirs[source.id] ?? path.join(caseDir, source.id);
  if (!fs.existsSync(dir)) return null;
  let file = path.join(dir, 'web-insight-report.html');
  if (!fs.existsSync(file)) {
    const pages = fs.readdirSync(dir).filter(f => f.endsWith('.html') && f !== 'index.html');
    if (!pages.length) return { ...source, error: `no Web Insight Report page in ${dir}` };
    file = path.join(dir, pages[0]);
  }
  try {
    const html = fs.readFileSync(file, 'utf8');
    const { data, storage } = extractChartData(html, file);
    return { ...source, file, storage, data, shown: readShownValues(html), format: readReportFormat(html) };
  } catch (e) {
    return { ...source, file, error: String(e.message || e) };
  }
}

// ============================================================================================ JMeter side
function readJmeterReport(dir) {
  const dashboardFile = path.join(dir, 'content', 'js', 'dashboard.js');
  if (!fs.existsSync(dashboardFile)) return null;
  const dashboard = fs.readFileSync(dashboardFile, 'utf8');
  const lines = dashboard.split('\n');
  const table = id => {
    const line = lines.find(l => l.includes(`createTable($("#${id}"), `));
    if (!line) return null;
    const from = line.indexOf(', ', line.indexOf('createTable(')) + 2;
    return evalJsLiteral(line.slice(from, line.lastIndexOf(', function(index, item){')));
  };
  const requests = dashboard.match(/var data = (\{"OkPercent".*?\});/);
  const indexFile = path.join(dir, 'index.html');
  const index = fs.existsSync(indexFile) ? fs.readFileSync(indexFile, 'utf8') : '';
  const shownTimes = Object.fromEntries([...index.matchAll(/<td>(Start|End) Time<\/td>\s*<td>"([^"]*)"<\/td>/g)].map(m => [m[1], m[2]]));
  const statisticsFile = path.join(dir, 'statistics.json');
  let statisticsJson = null;
  try { statisticsJson = JSON.parse(fs.readFileSync(statisticsFile, 'utf8')); } catch { /* checked below */ }
  return {
    statistics: table('statisticsTable'), apdex: table('apdexTable'), errors: table('errorsTable'), top5: table('top5ErrorsBySamplerTable'),
    requests: requests ? evalJsLiteral(requests[1]) : null, startShown: shownTimes.Start ?? null, endShown: shownTimes.End ?? null, statisticsJson,
  };
}
function readJmeterGraphs(dir) {
  const file = path.join(dir, 'content', 'js', 'graph.js');
  if (!fs.existsSync(file)) return null;
  const graphs = {};
  let current = null;
  for (const l of fs.readFileSync(file, 'utf8').split('\n')) {
    const m = l.match(/^var (\w+)Infos = \{/);
    if (m) current = m[1];
    const d = l.match(/^\s*data\s*:\s*(\{"result".*\}),\s*$/);
    if (d && current) { graphs[current] = evalJsLiteral(d[1]).result; current = null; }
  }
  return graphs;
}
const seriesIndex = new WeakMap(); // graph -> Map(label -> series), so many labels are not searched one by one
const seriesMap = (graph, label) => {
  if (!graph?.series) return null;
  let index = seriesIndex.get(graph);
  if (!index) { index = new Map(); for (const x of graph.series) if (!index.has(x.label)) index.set(x.label, x); seriesIndex.set(graph, index); }
  const s = index.get(label);
  return s ? new Map(s.data.map(p => [Number(p[0]), p[1]])) : null;
};
const sumMaps = (...maps) => {
  const present = maps.filter(Boolean);
  if (!present.length) return null;
  const out = new Map();
  for (const m of present) for (const [k, v] of m) out.set(k, (out.get(k) ?? 0) + v);
  return out;
};
const jmeterSeriesName = label => (label.trim() ? label : 'EMPTY_SERIE_NAME');
const jmeterCodeSeriesName = code => (code.trim() ? code : 'EMPTY_RES_CODE');

// JMeter's ErrorsSummaryConsumer.getErrorKey, before its HTML/JSON escaping.
function jmeterErrorKey(code, message, failureMessage) {
  let key = code + (message ? '/' + message : '');
  const successCode = /^\d+$/.test(code) && Number(code) >= 200 && Number(code) <= 399;
  if (successCode || (code === '' && failureMessage.trim() !== '')) {
    key = 'Assertion failed';
    if (failureMessage.trim() !== '') key = failureMessage;
  }
  return key;
}

// ============================================================================================ results.jtl (streamed)
function parseQuotedCsvRecord(text) {
  const out = []; let field = '', inQuotes = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (inQuotes) { if (c === '"') { if (text[i + 1] === '"') { field += '"'; i++; } else inQuotes = false; } else field += c; }
    else if (c === '"') inQuotes = true;
    else if (c === ',') { out.push(field); field = ''; }
    else field += c;
  }
  out.push(field);
  return out;
}
const countQuotes = s => { let n = 0; for (let i = s.indexOf('"'); i >= 0; i = s.indexOf('"', i + 1)) n++; return n; };

// The Apdex's F a page's scores were counted against: its own, or 4T in a report made before it read JMeter's.
const apdexToleratedOf = data => data.apdexToleratedThreshold ?? 4 * (data.apdexThreshold ?? 500);

// Max Threads of a distributed run has no one counterpart: a row counts its own engine's threads, and the report adds the
// engines up. That sum is the busiest engine's at least, and every engine's highest together at most.
export function threadsOfSeveralEngines(jtl, wirMaxThreads) {
  const each = [...(jtl?.maxThreadsByEngine ?? [])];
  if (each.length < 2) return null;
  const inside = wirMaxThreads >= jtl.maxThreads && wirMaxThreads <= each.reduce((sum, [, most]) => sum + most, 0);
  return { status: inside ? 'not_applicable' : 'differs', shown: each.map(([engine, most]) => `${most} on ${engine || 'the rest'}`).join(', '),
    note: `A distributed run: each row counts its own engine's threads, and the report adds the engines up${inside ? '' : ', but this is not between the busiest engine and all of them together'}.` };
}

// One pass over results.jtl. Keeps only what the checks need (per-label per-second elapsed lists for the percentile
// charts, the error cross table, the first 500 failures), so a 1.2 M-row file stays well within memory.
// recordsOfTheRun: the failed requests that the report of the run lists; swaps says which of them changed places at the 500th.
export async function readResultsFile(file, { startIsTimestamp, apdexThreshold, apdexToleratedThreshold, recordsOfTheRun = [] }) {
  const r = {
    rows: 0, malformedRows: 0, transactionControllerRows: 0, emptyTransactionControllerRows: 0, failedRows: 0, failedRowsWithoutTransactionControllers: 0,
    firstStart: Infinity, lastEnd: -Infinity, maxThreads: -Infinity, maxThreadsByEngine: new Map(), threadColumn: null, columns: [], missingColumns: [],
    errorCross: new Map(), failedWithoutTransactionControllersByCode: new Map(), firstFailures: [], swaps: null,
    elapsedByLabelSecondStart: new Map(), elapsedByLabelSecondEnd: new Map(), totalBySecondStart: new Map(), totalBySecondEnd: new Map(),
    apdex: { satisfied: 0, tolerated: 0, total: 0 },
  };
  let header = null, ix = {}, pending = null, pendingQuotes = 0, places = null;
  const optional = ['responseCode', 'responseMessage', 'threadName', 'failureMessage', 'bytes', 'sentBytes', 'grpThreads', 'allThreads', 'Latency', 'Connect'];
  const pushElapsed = (map, label, second, value) => {
    let bySecond = map.get(label); if (!bySecond) map.set(label, (bySecond = new Map()));
    const list = bySecond.get(second); if (list) list.push(value); else bySecond.set(second, [value]);
  };
  const addTotal = (map, second, value) => { const a = map.get(second); if (a) { a[0] += value; a[1]++; } else map.set(second, [value, 1]); };
  const onRecord = f => {
    if (!header) {
      header = f.map((h, i) => (i === 0 ? h.replace(/^﻿/, '') : h).trim());
      for (const [i, h] of header.entries()) ix[h] = i;
      r.columns = header;
      for (const req of ['timeStamp', 'elapsed', 'label', 'success']) if (ix[req] === undefined) throw new Error(`results.jtl has no "${req}" column`);
      r.missingColumns = optional.filter(c => ix[c] === undefined);
      r.threadColumn = ix.allThreads !== undefined ? 'allThreads' : ix.grpThreads !== undefined ? 'grpThreads' : null;
      places = changedPlaces(recordsOfTheRun, ix.threadName !== undefined, ix.IdleTime !== undefined);
      return;
    }
    if (f.length < header.length) { r.malformedRows++; return; }
    const ts = Number(f[ix.timeStamp]), elapsed = Number(f[ix.elapsed]);
    if (!Number.isFinite(ts) || !Number.isFinite(elapsed)) { r.malformedRows++; return; }
    const start = startIsTimestamp ? ts : ts - elapsed, end = start + elapsed;
    const label = f[ix.label];
    const code = ix.responseCode !== undefined ? f[ix.responseCode] : '';
    const message = ix.responseMessage !== undefined ? f[ix.responseMessage] : '';
    const failureMessage = ix.failureMessage !== undefined ? f[ix.failureMessage] : '';
    const success = f[ix.success].toLowerCase() === 'true';
    const isTransactionController = message.startsWith('Number of samples in transaction');
    const isEmptyTransactionController = message.startsWith('Number of samples in transaction : 0');
    // its own time: a file stamped by the end gives the start less the time the sample took and paused (IdleTime)
    const idle = ix.IdleTime !== undefined ? Number(f[ix.IdleTime]) || 0 : 0, began = startIsTimestamp ? ts : start - idle;
    const own = { start: began, end: began + Math.max(0, elapsed) + idle, label, code, user: ix.threadName !== undefined ? f[ix.threadName] : '' };
    places.goesOn(own, isTransactionController ? Number(message.match(/\d+/)?.[0]) || 0 : 0);
    r.rows++;
    if (isTransactionController) r.transactionControllerRows++;
    if (isEmptyTransactionController) r.emptyTransactionControllerRows++;
    if (start < r.firstStart) r.firstStart = start;
    if (end > r.lastEnd) r.lastEnd = end;
    if (r.threadColumn) {
      const t = Number(f[ix[r.threadColumn]]);
      if (t > r.maxThreads) r.maxThreads = t;
      // The engine: its Hostname, and the host:port that -R puts in front of a remote thread's name
      const engine = `${ix.Hostname !== undefined ? f[ix.Hostname] : ''} ${/^\S+?:\d+(?=-)/.exec(ix.threadName !== undefined ? f[ix.threadName] : '')?.[0] ?? ''}`.trim();
      if (!(t <= r.maxThreadsByEngine.get(engine))) r.maxThreadsByEngine.set(engine, t);
    }
    if (!isEmptyTransactionController) {
      r.apdex.total++;
      if (success) { if (elapsed <= apdexThreshold) r.apdex.satisfied++; else if (elapsed <= apdexToleratedThreshold) r.apdex.tolerated++; }
      const secondStart = start - (((start % 1000) + 1000) % 1000), secondEnd = end - (((end % 1000) + 1000) % 1000);
      pushElapsed(r.elapsedByLabelSecondStart, label, secondStart, elapsed);
      pushElapsed(r.elapsedByLabelSecondEnd, label, secondEnd, elapsed);
      addTotal(r.totalBySecondStart, secondStart, elapsed);
      addTotal(r.totalBySecondEnd, secondEnd, elapsed);
    }
    if (!success) {
      r.failedRows++;
      const wirKey = label + '|' + code;
      let cross = r.errorCross.get(wirKey);
      if (!cross) r.errorCross.set(wirKey, (cross = { sampler: label, code, total: 0, transactionControllerRows: 0, byJmeterKey: new Map() }));
      cross.total++;
      if (isTransactionController) cross.transactionControllerRows++;
      else {
        r.failedRowsWithoutTransactionControllers++;
        const key = jmeterErrorKey(code, message, failureMessage);
        cross.byJmeterKey.set(key, (cross.byJmeterKey.get(key) ?? 0) + 1);
        r.failedWithoutTransactionControllersByCode.set(code, (r.failedWithoutTransactionControllersByCode.get(code) ?? 0) + 1);
        // The report keeps the first 500 failed requests; a transaction's own row is none (F-045).
        if (r.firstFailures.length < FIRST_ERRORS_KEPT) r.firstFailures.push(own);
        places.read(own);
      }
    }
  };
  const onLine = rawLine => {
    const line = rawLine.endsWith('\r') ? rawLine.slice(0, -1) : rawLine;
    if (pending !== null) {
      pending += '\n' + line; pendingQuotes += countQuotes(line);
      if (pendingQuotes % 2 === 0) { const t = pending; pending = null; onRecord(parseQuotedCsvRecord(t)); }
      return;
    }
    if (line === '') return;
    if (line.indexOf('"') < 0) { onRecord(line.split(',')); return; }
    const q = countQuotes(line);
    if (q % 2 === 1) { pending = line; pendingQuotes = q; return; }
    onRecord(parseQuotedCsvRecord(line));
  };
  let carry = '';
  for await (const chunk of fs.createReadStream(file, { encoding: 'utf8', highWaterMark: 1 << 20 })) {
    const text = carry + chunk;
    const lines = text.split('\n');
    carry = lines.pop();
    for (const l of lines) onLine(l);
  }
  if (carry) onLine(carry);
  if (pending !== null) onRecord(parseQuotedCsvRecord(pending));
  if (!header) throw new Error('results.jtl is empty');
  if (!Number.isFinite(r.maxThreads)) r.maxThreads = null;
  r.swaps = places?.swaps() ?? NO_SWAPS;
  return r;
}

// commons-math Percentile, EstimationType.LEGACY (JMeter's HTML report), on a sorted array.
function percentileLegacy(sorted, p) {
  const n = sorted.length;
  if (!n) return NaN;
  if (n === 1) return sorted[0];
  const pos = (p / 100) * (n + 1);
  if (pos < 1) return sorted[0];
  if (pos >= n) return sorted[n - 1];
  const f = Math.floor(pos);
  return sorted[f - 1] + (pos - f) * (sorted[f] - sorted[f - 1]);
}
// R-7 (linear interpolation at p(n-1)): the plugin's own per-second method, shown in notes only.
function percentileR7(sorted, p) {
  const n = sorted.length;
  if (!n) return NaN;
  const pos = (p / 100) * (n - 1), lo = Math.floor(pos);
  return lo + 1 < n ? sorted[lo] + (pos - lo) * (sorted[lo + 1] - sorted[lo]) : sorted[n - 1];
}
const PER_SECOND_PERCENTILES = [['p50', 50], ['p90', 90], ['p95', 95], ['p99', 99]];
function perSecondPercentiles(elapsedByLabelSecond) { // label -> second -> {p50L.., max, p50R..}
  const out = new Map();
  for (const [label, bySecond] of elapsedByLabelSecond) {
    const m = new Map();
    for (const [second, list] of bySecond) {
      const sorted = Float64Array.from(list).sort();
      const v = { max: sorted[sorted.length - 1], n: sorted.length };
      for (const [k, p] of PER_SECOND_PERCENTILES) { v[k] = percentileLegacy(sorted, p); v[k + 'R7'] = percentileR7(sorted, p); }
      m.set(second, v);
    }
    out.set(label, m);
  }
  return out;
}

// ============================================================================================ comparison rows
function makeRowCollector() {
  const rows = [];
  // A single check. noCounterpart: JMeter's report has no counterpart; the reference is results.jtl computed JMeter's way.
  function check({ source, section, item, label = '', wirExact, wirShown = null, jmeterExact, jmeterShown = null, kind, reference, note = '', noCounterpart = false, status = null }) {
    const k = KINDS[kind];
    const notes = [];
    let st = status;
    let wirRounded, jmeterRounded;
    if (!st) {
      if (!hasValue(wirExact) && !hasValue(jmeterExact)) {
        st = bothMissingOrSame(wirExact, jmeterExact) ? (noCounterpart ? 'no_counterpart' : 'equal') : 'differs';
        notes.push('no value on either side');
      } else if (!hasValue(wirExact) || !hasValue(jmeterExact)) {
        st = 'differs';
        notes.push(!hasValue(wirExact) ? 'no value in the Web Insight Report' : 'no value in the reference');
      } else {
        wirRounded = k.round(wirExact); jmeterRounded = k.round(jmeterExact);
        let equal = bothMissingOrSame(wirRounded, jmeterRounded);
        if (wirShown !== null && wirShown !== undefined && wirShown !== '') {
          const shown = k.text ? String(wirShown).trim() : readShownNumber(wirShown);
          if (!bothMissingOrSame(shown, wirRounded)) notes.push(`The page shows ${wirShown} but the report's own data rounds to ${formatPlain(wirRounded)}.`);
          if (!bothMissingOrSame(shown, jmeterRounded)) { if (equal) notes.push(`The page shows ${wirShown}; the reference at display precision is ${formatPlain(jmeterRounded)}.`); equal = false; }
        }
        st = equal ? (noCounterpart ? 'no_counterpart' : 'equal') : 'differs';
      }
    }
    if (noCounterpart && st !== 'not_applicable') notes.unshift(`No counterpart in JMeter's HTML report; checked against results.jtl: ${st === 'differs' ? 'differs' : 'equal'}.`);
    let diff = null, diffPercent = null;
    if (typeof wirExact === 'number' && typeof jmeterExact === 'number' && Number.isFinite(wirExact) && Number.isFinite(jmeterExact)) {
      diff = wirExact - jmeterExact;
      diffPercent = jmeterExact !== 0 ? (diff / Math.abs(jmeterExact)) * 100 : diff === 0 ? 0 : null;
    }
    const row = {
      source, section, item, label, wir_exact: wirExact ?? null, wir_shown: wirShown ?? null, jmeter_exact: jmeterExact ?? null, jmeter_shown: jmeterShown ?? null,
      diff, diff_pct: diffPercent, status: st, reference, note: [...notes, note].filter(Boolean).join(' '),
      wir_at_display_precision: wirRounded ?? null, jmeter_at_display_precision: jmeterRounded ?? null,
    };
    if (k) row.precision = k.precision;
    rows.push(row);
    return row;
  }
  return { rows, check };
}
const toFixedOrBlank = (v, d) => (typeof v === 'number' && Number.isFinite(v) ? v.toFixed(d) : formatPlain(v));

// ============================================================================================ Summary
function compareSummary(ctx, src) {
  const { check, jmeter, jtl } = ctx;
  const W = src.data, shown = src.shown.tiles, S = src.id, section = 'Summary';
  const overall = W.overall ?? {};
  const ex = k => overall.exact?.[k] ?? overall[k];
  const total = jmeter.statistics?.overall?.data ?? [];
  const tcNote = jtl && jtl.transactionControllerRows
    ? `results.jtl has ${groupThousands(jtl.transactionControllerRows)} transaction-controller rows: JMeter's Total leaves them out; the Web Insight Report counts top-level samples (transaction parents in, their children out).`
    : '';
  const topSamples = overall.totalSamples ?? W.topLevelSampleCount;
  const topErrors = W.topLevelErrorCount;
  check({ source: S, section, item: 'Total Samples', wirExact: topSamples, wirShown: shown['Total Samples'], jmeterExact: total[1], jmeterShown: formatPlain(total[1]), kind: 'count', reference: "JMeter Statistics: Total, #Samples", note: tcNote });
  const errorRate = hasValue(topErrors) && topSamples ? (topErrors * 100) / topSamples : ex('errorRate');
  check({ source: S, section, item: 'Error Rate', wirExact: errorRate, wirShown: shown['Error Rate'], jmeterExact: total[3], jmeterShown: toFixedOrBlank(total[3], 2) + '%', kind: 'percent', reference: 'JMeter Statistics: Total, Error %', note: tcNote });
  check({ source: S, section, item: 'Error Rate vs Requests Summary KO %', wirExact: errorRate, wirShown: shown['Error Rate'], jmeterExact: jmeter.requests?.KoPercent, jmeterShown: toFixedOrBlank(jmeter.requests?.KoPercent, 2) + '%', kind: 'percent', reference: 'JMeter Requests Summary pie: KO %' });
  const wirDuration = W.runWindow ? W.runWindow.end - W.runWindow.start : (ex('duration') ?? NaN) * 1000;
  const jmeterWindow = total[1] && total[11] ? (total[1] / total[11]) * 1000 : NaN;
  const tileKinds = summaryTileKinds(src.format), tileTexts = summaryTileTexts(src.format, { durationMs: jmeterWindow, throughput: total[11] });
  check({ source: S, section, item: 'Duration', wirExact: wirDuration, wirShown: shown.Duration, jmeterExact: jmeterWindow, jmeterShown: `${tileTexts.duration} (JMeter shows no duration)`, kind: tileKinds.duration, reference: "JMeter's own window: Total #Samples / Total Transactions/s (first start to last end of the rows in its Total)", note: 'Exact values in ms.' + (src.shown.headerDuration && src.shown.headerDuration !== shown.Duration ? ` The page header says ${src.shown.headerDuration}.` : '') });
  const percentileNote = PERCENTILE_DEFINITIONS_NOTE;
  check({ source: S, section, item: '95% Line, whole run', wirExact: ex('p95'), wirShown: shown['95% Line, whole run'] ?? shown['P95, whole run'], jmeterExact: total[9], jmeterShown: toFixedOrBlank(total[9], 2), kind: 'ms', reference: 'JMeter Statistics: Total, 95th pct', note: percentileNote });
  check({ source: S, section, item: '99% Line, whole run', wirExact: ex('p99'), wirShown: shown['99% Line, whole run'] ?? shown['P99, whole run'], jmeterExact: total[10], jmeterShown: toFixedOrBlank(total[10], 2), kind: 'ms', reference: 'JMeter Statistics: Total, 99th pct', note: percentileNote });
  check({ source: S, section, item: 'Throughput', wirExact: overall.throughput, wirShown: shown.Throughput, jmeterExact: total[11], jmeterShown: tileTexts.throughput, kind: tileKinds.throughput, reference: 'JMeter Statistics: Total, Transactions/s', note: tcNote });
  const apdexTotal = jmeter.apdex?.overall?.data ?? [];
  const thresholds = apdexTotal.length ? `JMeter thresholds ${apdexTotal[1]} / ${apdexTotal[2]} ms, Web Insight Report ${W.apdexThreshold} / ${apdexToleratedOf(W)} ms${apdexTotal[1] !== W.apdexThreshold || apdexTotal[2] !== apdexToleratedOf(W) ? ': NOT the same thresholds' : ''}.` : '';
  const rawApdex = jtl && jtl.apdex.total ? (jtl.apdex.satisfied + jtl.apdex.tolerated / 2) / jtl.apdex.total : null;
  check({ source: S, section, item: 'Apdex', wirExact: overall.apdex, wirShown: shown['Apdex Score'], jmeterExact: apdexTotal[0], jmeterShown: toFixedOrBlank(apdexTotal[0], 3), kind: 'apdex', reference: 'JMeter APDEX: Total', note: `${thresholds} Both count every row of the results file but an empty transaction.${rawApdex !== null ? ` results.jtl (satisfied + tolerated/2) / all rows = ${formatPlain(rawApdex)}.` : ''}` });
  const engines = threadsOfSeveralEngines(jtl, overall.maxThreads);
  check({ source: S, section, item: 'Max Threads', wirExact: overall.maxThreads, wirShown: shown['Max Threads'], jmeterExact: jtl?.maxThreads ?? null, jmeterShown: engines ? `${engines.shown} (results.jtl)` : jtl?.maxThreads != null ? `${jtl.maxThreads} (results.jtl)` : '', kind: 'count', reference: `results.jtl: max ${jtl?.threadColumn ?? 'allThreads'}`, noCounterpart: true, status: engines?.status ?? null, note: engines ? engines.note : jtl && !jtl.threadColumn ? 'results.jtl has no allThreads or grpThreads column.' : '' });

  // Top 5 Slowest Samplers (by 95% Line): the page's list vs the 5 highest 95th pct in JMeter's Statistics, same order.
  const jmeterItems = (jmeter.statistics?.items ?? []).map(i => i.data).filter(d => Number.isFinite(d[9]));
  const jmeterTop = [...jmeterItems].sort((a, b) => b[9] - a[9]).slice(0, 5);
  const wirByName = new Map((W.samplers ?? []).map(s => [s.name, s]));
  const wirTop = src.shown.topSlowest.length ? src.shown.topSlowest : [];
  for (let i = 0; i < Math.max(wirTop.length, jmeterTop.length); i++) {
    const w = wirTop[i], j = jmeterTop[i];
    const ws = w ? wirByName.get(w.name) : null;
    const wP95 = ws ? (ws.exact?.p95 ?? ws.p95) : null;
    let status = 'differs', note = '';
    if (w && j) {
      const sameName = w.name === j[0], sameValue = Math.round(wP95) === Math.round(j[9]);
      const shownOk = readShownNumber(w.p95.replace(/^(?:95% Line|p95):\s*/, '')) === Math.round(j[9]);
      if (sameName && sameValue && shownOk) status = 'equal';
      else if (!sameName && sameValue && shownOk) { status = 'equal'; note = 'Tie at display precision: the two reports order equal P95 values differently.'; }
      else note = sameName ? 'Same sampler, different P95 at display precision.' : 'Different sampler at this rank.';
    } else note = w ? 'JMeter has fewer than 5 samplers with a 95th pct.' : 'The Web Insight Report lists fewer than 5.';
    ctx.rows.push({
      source: S, section, item: `Top 5 Slowest Samplers (by 95% Line), rank ${i + 1}`, label: w?.name ?? j?.[0] ?? '', wir_exact: wP95, wir_shown: w ? `${w.name}: ${w.p95}, ${w.mean}${w.errors ? ', ' + w.errors : ''}` : null,
      jmeter_exact: j ? j[9] : null, jmeter_shown: j ? `${j[0]}: 95th pct ${toFixedOrBlank(j[9], 2)}, average ${toFixedOrBlank(j[4], 2)}` : null,
      diff: hasValue(wP95) && j ? wP95 - j[9] : null, diff_pct: hasValue(wP95) && j && j[9] ? ((wP95 - j[9]) / j[9]) * 100 : null, status,
      reference: 'JMeter Statistics: the 5 highest 95th pct, in order', note: (note + ' Mean and error % of each sampler are checked in the Samplers section.').trim(), precision: 'whole ms',
    });
  }

  // Start / End: JMeter shows them to the minute, in the generating JVM's time zone.
  const minuteFormat = new Intl.DateTimeFormat('en-US', { year: '2-digit', month: 'numeric', day: 'numeric', hour: 'numeric', minute: '2-digit' });
  const normalizeSpaces = s => String(s ?? '').replace(/[  ]/g, ' ');
  for (const [item, wirValue, jmeterShown, jtlValue] of [['Start (to the minute)', W.runWindow?.start, jmeter.startShown, jtl?.firstStart], ['End (to the minute)', W.runWindow?.end, jmeter.endShown, jtl?.lastEnd]]) {
    const wirText = hasValue(wirValue) ? normalizeSpaces(minuteFormat.format(wirValue)) : null;
    check({ source: S, section, item, wirExact: wirText, wirShown: null, jmeterExact: jmeterShown ? normalizeSpaces(jmeterShown) : null, jmeterShown: jmeterShown ?? null, kind: 'text', reference: `JMeter Test and Report information: ${item.split(' ')[0]} Time`, note: `The Web Insight Report keeps the exact time (chartData runWindow: ${hasValue(wirValue) ? new Date(wirValue).toISOString() : 'none'}); results.jtl ${item.startsWith('Start') ? 'first start' : 'last end'}: ${Number.isFinite(jtlValue) ? new Date(jtlValue).toISOString() : 'n/a'}${hasValue(wirValue) && Number.isFinite(jtlValue) && wirValue !== jtlValue ? ' (differs from the report)' : ''}. The Web Insight Report shows no start/end on its Summary tab.` });
  }
}

// ============================================================================================ Samplers
const SAMPLER_METRICS = [
  { item: 'Samples', wir: s => s.count, jmeterIndex: 1, kind: 'count', shown: 'samples' },
  { item: 'Errors', wir: s => s.errorCount, jmeterIndex: 2, kind: 'count', shown: 'errors' },
  { item: 'Error %', wir: s => (s.count ? (s.errorCount * 100) / s.count : s.exact?.errorRate ?? s.errorRate), jmeterIndex: 3, kind: 'percent', shown: 'errorPercent', jmeterDecimals: 2, suffix: '%' },
  { item: 'Mean', wir: s => s.exact?.mean ?? s.mean, jmeterIndex: 4, kind: 'ms', shown: 'mean', jmeterDecimals: 2 },
  { item: 'Min', wir: s => s.exact?.min ?? s.min, jmeterIndex: 5, kind: 'ms', shown: 'min' },
  { item: 'Max', wir: s => s.exact?.max ?? s.max, jmeterIndex: 6, kind: 'ms', shown: 'max' },
  { item: 'Median', wir: s => s.exact?.median ?? s.median, jmeterIndex: 7, kind: 'ms', shown: 'median', jmeterDecimals: 2 },
  { item: 'P90', wir: s => s.exact?.p90 ?? s.p90, jmeterIndex: 8, kind: 'ms', shown: 'p90', jmeterDecimals: 2 },
  { item: 'P95', wir: s => s.exact?.p95 ?? s.p95, jmeterIndex: 9, kind: 'ms', shown: 'p95', jmeterDecimals: 2 },
  { item: 'P99', wir: s => s.exact?.p99 ?? s.p99, jmeterIndex: 10, kind: 'ms', shown: 'p99', jmeterDecimals: 2 },
  { item: 'Throughput', wir: s => s.exact?.throughput ?? s.throughput, jmeterIndex: 11, kind: 'rate', shown: 'throughput', jmeterDecimals: 2, suffix: '/s' },
  { item: 'Received KB/s', wir: s => (s.exact?.receivedBytesPerSec ?? s.receivedBytesPerSec) / 1024, jmeterIndex: 12, kind: 'rate', shown: 'receivedKilobytes', jmeterDecimals: 2 },
  { item: 'Sent KB/s', wir: s => (s.exact?.sentBytesPerSec ?? s.sentBytesPerSec) / 1024, jmeterIndex: 13, kind: 'rate', shown: 'sentKilobytes', jmeterDecimals: 2, note: 'A column of the Samplers table from Web Insight Report 4.2.14 on; before that only chartData and the CSV export carry it.' },
  { item: 'Apdex', wir: s => s.apdex, jmeterIndex: null, kind: 'apdex', shown: 'apdex' },
];
const PERCENTILE_ITEMS = new Set(['Median', 'P90', 'P95', 'P99']);
// Why a percentile can differ with no error on either side. Web Insight Report 4.2.x estimated with a t-digest.
const PERCENTILE_DEFINITIONS_NOTE = "JMeter's HTML report interpolates between samples (statistic_window=-1, commons-math LEGACY). The Web Insight Report gives the exact value at the rank, as JMeter's Aggregate Report does (4.2.x: a t-digest estimate), so the two differ on few samples.";

// One cell of the Σ Total row as report.js sigmaTotalCellTexts writes it from 4.4.0 on, each as the rows below it are:
// counts and ms whole, Error % and KB/s at two decimals, the rate as the Aggregate Report writes it, Apdex at three.
function sigmaTotalCellText(m, value) {
  if (m.item === 'Throughput') return aggregateReportRate(value);
  const number = typeof value === 'number' && Number.isFinite(value) ? value : 0;
  if (m.item === 'Error %') return decimalRound(number, 2, 'half_even').toFixed(2) + '%';
  if (m.item === 'Received KB/s' || m.item === 'Sent KB/s') return decimalRound(number, 2, 'half_even').toFixed(2);
  if (m.item === 'Apdex') return decimalRound(number, 3, 'half_even').toFixed(3);
  return String(Math.round(number));
}

function compareSamplers(ctx, src) {
  const { check, jmeter } = ctx;
  const W = src.data, S = src.id, section = 'Samplers';
  const statsItems = new Map((jmeter.statistics?.items ?? []).map(i => [i.data[0], i]));
  const apdexItems = new Map((jmeter.apdex?.items ?? []).map(i => [i.data[3], i.data]));
  const wirSamplers = W.samplers ?? [];
  const wirByName = new Map(wirSamplers.map(s => [s.name, s]));
  const children = new Set(Object.values(W.transactionHierarchy ?? {}).flat());
  const labels = [...new Set([...wirSamplers.map(s => s.name), ...statsItems.keys()])].sort();
  for (const label of labels) {
    const s = wirByName.get(label), item = statsItems.get(label);
    if (!s || !item) {
      check({ source: S, section, item: 'Sampler present in both reports', label, wirExact: s ? 'present' : 'absent', jmeterExact: item ? 'present' : 'absent', kind: 'text', reference: 'JMeter Statistics table rows', note: !item ? 'JMeter has no Statistics row for this label.' : 'The Web Insight Report has no row for this label.' });
      continue;
    }
    const shownRow = src.shown.samplerRows.get(label);
    const roleNote = children.has(label) ? 'Transaction child in this report (hidden by default, left out of its totals). ' : s.isTransactionController ? 'Transaction controller. ' : item.isController ? 'JMeter marks it a transaction controller. ' : '';
    for (const m of SAMPLER_METRICS) {
      const jmeterValue = m.jmeterIndex === null ? apdexItems.get(label)?.[0] : item.data[m.jmeterIndex];
      const kind = m.item === 'Throughput' && src.format.ratesAsAggregateReport ? 'rate_as_aggregate_report' : m.kind === 'apdex' && src.format.apdexThreeDecimals ? 'apdex_three_decimals' : m.kind;
      const jmeterShown = kind === 'rate_as_aggregate_report' ? aggregateReportRate(jmeterValue) : m.kind === 'apdex' ? toFixedOrBlank(jmeterValue, 3) : m.jmeterDecimals ? toFixedOrBlank(jmeterValue, m.jmeterDecimals) + (m.suffix === '%' ? '%' : '') : formatPlain(jmeterValue);
      const reference = m.jmeterIndex === null ? 'JMeter APDEX table' : `JMeter Statistics: ${m.item === 'Samples' ? '#Samples' : m.item === 'Errors' ? 'FAIL' : m.item}`;
      check({ source: S, section, item: m.item, label, wirExact: m.wir(s), wirShown: m.shown && shownRow ? shownRow[m.shown] : null, jmeterExact: jmeterValue, jmeterShown, kind, reference, note: (roleNote + (m.note ?? '') + (PERCENTILE_ITEMS.has(m.item) ? ' ' + PERCENTILE_DEFINITIONS_NOTE : '') + (!shownRow && m.shown ? ' Row not found in the page table.' : '')).trim() });
    }
  }
  // The Σ Total row (report.js updateTotalRow, shown only when Σ Total is ticked): sums of per-sampler counts AND rates,
  // count-weighted means of the stored (2-decimal) per-sampler values, overall.* percentiles, transaction children skipped.
  const total = jmeter.statistics?.overall?.data ?? [];
  let n = 0, errors = 0, weightedMean = 0, minRt = Infinity, maxRt = 0, throughput = 0, receivedKilobytes = 0, weightedApdex = 0;
  for (const s of wirSamplers) {
    if (children.has(s.name)) continue;
    const count = s.count || 0;
    n += count; errors += s.errorCount || 0; weightedMean += (s.mean || 0) * count;
    if (s.min != null && s.min < minRt) minRt = s.min;
    if ((s.max || 0) > maxRt) maxRt = s.max;
    throughput += s.throughput || 0; receivedKilobytes += (s.receivedBytesPerSec || 0) / 1024; weightedApdex += (s.apdex || 0) * count;
  }
  const overall = W.overall ?? {};
  let totalRow = {
    Samples: n, Errors: errors, 'Error %': n ? (errors / n) * 100 : 0, Mean: n ? weightedMean / n : 0, Min: minRt === Infinity ? 0 : minRt, Max: maxRt,
    Median: overall.median, P90: overall.p90, P95: overall.p95, P99: overall.p99, Throughput: throughput, 'Received KB/s': receivedKilobytes, Apdex: n ? Math.round((weightedApdex / n) * 100) / 100 : 0,
  };
  // From Web Insight Report 4.4.0 the row is the whole run's figures (report.js totalRowFigures): chartData.overall,
  // as JMeter's Aggregate Report computes its TOTAL row, and each cell is written as the rows below it are. The rows
  // are added up only for a payload without the whole-run counts.
  const totalFromOverall = src.format.totalRowFromOverall;
  if (totalFromOverall) {
    const counted = overall.totalSamples != null && overall.totalErrors != null && overall.min != null && overall.max != null;
    const samples = counted ? overall.totalSamples : n, failed = counted ? overall.totalErrors : errors;
    const kilobytes = bytes => (bytes != null ? bytes / 1024 : null);
    totalRow = {
      Samples: samples, Errors: failed, 'Error %': samples > 0 ? (failed / samples) * 100 : 0, Mean: overall.mean, Min: counted ? overall.min : totalRow.Min, Max: counted ? overall.max : totalRow.Max,
      Median: overall.median, P90: overall.p90, P95: overall.p95, P99: overall.p99, Throughput: overall.throughput,
      'Received KB/s': kilobytes(overall.receivedBytesPerSec), 'Sent KB/s': kilobytes(overall.sentBytesPerSec), Apdex: overall.apdex,
    };
  }
  const localeTwo = v => (typeof v === 'number' ? decimalRound(v, 2, 'half_up').toLocaleString('en-US', { maximumFractionDigits: 2 }) : '');
  const totalRowNote = 'Σ Total row of the Samplers tab, built by the page script when Σ Total is ticked (off by default); value computed with its formula.';
  for (const m of SAMPLER_METRICS) {
    const label = 'Σ Total';
    if (m.item === 'Sent KB/s' && !totalFromOverall) {
      check({ source: S, section, item: m.item, label, wirExact: null, jmeterExact: total[13], jmeterShown: toFixedOrBlank(total[13], 2), kind: 'rate', reference: 'JMeter Statistics: Total, Sent', status: 'not_applicable', note: 'The Σ Total row has no Sent KB/s column.' });
      continue;
    }
    const jmeterValue = m.jmeterIndex === null ? jmeter.apdex?.overall?.data?.[0] : total[m.jmeterIndex];
    const kind = totalFromOverall
      ? (m.item === 'Throughput' && src.format.ratesAsAggregateReport ? 'rate_as_aggregate_report' : m.kind === 'apdex' && src.format.apdexThreeDecimals ? 'apdex_three_decimals' : m.kind)
      : m.kind === 'count' || m.kind === 'apdex' ? m.kind : 'total_row_two_decimals';
    const value = totalRow[m.item];
    const shownText = totalFromOverall ? sigmaTotalCellText(m, value) : m.kind === 'count' ? localeTwo(value) : m.item === 'Error %' ? (typeof value === 'number' ? value.toFixed(2) + '%' : '') : m.item === 'Apdex' ? (typeof value === 'number' ? value.toFixed(2) : '') : localeTwo(value) + (m.item === 'Throughput' ? '/s' : '');
    let note = totalRowNote;
    if (totalFromOverall) {
      note += " The whole run's figures (chartData.overall), as JMeter's Aggregate Report computes its TOTAL row.";
      if (PERCENTILE_ITEMS.has(m.item)) note += ' ' + PERCENTILE_DEFINITIONS_NOTE;
    } else {
      if (m.item === 'Throughput' || m.item === 'Received KB/s') note += ' It adds up the per-sampler rates (F10); JMeter divides all samples by the whole run, as the Summary tile does.';
      if (PERCENTILE_ITEMS.has(m.item)) note += ' Shows overall.* (t-digest of the merged digests) at 2 decimals.';
      if (m.item === 'Mean') note += ' Count-weighted mean of the stored 2-decimal per-sampler means, shown at 2 decimals.';
    }
    check({ source: S, section, item: m.item, label, wirExact: value, wirShown: shownText, jmeterExact: jmeterValue, jmeterShown: kind === 'rate_as_aggregate_report' ? aggregateReportRate(jmeterValue) : m.kind === 'apdex' ? toFixedOrBlank(jmeterValue, 3) : m.jmeterDecimals ? toFixedOrBlank(jmeterValue, 2) : formatPlain(jmeterValue), kind, reference: m.jmeterIndex === null ? 'JMeter APDEX: Total' : `JMeter Statistics: Total, ${m.item}`, note });
  }
  if (statsItems.has('Total')) ctx.notes.add('A sampler is named "Total": JMeter\'s statistics.json overwrites its Total entry with it; this comparison reads the Statistics table (dashboard.js), which keeps both rows.');
}

// ============================================================================================ Errors
// What the report's Error Details and Error Timeline should list, from results.jtl: the first FIRST_ERRORS_KEPT failed
// requests of the file as [start, label, code], by start, then sampler and user (WIR sorts what it kept), and whether the report
// should say it kept only those. A Transaction Controller's own row is no failed request: WIR's Errors tab leaves it out of
// every view (re-test F-045). swaps: the places that changed at the cut of the report of the run, which changedPlaces finds.
export function expectedErrorRecords(jtl, swaps = { left: [], taken: [] }) {
  const byText = (a, b) => (a < b ? -1 : a > b ? 1 : 0);
  const kept = jtl.firstFailures.filter(f => !swaps.left.includes(f)).concat(swaps.taken);
  return { expected: kept.sort((a, b) => a.start - b.start || byText(a.label, b.label) || byText(a.user, b.user)).map(f => [f.start, f.label, f.code]), truncated: jtl.failedRowsWithoutTransactionControllers > FIRST_ERRORS_KEPT };
}
const recordKey = (start, sampler, code, user = '') => [start, sampler, String(code), user].join('\u0000');
const NO_SWAPS = { left: [], taken: [], notJudged: null };
// The report of the run gets its samples from JMeter, not from the file, and JMeter hands them to one after the other. When it lacks
// processor time, seconds pass in between, and thousands of requests of other users. So past FIRST_ERRORS_KEPT the report may rightly
// list some that the file has later (taken), for as many before (left). What one user did comes to both in one order all the same, so
// a right list has each user's first failed requests, none left out in between, and lacks none that the report had before one it lists
// (missedEarlier). That is the whole rule: how far apart changed places lie, or how many there are, says nothing (each such limit
// called right reports wrong). A fault of the plugin that passes here is found in the report rebuilt from the file: the same code keeps
// its list, and no places change there. Only a load generator that sends two batches at once breaks a user's order. Without the users'
// names nobody can tell a right change from a wrong one (notJudged: why). goesOn gets every row in the file's order (steps: how many
// requests a transaction says it holds), and read after it each failed request.
export function changedPlaces(records, fileHasNames, fileHasIdleTime = true) {
  const noNames = !fileHasNames ? 'results.jtl has no threadName column' : records.every(r => r.thread) ? null : 'the report has no user names';
  const nameOf = user => (noNames ? '' : user), stillToFind = new Map(), usersListed = new Set(records.map(r => nameOf(r.thread)));
  for (const r of records) { const k = recordKey(r.timestamp, r.sampler, r.code, nameOf(r.thread)); stillToFind.set(k, (stillToFind.get(k) ?? 0) + 1); }
  const left = [], taken = [], leftOut = new Set(), earlier = missedEarlier(fileHasIdleTime), isJudged = !noNames && records.length === FIRST_ERRORS_KEPT;
  let place = 0, found = 0, inBetween = false;
  return {
    goesOn(row, steps) { if (isJudged) earlier.goesOn(row, steps, found === records.length); },
    read(f) {
      const isFirst = place++ < FIRST_ERRORS_KEPT;
      if (!isFirst && found === records.length) return;
      const user = nameOf(f.user), k = recordKey(f.start, f.label, f.code, user), n = stillToFind.get(k) ?? 0, isListed = n > 0;
      if (isListed) { found++; stillToFind.set(k, n - 1); if (leftOut.has(user)) inBetween = true; } else if (usersListed.has(user)) leftOut.add(user);
      if (isListed !== isFirst) (isListed ? taken : left).push(f);
      if (isJudged) earlier.read(f, isListed);
    },
    swaps: () => (!taken.length || left.length !== taken.length || (!noNames && (inBetween || earlier.some())) ? NO_SWAPS : { left, taken, notJudged: noNames }),
  };
}
// Whether the list lacks a request that the report had before one it lists, as when all failed requests of one user are lost (F-876). JMeter
// hands on what a user did before that user begins anything new. So when the user of a missing request had gone on before a listed one
// ended, the report had the missing one first. The only limit in it is for JMeter's clock, which is set right every 5 seconds: at 3 of
// 7,256 places for the 500th in four real runs it was 1 ms off, and it can be 16 ms where Windows counts that coarsely. Not found: a
// missing request after which its user did nothing more. What JMeter hands on in one piece counts as one: a transaction with a parent
// sample and the rows after it that start inside it (or at its very end, up to its number of steps), a request and its parts ("Page-0").
// Two rare right lists can still be called wrong: one with a failed sample that says it took longer than it did (a script that sets its
// times), and one of a plan with a Parallel Controller (threads of its own) inside a transaction with a parent sample.
const CLOCK_STEP_MS = 20;
function missedEarlier(fileHasIdleTime) {
  const users = new Map(), groups = new Map();
  // "Readers 1-7" is a user of the thread group "Readers 1"; one named otherwise is not judged
  const groupOf = user => { const [, group, text] = user.match(/^((.*) \d+)-\d+$/) ?? []; if (group === undefined) return null;
    return groups.get(group) ?? groups.set(group, { text, wentOn: Infinity, lastEnd: -Infinity }).get(group); };
  const isPartOf = (request, label) => label.startsWith(request + '-') && /^\d+(-\d+)*$/.test(label.slice(request.length + 1));
  return {
    goesOn({ user, label, start, end }, steps, allFound) {
      let u = users.get(user);
      if (!u) { if (allFound) return; users.set(user, (u = { group: groupOf(user), label: '', busyUntil: -Infinity, transactionEnd: -Infinity, stepsLeft: 0, lacksOne: false })); }
      const isPart = isPartOf(u.label, label), isStep = u.stepsLeft > 0 && (!fileHasIdleTime || start <= u.transactionEnd + 1);
      if (!isPart && !isStep && start >= u.busyUntil) {
        if (u.lacksOne && u.group) u.group.wentOn = Math.min(u.group.wentOn, start);
        u.lacksOne = false; u.stepsLeft = 0;
        if (allFound) { users.delete(user); return; }
      }
      u.busyUntil = Math.max(u.busyUntil, end);
      if (!isPart) { u.label = label; u.stepsLeft = Math.max(0, u.stepsLeft - 1) + steps; }
      if (steps) u.transactionEnd = end;
    },
    read({ user, end }, isListed) { const u = users.get(user); if (!isListed) u.lacksOne = true; else if (u.group) u.group.lastEnd = Math.max(u.group.lastEnd, end); },
    // Several load generators hand on their requests in batches, each in its own time, and each writes its host before the names of its thread
    // groups, which may be others than the next one's ("host1-Browse 1-7", "host2-Buy 2-7"). So where the names begin in two ways before a
    // dash, each thread group is held to its own requests alone, also in one JMeter with "API-Browse" and "Web-Buy"
    some() {
      const all = [...groups.values()], fronts = new Set(all.map(({ text }) => text.split(' ')[0].replace(/(^|-)[^-]*$/, '')).filter(Boolean));
      const together = fronts.size > 1 ? all : [{ wentOn: Math.min(...all.map(g => g.wentOn)), lastEnd: Math.max(...all.map(g => g.lastEnd)) }];
      return together.some(g => g.wentOn < g.lastEnd - CLOCK_STEP_MS);
    },
  };
}

function compareErrors(ctx, src) {
  const { check, jmeter, jtl } = ctx;
  const W = src.data, S = src.id, section = 'Errors';
  const wirRows = W.errorSummaries ?? [];
  const wirRowByKey = new Map(wirRows.map(r => [r.samplerName + '|' + r.responseCode, r]));
  const shownByKey = new Map();
  for (const r of src.shown.errorRows) { const k = r.sampler + '|' + r.code; if (!shownByKey.has(k)) shownByKey.set(k, r); }
  const jmeterRows = (jmeter.errors?.items ?? []).map(i => ({ key: decodeJmeterErrorText(i.data[0]), count: i.data[1], percentOfErrors: i.data[2], percentOfAll: i.data[3] }));
  const jmeterByKey = new Map(jmeterRows.map(r => [r.key, r]));
  // 4.2.x names them totalErrorCount and totalSampleCount: every recorded sample. From 4.4.0 they are
  // requestErrorCount and requestSampleCount: every request, a Transaction Controller's own result left out, as
  // JMeter's Errors table counts. Read under the old names only, the 4.4 totals were 0.
  const totalErrors = W.totalErrorCount ?? W.requestErrorCount ?? 0, totalSamples = W.totalSampleCount ?? W.requestSampleCount ?? 0;
  const jmeterTotal = jmeter.statistics?.overall?.data ?? [];
  // How the failures of each Web Insight Report row (sampler + code) fall into JMeter's error types, from results.jtl.
  let cross = jtl?.errorCross;
  let crossNote = 'Rows are matched through results.jtl: each failed row gives its Web Insight Report key (sampler + code) and its JMeter key (code/message, or the assertion message on a 2xx/3xx).';
  if (!cross) {
    cross = new Map(wirRows.map(r => [r.samplerName + '|' + r.responseCode, { sampler: r.samplerName, code: r.responseCode, total: r.occurrenceCount, transactionControllerRows: 0, byJmeterKey: new Map([[jmeterErrorKey(r.responseCode, r.responseMessage ?? '', ''), r.occurrenceCount]]) }]));
    crossNote = 'No results.jtl: rows matched by code and the message the Web Insight Report keeps (assertion messages cannot be matched).';
  }
  const describeCross = (wk, c) => `"${c.sampler} | ${c.code}" holds ${[...c.byJmeterKey].map(([k, v]) => `${v} "${k}"`).concat(c.transactionControllerRows ? [`${c.transactionControllerRows} transaction-controller rows`] : []).join(' + ')}`;
  const keys = new Set(jmeterByKey.keys());
  for (const c of cross.values()) for (const k of c.byJmeterKey.keys()) keys.add(k);
  if (!keys.size && !wirRows.length) {
    check({ source: S, section, item: 'Error Summary vs Errors table', label: '(no errors)', wirExact: wirRows.length, jmeterExact: jmeterRows.length, kind: 'count', reference: 'JMeter Errors table', note: 'No failed request on either side.' });
  }
  for (const key of [...keys].sort((a, b) => (jmeterByKey.get(b)?.count ?? 0) - (jmeterByKey.get(a)?.count ?? 0) || a.localeCompare(b))) {
    const touching = [...cross].filter(([, c]) => c.byJmeterKey.has(key));
    let wirCount = 0, shownCount = 0, shownComplete = touching.length > 0;
    const splits = [];
    for (const [wk, c] of touching) {
      wirCount += wirRowByKey.get(wk)?.occurrenceCount ?? 0;
      const sh = shownByKey.get(wk);
      if (sh) shownCount += readShownNumber(sh.count); else shownComplete = false;
      if (c.byJmeterKey.size > 1 || c.transactionControllerRows) splits.push(describeCross(wk, c));
    }
    const j = jmeterByKey.get(key);
    const wirRowsText = touching.map(([wk]) => keyLabel(wk)).join(', ');
    const note = (splits.length ? `The Web Insight Report keeps one row per sampler + code (with its first message): ${splits.join('; ')}.` : '') + (touching.length ? ` Web Insight Report rows: ${wirRowsText}.` : ' No Web Insight Report row holds these failures.');
    check({ source: S, section, item: 'Error Summary rows re-added vs Errors table: count', label: key, wirExact: wirCount, wirShown: shownComplete ? String(shownCount) : null, jmeterExact: j?.count ?? 0, jmeterShown: j ? String(j.count) : '(no row)', kind: 'count', reference: 'JMeter Errors table: Number of errors', note: note.trim() });
    const single = touching.length === 1 ? shownByKey.get(touching[0][0]) : null;
    check({ source: S, section, item: 'Error Summary rows re-added vs Errors table: % of errors', label: key, wirExact: totalErrors ? (wirCount * 100) / totalErrors : 0, wirShown: single ? single.percentOfErrors : null, jmeterExact: j?.percentOfErrors ?? 0, jmeterShown: j ? toFixedOrBlank(j.percentOfErrors, 2) + '%' : '(no row)', kind: 'percent', reference: 'JMeter Errors table: % in errors', note: `Web Insight Report denominator: all ${groupThousands(totalErrors)} failed samples it recorded.` });
    check({ source: S, section, item: 'Error Summary rows re-added vs Errors table: % of all samples', label: key, wirExact: totalSamples ? (wirCount * 100) / totalSamples : 0, wirShown: single ? single.percentOfAllSamples : null, jmeterExact: j?.percentOfAll ?? 0, jmeterShown: j ? toFixedOrBlank(j.percentOfAll, 2) + '%' : '(no row)', kind: 'percent', reference: 'JMeter Errors table: % in all samples', note: `Web Insight Report denominator: all ${groupThousands(totalSamples)} samples it recorded.` });
  }
  // Rows whose failures JMeter's Errors table does not count at all (transaction-controller rows), or not in results.jtl.
  for (const r of wirRows) {
    const wk = r.samplerName + '|' + r.responseCode, c = cross.get(wk);
    if (!c) {
      check({ source: S, section, item: 'Error Summary row not found in results.jtl', label: keyLabel(wk), wirExact: r.occurrenceCount, jmeterExact: 0, kind: 'count', reference: 'results.jtl failed rows', note: 'results.jtl has no failed row with this sampler and code.' });
    } else if (!c.byJmeterKey.size) {
      check({ source: S, section, item: 'Error Summary row with no JMeter counterpart', label: keyLabel(wk), wirExact: r.occurrenceCount, jmeterExact: 0, kind: 'count', reference: 'JMeter Errors table', note: `All ${c.transactionControllerRows} failures are transaction-controller rows, which JMeter's Errors table leaves out (F1).` });
    } else if (c.total !== r.occurrenceCount) {
      check({ source: S, section, item: 'Error Summary row count vs results.jtl', label: keyLabel(wk), wirExact: r.occurrenceCount, jmeterExact: c.total, kind: 'count', reference: 'results.jtl failed rows with this sampler and code', noCounterpart: true });
    }
  }
  // Every failed request in exactly one row, on both sides.
  const wirSum = wirRows.reduce((a, r) => a + r.occurrenceCount, 0);
  const jmeterSum = jmeterRows.reduce((a, r) => a + r.count, 0);
  check({ source: S, section, item: 'Every failed request in exactly one Error Summary row', label: 'Web Insight Report', wirExact: wirSum, jmeterExact: jtl ? jtl.failedRows : totalErrors, kind: 'count', reference: jtl ? 'results.jtl: all failed rows' : 'Web Insight Report total errors', noCounterpart: true, note: `The rows add up to ${groupThousands(wirSum)}; the report's own total is ${groupThousands(totalErrors)}.` });
  check({ source: S, section, item: 'Every failed request in exactly one Errors-table row', label: 'JMeter', wirExact: jmeterSum, jmeterExact: jtl ? jtl.failedRowsWithoutTransactionControllers : jmeterTotal[2], kind: 'count', reference: jtl ? 'results.jtl: failed rows that are not transaction-controller rows' : 'JMeter Statistics: Total, FAIL', noCounterpart: true, note: `JMeter's Errors table adds up to ${groupThousands(jmeterSum)}; its Statistics Total FAIL is ${formatPlain(jmeterTotal[2])}. (This row checks JMeter itself.)` });
  // Total
  const children = new Set(Object.values(W.transactionHierarchy ?? {}).flat());
  const visibleByDefault = wirRows.filter(r => !children.has(r.samplerName)).reduce((a, r) => a + r.occurrenceCount, 0);
  check({ source: S, section, item: 'Total errors', label: 'Total', wirExact: totalErrors, jmeterExact: jmeterTotal[2], jmeterShown: formatPlain(jmeterTotal[2]), kind: 'count', reference: 'JMeter Statistics: Total, FAIL', note: (jtl?.transactionControllerRows ? `results.jtl has ${groupThousands(jtl.failedRows - jtl.failedRowsWithoutTransactionControllers)} failed transaction-controller rows; JMeter leaves them out. ` : '') + (children.size ? `The Error Summary's Total row as shown by default (transaction-child rows hidden) is ${groupThousands(visibleByDefault)}.` : '') });
  // Per sampler: Top 5 Errors by sampler (#samples, #errors)
  const top5 = new Map((jmeter.top5?.items ?? []).filter(i => i.data.length).map(i => [i.data[0], i.data]));
  const statsItems = new Map((jmeter.statistics?.items ?? []).map(i => [i.data[0], i]));
  const wirSamplers = new Map((W.samplers ?? []).map(s => [s.name, s]));
  const errorLabels = [...new Set([...[...wirSamplers.values()].filter(s => s.errorCount > 0).map(s => s.name), ...top5.keys()])].sort();
  for (const label of errorLabels) {
    const s = wirSamplers.get(label), t = top5.get(label), st = statsItems.get(label);
    const tcNote = !t && st?.isController ? "JMeter's Top 5 Errors by sampler leaves out transaction controllers." : !t && st && st.data[2] === 0 ? 'JMeter counts no error for this label.' : '';
    check({ source: S, section, item: 'Errors per sampler vs Top 5 Errors by sampler: #errors', label, wirExact: s?.errorCount ?? 0, jmeterExact: t ? t[2] : st && st.data[2] === 0 ? 0 : null, jmeterShown: t ? String(t[2]) : '(no row)', kind: 'count', reference: 'JMeter Top 5 Errors by sampler: #Errors', note: tcNote });
    check({ source: S, section, item: 'Errors per sampler vs Top 5 Errors by sampler: #samples', label, wirExact: s?.count ?? 0, jmeterExact: t ? t[1] : st && st.data[2] === 0 ? st.data[1] : null, jmeterShown: t ? String(t[1]) : '(no row)', kind: 'count', reference: 'JMeter Top 5 Errors by sampler: #Samples', note: tcNote });
  }
  const top5Total = jmeter.top5?.overall?.data ?? [];
  check({ source: S, section, item: 'Top 5 Errors by sampler: Total #errors', label: 'Total', wirExact: totalErrors, jmeterExact: top5Total[2], kind: 'count', reference: 'JMeter Top 5 Errors by sampler: Total, #Errors' });
  check({ source: S, section, item: 'Top 5 Errors by sampler: Total #samples', label: 'Total', wirExact: totalSamples, jmeterExact: top5Total[1], kind: 'count', reference: 'JMeter Top 5 Errors by sampler: Total, #Samples', note: "Web Insight Report: the Errors tab's denominator (4.2.x: every sample it recorded; from 4.4.0: every request)." });
  // By Response Code donut and By Sampler bars (numbers behind the charts: the first 500 records, or all errors when truncated)
  const truncated = !!W.errorRecordsTruncated;
  const donut = new Map(), bars = new Map();
  if (!truncated) for (const e of W.errorRecords ?? []) { donut.set(e.code, (donut.get(e.code) ?? 0) + 1); bars.set(e.sampler, (bars.get(e.sampler) ?? 0) + 1); }
  else { for (const e of W.errorsByType ?? []) donut.set(e.code, (donut.get(e.code) ?? 0) + e.count); for (const e of W.errorsBySampler ?? []) bars.set(e.name, e.count); }
  const hiddenNote = (W.hiddenSamplers ?? []).length ? ` Utility samplers hidden from the drawn charts by default (${W.hiddenSamplers.join(', ')}) are counted here.` : '';
  const chartSource = truncated ? 'all errors (more than 500: errorsByType / errorsBySampler)' : 'the error records (500 or fewer errors)';
  const byCode = jtl ? jtl.failedWithoutTransactionControllersByCode : new Map();
  for (const code of [...new Set([...donut.keys(), ...byCode.keys()])].sort()) {
    check({ source: S, section, item: 'By Response Code chart vs JMeter errors by code', label: code === '' ? '(blank code)' : code, wirExact: donut.get(code) ?? 0, jmeterExact: jtl ? byCode.get(code) ?? 0 : null, kind: 'count', reference: "JMeter Errors table population summed by response code (codes read from results.jtl, since assertion rows show the message, not the code)", note: `Web Insight Report chart built from ${chartSource}.${hiddenNote}` });
  }
  for (const label of [...new Set([...bars.keys(), ...[...statsItems].filter(([, i]) => i.data[2] > 0).map(([l]) => l)])].sort()) {
    const st = statsItems.get(label);
    check({ source: S, section, item: 'By Sampler chart vs Statistics FAIL per label', label, wirExact: bars.get(label) ?? 0, jmeterExact: st ? st.data[2] : 0, kind: 'count', reference: 'JMeter Statistics: per label, FAIL', note: `Web Insight Report chart built from ${chartSource}.${hiddenNote}` });
  }
  // First 500 failed requests: Error Timeline and Error Details (no counterpart in JMeter)
  if (jtl) {
    const records = W.errorRecords ?? [];
    const swaps = S === 'web-insight-report' ? jtl.swaps : NO_SWAPS;
    const { expected, truncated: expectedTruncated } = expectedErrorRecords(jtl, swaps);
    check({ source: S, section, item: 'Error Details / Error Timeline: records kept', label: 'first 500', wirExact: records.length, jmeterExact: expected.length, kind: 'count', reference: 'results.jtl: the first 500 failed requests (no transaction\'s own row)', noCounterpart: true });
    check({ source: S, section, item: 'Error Details: "first 500 only" flag', label: 'first 500', wirExact: truncated ? 'truncated' : 'complete', jmeterExact: expectedTruncated ? 'truncated' : 'complete', kind: 'text', reference: `results.jtl: ${groupThousands(jtl.failedRowsWithoutTransactionControllers)} failed requests`, noCounterpart: true });
    let inOrder = 0;
    for (let i = 0; i < Math.min(records.length, expected.length); i++) { const r = records[i], e = expected[i]; if (r.timestamp === e[0] && r.sampler === e[1] && String(r.code) === e[2]) inOrder++; }
    let asSet = 0;
    { const pool = new Map(); for (const e of expected) { const k = e.join('\u0000'); pool.set(k, (pool.get(k) ?? 0) + 1); }
      for (const r of records) { const k = [r.timestamp, r.sampler, String(r.code)].join('\u0000'); const n = pool.get(k); if (n) { asSet++; pool.set(k, n - 1); } } }
    let firstMismatch = '';
    for (let i = 0; i < Math.max(records.length, expected.length); i++) { const r = records[i], e = expected[i]; if (!r || !e || r.timestamp !== e[0] || r.sampler !== e[1] || String(r.code) !== e[2]) { firstMismatch = ` First difference at record ${i + 1}: report ${r ? `${new Date(r.timestamp).toISOString()} ${r.sampler} ${r.code}` : '(none)'}, results.jtl ${e ? `${new Date(e[0]).toISOString()} ${e[1]} ${e[2]}` : '(none)'}.`; break; } }
    check({ source: S, section, item: 'Error Details / Error Timeline: same time, sampler and code, in order', label: 'first 500', wirExact: inOrder, jmeterExact: expected.length, kind: 'count', reference: 'results.jtl: the first 500 failed requests (no transaction\'s own row), by start, then sampler and user', noCounterpart: true, status: swaps.notJudged && !firstMismatch ? 'not_applicable' : null, note: `${groupThousands(asSet)} of ${groupThousands(records.length)} records match when order is ignored.${swaps.taken.length ? ` ${swaps.taken.length} of them ${swaps.taken.length === 1 ? 'stands' : 'stand'} after the 500th in the file: ${swaps.notJudged ? `not judged, as ${swaps.notJudged}, so nobody can tell whether they are rightly there.` : 'JMeter may hand a request to the report sooner or later than to the file.'}` : ''}${firstMismatch}` });
  }
}

// ============================================================================================ Timeline (level A)
function compareSeries(wirMap, jmeterMap, kind) {
  const k = KINDS[kind];
  const out = { wir_points: wirMap.size, jmeter_points: jmeterMap ? jmeterMap.size : 0, equal: 0, missing_in_jmeter: 0, only_in_jmeter: 0, max_abs_diff: 0, first_differing_second: null, examples: [] };
  const differing = [];
  for (const [second, v] of wirMap) {
    const j = jmeterMap?.get(second);
    if (j === undefined) { out.missing_in_jmeter++; differing.push([second, v, null]); continue; }
    const d = Math.abs(v - j);
    if (Number.isFinite(d) && d > out.max_abs_diff) out.max_abs_diff = d;
    if (bothMissingOrSame(k.round(v), k.round(j))) out.equal++; else differing.push([second, v, j]);
  }
  if (jmeterMap) for (const [second, j] of jmeterMap) if (!wirMap.has(second)) { out.only_in_jmeter++; differing.push([second, null, j]); }
  differing.sort((a, b) => a[0] - b[0]);
  if (differing.length) out.first_differing_second = new Date(differing[0][0]).toISOString();
  out.examples = differing.slice(0, EXAMPLES_PER_SERIES).map(([s, w, j]) => ({ second: new Date(s).toISOString(), wir: w, jmeter: j }));
  out.equal_all = out.equal === out.wir_points && out.only_in_jmeter === 0;
  return out;
}
const wirSecondMap = (timestamps, values) => {
  const m = new Map();
  if (!values) return m;
  for (let i = 0; i < timestamps.length; i++) { const v = values[i]; if (v !== null && v !== undefined) m.set(timestamps[i], v); }
  return m;
};

function timelineChart(ctx, src, { chart, reference, kind, series, judged = true, noCounterpart = false, note = '', byStartNote = '' }) {
  const S = src.id;
  const labels = [];
  const totals = { wir_points: 0, points_equal_as_shipped: 0, points_equal_by_start: 0, missing_as_shipped: 0, only_jmeter_as_shipped: 0, only_jmeter_by_start: 0, max_abs_as_shipped: 0, max_abs_by_start: 0 };
  let firstAsShipped = null, firstByStart = null;
  const examples = { as_shipped: [], by_start: [] };
  for (const s of series) {
    const a = s.asShipped !== undefined ? compareSeries(s.wir, s.asShipped, kind) : null;
    const b = s.byStart !== undefined ? compareSeries(s.wir, s.byStart, kind) : null;
    const entry = { label: s.label, wir_points: s.wir.size, as_shipped: a, by_start: b, note: s.note ?? '' };
    labels.push(entry);
    totals.wir_points += s.wir.size;
    if (a) { totals.points_equal_as_shipped += a.equal; totals.missing_as_shipped += a.missing_in_jmeter; totals.only_jmeter_as_shipped += a.only_in_jmeter; totals.max_abs_as_shipped = Math.max(totals.max_abs_as_shipped, a.max_abs_diff); if (a.first_differing_second && (!firstAsShipped || a.first_differing_second < firstAsShipped)) firstAsShipped = a.first_differing_second; examples.as_shipped.push(...a.examples.map(e => ({ label: s.label, ...e }))); }
    if (b) { totals.points_equal_by_start += b.equal; totals.only_jmeter_by_start += b.only_in_jmeter; totals.max_abs_by_start = Math.max(totals.max_abs_by_start, b.max_abs_diff); if (b.first_differing_second && (!firstByStart || b.first_differing_second < firstByStart)) firstByStart = b.first_differing_second; examples.by_start.push(...b.examples.map(e => ({ label: s.label, ...e }))); }
    // one row per chart and label
    const status = !judged ? 'no_counterpart' : a && a.equal_all ? (noCounterpart ? 'no_counterpart' : 'equal') : 'differs';
    const describe = (name, x) => (x ? `${name}: ${groupThousands(x.equal)} of ${groupThousands(x.wir_points)} points equal${x.missing_in_jmeter ? `, ${groupThousands(x.missing_in_jmeter)} seconds missing in the reference` : ''}${x.only_in_jmeter ? `, ${groupThousands(x.only_in_jmeter)} seconds only in the reference` : ''}${x.first_differing_second ? `, first differing second ${x.first_differing_second}` : ''}` : `${name}: not available`);
    ctx.rows.push({
      source: S, section: 'Timeline', item: chart, label: s.label, wir_exact: s.wir.size, wir_shown: null, jmeter_exact: a ? a.jmeter_points : null, jmeter_shown: null,
      diff: a ? a.max_abs_diff : null, diff_pct: null, status, reference,
      note: [!judged ? 'Different definition: shown, not judged.' : noCounterpart ? `No counterpart in JMeter's HTML report; checked against results.jtl: ${a && a.equal_all ? 'equal' : 'differs'}.` : '', describe('As shipped', a) + '.', describe('By start', b) + '.', s.note ?? ''].filter(Boolean).join(' '),
      precision: KINDS[kind].precision,
    });
  }
  examples.as_shipped.sort((x, y) => (x.second < y.second ? -1 : 1)); examples.by_start.sort((x, y) => (x.second < y.second ? -1 : 1));
  const equalAsShipped = judged && labels.every(l => l.as_shipped?.equal_all);
  const equalByStart = judged && labels.every(l => l.by_start?.equal_all);
  const c = {
    source: S, chart, reference, judged, no_counterpart: noCounterpart, precision: KINDS[kind].precision, labels_checked: labels.length,
    labels_equal_as_shipped: labels.filter(l => l.as_shipped?.equal_all).length, labels_equal_by_start: labels.filter(l => l.by_start?.equal_all).length,
    ...totals, equal_as_shipped: equalAsShipped, equal_by_start: equalByStart, first_differing_second_as_shipped: firstAsShipped, first_differing_second_by_start: firstByStart,
    examples_as_shipped: examples.as_shipped.slice(0, 5), examples_by_start: examples.by_start.slice(0, 5), note, by_start_note: byStartNote, labels,
  };
  ctx.timelineCharts.push(c);
  return c;
}

function compareTimeline(ctx, src) {
  const { graphs1s, graphs1sByStart, jtl, percentilesByStart, percentilesByEnd } = ctx;
  const W = src.data, TS = W.timestamps ?? [];
  const ps = W.perSamplerSeries ?? {};
  const labels = Object.keys(ps);
  const pick = (graphs, name) => (graphs ? graphs[name] : undefined);
  const asShippedMissing = !graphs1s, byStartMissing = !graphs1sByStart;
  const byStartCaveat = ctx.startIsTimestamp ? '' : ' This case writes results.jtl stamped by END time (sampleresult.timestamp.start=false), so the "by start" JMeter build is the same as the shipped one.';
  // per-label charts with a JMeter counterpart
  const perLabel = (chart, metric, graphName, kind, reference, seriesName = jmeterSeriesName) => {
    const g1 = pick(graphs1s, graphName), g2 = pick(graphs1sByStart, graphName);
    const series = labels.map(l => ({ label: l, wir: wirSecondMap(TS, ps[l][metric]), asShipped: asShippedMissing ? undefined : seriesMap(g1, seriesName(l)), byStart: byStartMissing ? undefined : seriesMap(g2, seriesName(l)) }));
    const known = new Set(labels.map(seriesName));
    for (const s of g1?.series ?? []) if (!known.has(s.label)) series.push({ label: s.label, wir: new Map(), asShipped: seriesMap(g1, s.label), byStart: byStartMissing ? undefined : seriesMap(g2, s.label), note: 'Only in JMeter.' });
    return timelineChart(ctx, src, { chart, reference, kind, series, byStartNote: byStartCaveat });
  };
  perLabel('Response Time Over Time (mean), per sampler', 'responseTime', 'responseTimesOverTime', 'per_second_ms', 'JMeter Response Times Over Time (1 s)');
  perLabel('Latency (Connect Time vs Latency chart), per sampler', 'latency', 'latenciesOverTime', 'per_second_ms', 'JMeter Latencies Over Time (1 s)');
  perLabel('Connect Time (Connect Time vs Latency chart), per sampler', 'connectTime', 'connectTimeOverTime', 'per_second_ms', 'JMeter Connect Time Over Time (1 s)');
  // throughput and error rate per label vs Transactions Per Second (success + failure)
  const tpsSeries = (graph, label) => { const ok = seriesMap(graph, label + '-success'), ko = seriesMap(graph, label + '-failure'); return ok || ko ? { ok: ok ?? new Map(), ko: ko ?? new Map() } : null; };
  const tpsTotal = t => (t ? sumMaps(t.ok, t.ko) : null);
  const tpsFailureShare = t => { if (!t) return null; const out = new Map(); for (const k of new Set([...t.ok.keys(), ...t.ko.keys()])) { const a = t.ok.get(k) ?? 0, b = t.ko.get(k) ?? 0; out.set(k, a + b ? (b * 100) / (a + b) : 0); } return out; };
  {
    const g1 = pick(graphs1s, 'transactionsPerSecond'), g2 = pick(graphs1sByStart, 'transactionsPerSecond');
    const jmeterLabels = new Set((g1?.series ?? []).map(s => s.label.replace(/-(success|failure)$/, '')));
    const extra = [...jmeterLabels].filter(l => !labels.includes(l));
    const mk = (fn, metric) => labels.map(l => ({ label: l, wir: wirSecondMap(TS, ps[l][metric]), asShipped: asShippedMissing ? undefined : fn(tpsSeries(g1, l)), byStart: byStartMissing ? undefined : fn(tpsSeries(g2, l)) }))
      .concat(extra.map(l => ({ label: l, wir: new Map(), asShipped: fn(tpsSeries(g1, l)), byStart: byStartMissing ? undefined : fn(tpsSeries(g2, l)), note: 'Only in JMeter.' })));
    timelineChart(ctx, src, { chart: 'Throughput Over Time, per sampler', reference: 'JMeter Transactions Per Second (1 s), success + failure', kind: 'per_second_two_decimals', series: mk(tpsTotal, 'throughput'), byStartNote: byStartCaveat });
    timelineChart(ctx, src, { chart: 'Error Rate Over Time, per sampler', reference: 'JMeter Transactions Per Second (1 s): failure / (success + failure)', kind: 'per_second_two_decimals', series: mk(tpsFailureShare, 'errorRate'), byStartNote: byStartCaveat, note: 'JMeter has no error-rate chart; its failure share per second is the reference.' });
  }
  // Σ Total
  {
    const wirTotal = wirSecondMap(TS, W.throughputs);
    const hits = seriesMap(pick(graphs1s, 'hitsPerSecond'), 'hitsPerSecond');
    timelineChart(ctx, src, { chart: 'Throughput Over Time, Σ Total vs Hits Per Second', reference: 'JMeter Hits Per Second (1 s)', kind: 'per_second_two_decimals', series: [{ label: 'Σ Total', wir: wirTotal, asShipped: asShippedMissing ? undefined : hits, byStart: asShippedMissing ? undefined : hits }], note: "JMeter's Hits Per Second already places requests by start time and leaves out transaction-controller rows; the by-start build shifts it, so both counts use the shipped build." });
    const totalTps = g => { const ok = seriesMap(g, 'Transaction-success'), ko = seriesMap(g, 'Transaction-failure'); return ok || ko ? { ok: ok ?? new Map(), ko: ko ?? new Map() } : null; };
    const t1 = totalTps(pick(graphs1s, 'totalTPS')), t2 = totalTps(pick(graphs1sByStart, 'totalTPS'));
    timelineChart(ctx, src, { chart: 'Throughput Over Time, Σ Total vs Total Transactions Per Second', reference: 'JMeter Total Transactions Per Second (1 s), success + failure', kind: 'per_second_two_decimals', series: [{ label: 'Σ Total', wir: wirTotal, asShipped: asShippedMissing ? undefined : tpsTotal(t1), byStart: byStartMissing ? undefined : tpsTotal(t2) }], byStartNote: byStartCaveat, note: 'JMeter counts transaction-controller rows in this chart.' });
    timelineChart(ctx, src, { chart: 'Error Rate Over Time, Σ Total', reference: 'JMeter Total Transactions Per Second (1 s): failure / (success + failure)', kind: 'per_second_two_decimals', series: [{ label: 'Σ Total', wir: wirSecondMap(TS, W.errorRates), asShipped: asShippedMissing ? undefined : tpsFailureShare(t1), byStart: byStartMissing ? undefined : tpsFailureShare(t2) }], byStartNote: byStartCaveat });
    // bytes: the chart's Σ Total adds up every sampler's per-second bytes
    for (const [metric, jmeterLabel, direction] of [['receivedBytes', 'Bytes received per second', 'received'], ['sentBytes', 'Bytes sent per second', 'sent']]) {
      const sum = new Map();
      for (const l of labels) { const arr = ps[l][metric]; if (!arr) continue; for (let i = 0; i < TS.length; i++) if (arr[i] !== null && arr[i] !== undefined) sum.set(TS[i], (sum.get(TS[i]) ?? 0) + arr[i]); }
      timelineChart(ctx, src, { chart: `Bytes Throughput Over Time, ${direction} (Σ Total)`, reference: `JMeter Bytes Throughput Over Time (1 s): ${jmeterLabel}`, kind: 'per_second_kilobytes', series: [{ label: 'Σ Total', wir: sum, asShipped: asShippedMissing ? undefined : seriesMap(pick(graphs1s, 'bytesThroughputOverTime'), jmeterLabel), byStart: byStartMissing ? undefined : seriesMap(pick(graphs1sByStart, 'bytesThroughputOverTime'), jmeterLabel) }], byStartNote: byStartCaveat, note: 'Compared in KB/s. JMeter leaves transaction-controller rows out of this chart; the Web Insight Report adds up every sampler, transaction controllers included (F6).' });
    }
  }
  // Response Codes Over Time: the Web Insight Report draws the failed samples of its error records only (F8)
  {
    const byCode = new Map();
    for (const e of W.errorRecords ?? []) { const code = String(e.code ?? ''); let m = byCode.get(code); if (!m) byCode.set(code, (m = new Map())); const s = Math.floor(e.timestamp / 1000) * 1000; m.set(s, (m.get(s) ?? 0) + 1); }
    const g1 = pick(graphs1s, 'codesPerSecond'), g2 = pick(graphs1sByStart, 'codesPerSecond');
    const series = [...byCode].map(([code, m]) => ({ label: code === '' ? '(blank code)' : code, wir: m, asShipped: asShippedMissing ? undefined : seriesMap(g1, jmeterCodeSeriesName(code)), byStart: byStartMissing ? undefined : seriesMap(g2, jmeterCodeSeriesName(code)) }));
    const wirCodes = new Set([...byCode.keys()].map(jmeterCodeSeriesName));
    for (const s of g1?.series ?? []) if (!wirCodes.has(s.label)) series.push({ label: s.label, wir: new Map(), asShipped: seriesMap(g1, s.label), byStart: byStartMissing ? undefined : seriesMap(g2, s.label), note: 'Only in JMeter (the Web Insight Report draws failed samples only).' });
    timelineChart(ctx, src, { chart: 'Response Codes Over Time, per code', reference: 'JMeter Codes Per Second (1 s)', kind: 'per_second_two_decimals', series, byStartNote: byStartCaveat, note: `The Web Insight Report draws only failed samples, and only the first 500 (${W.errorRecordsTruncated ? 'this run has more than 500' : 'all of them here'}); JMeter counts every response.` });
  }
  // Active Threads: different definitions, shown, not judged (F9)
  {
    const sumGroups = g => { if (!g) return undefined; const out = new Map(); for (const s of g.series) for (const [x, y] of s.data) out.set(Number(x), (out.get(Number(x)) ?? 0) + y); return out; };
    timelineChart(ctx, src, { chart: 'Active Threads', reference: 'JMeter Active Threads Over Time (1 s), summed over thread groups', kind: 'per_second_two_decimals', judged: false, series: [{ label: 'Σ Total', wir: wirSecondMap(TS, W.activeThreads), asShipped: sumGroups(pick(graphs1s, 'activeThreadsOverTime')), byStart: sumGroups(pick(graphs1sByStart, 'activeThreadsOverTime')) }], note: "Different definitions (F9): the Web Insight Report draws the highest allThreads among the samples started in each second; JMeter the mean grpThreads per thread group of the samples ended in it. Shown, not judged." });
  }
  // Per-second percentiles and max per sampler: no counterpart in JMeter (its percentile chart pools all labels).
  if (jtl) {
    for (const [metric, title] of [['p50', 'P50'], ['p90', 'P90'], ['p95', 'P95'], ['p99', 'P99'], ['max', 'Max']]) {
      let r7Equal = 0, r7Points = 0, above128 = 0;
      const series = labels.map(l => {
        const wir = wirSecondMap(TS, ps[l][metric]);
        const end = percentilesByEnd.get(l), start = percentilesByStart.get(l);
        const toMap = (m, key) => { const out = new Map(); if (m) for (const [s, v] of m) out.set(s, v[key]); return out; };
        if (metric !== 'max' && start) for (const [s, v] of wir) { const ref = start.get(s); if (!ref) continue; r7Points++; if (Math.round(storedTwoDecimals(ref[metric + 'R7'])) === Math.round(v)) r7Equal++; if (ref.n > 128) above128++; }
        return { label: l, wir, asShipped: toMap(end, metric), byStart: toMap(start, metric) };
      });
      timelineChart(ctx, src, {
        chart: `Response Time Over Time, ${title} per sampler`, reference: `results.jtl: per sampler per second, ${metric === 'max' ? 'max elapsed' : `commons-math LEGACY ${title}`} (as shipped = placed by end time, by start = placed by start time)`, kind: 'per_second_ms', series, noCounterpart: true,
        note: metric === 'max' ? "JMeter's Percentiles Over Time chart pools every label (successful requests only), so each sampler's per-second max is computed from results.jtl." : `JMeter has no per-sampler percentile over time; computed from results.jtl with JMeter's method. With the Web Insight Report's own method (R-7 interpolation) ${groupThousands(r7Equal)} of ${groupThousands(r7Points)} points would be equal by start${above128 ? `; ${groupThousands(above128)} sampler-seconds have more than 128 samples, where the report keeps a random 128-value sample` : ''}.`,
      });
    }
    const toMeanMap = m => { const out = new Map(); for (const [s, [sum, n]] of m) out.set(s, sum / n); return out; };
    timelineChart(ctx, src, { chart: 'Response Time Over Time, Σ Total (mean)', reference: 'results.jtl: mean elapsed of every row per second (as shipped = by end, by start = by start)', kind: 'per_second_ms', noCounterpart: true, series: [{ label: 'Σ Total', wir: wirSecondMap(TS, W.meanResponseTimes), asShipped: toMeanMap(jtl.totalBySecondEnd), byStart: toMeanMap(jtl.totalBySecondStart) }], note: 'JMeter has no all-sampler response-time line.' });
  }
}

// ============================================================================================ run report vs rebuilt
function flatten(value, prefix, out) {
  if (value === null || typeof value !== 'object') { out.set(prefix, value); return out; }
  if (Array.isArray(value)) { value.forEach((v, i) => flatten(v, `${prefix}[${i}]`, out)); if (!value.length) out.set(prefix, '[]'); return out; }
  const keys = Object.keys(value);
  if (!keys.length) out.set(prefix, '{}');
  for (const k of keys) flatten(value[k], prefix ? `${prefix}.${k}` : k, out);
  return out;
}
export function compareRunReportWithRebuilt(ctx, runReport, rebuilt) {
  const A = runReport.data, B = rebuilt.data;
  const rows = [];
  const add = (item, label, a, b, { note = '', notJudged = false } = {}) => {
    const fa = a instanceof Map ? a : flatten(a, '', new Map()), fb = b instanceof Map ? b : flatten(b, '', new Map());
    const keys = new Set([...fa.keys(), ...fb.keys()]);
    let differs = 0; const examples = [];
    for (const k of keys) {
      const va = fa.get(k), vb = fb.get(k);
      // for the last digits of a calculated figure; whole numbers (times, counts) are the same or not: a time since 1970 could be 1.8 s off
      const close = typeof va === 'number' && typeof vb === 'number' && !(Number.isInteger(va) && Number.isInteger(vb)) && Math.abs(va - vb) <= 1e-9 * Math.max(1, Math.abs(va), Math.abs(vb));
      if (!close && !bothMissingOrSame(va, vb)) { differs++; if (examples.length < 4) examples.push(`${k || '(value)'}: ${va === undefined ? 'absent' : formatPlain(va)} vs ${vb === undefined ? 'absent' : formatPlain(vb)}`); }
    }
    rows.push({ source: RUN_REPORT_VS_REBUILT, section: 'Run report vs rebuilt', item, label, wir_exact: `${groupThousands(keys.size - differs)} of ${groupThousands(keys.size)} values equal`, wir_shown: null, jmeter_exact: null, jmeter_shown: null, diff: differs, diff_pct: keys.size ? (differs * 100) / keys.size : 0, status: differs ? 'differs' : notJudged ? 'not_applicable' : 'equal', reference: 'web-insight-report vs web-insight-report-rebuilt (chartData; whole numbers and times exactly, decimals within 1e-9 relative)', note: [examples.length ? `First differences (run report vs rebuilt): ${examples.join('; ')}${differs > examples.length ? '; ...' : ''}` : '', note].filter(Boolean).join(' ') });
  };
  add('Summary tiles as the page shows them', '', runReport.shown.tiles, rebuilt.shown.tiles);
  add('Totals', '', { totalSampleCount: A.totalSampleCount ?? A.requestSampleCount, totalErrorCount: A.totalErrorCount ?? A.requestErrorCount, topLevelSampleCount: A.topLevelSampleCount, topLevelErrorCount: A.topLevelErrorCount, apdexThreshold: A.apdexThreshold }, { totalSampleCount: B.totalSampleCount ?? B.requestSampleCount, totalErrorCount: B.totalErrorCount ?? B.requestErrorCount, topLevelSampleCount: B.topLevelSampleCount, topLevelErrorCount: B.topLevelErrorCount, apdexThreshold: B.apdexThreshold });
  add('Run window', '', A.runWindow, B.runWindow);
  add('Overall (chartData overall)', '', A.overall, B.overall);
  const byName = list => new Map((list ?? []).map(s => [s.name, s]));
  const sa = byName(A.samplers), sb = byName(B.samplers);
  for (const name of [...new Set([...sa.keys(), ...sb.keys()])].sort()) add('Samplers table values', name, sa.get(name) ?? {}, sb.get(name) ?? {});
  const perSecond = (d, arr) => { const m = new Map(); (d.timestamps ?? []).forEach((t, i) => { const v = arr?.[i]; if (v !== null && v !== undefined) m.set(String(t), v); }); return m; };
  for (const key of ['throughputs', 'meanResponseTimes', 'errorRates', 'activeThreads']) add('Per-second Σ Total arrays', key, perSecond(A, A[key]), perSecond(B, B[key]));
  const pa = A.perSamplerSeries ?? {}, pb = B.perSamplerSeries ?? {};
  for (const name of [...new Set([...Object.keys(pa), ...Object.keys(pb)])].sort()) {
    const m = d => { const out = new Map(); const ser = (d === A ? pa : pb)[name] ?? {}; for (const [metric, arr] of Object.entries(ser)) for (const [t, v] of perSecond(d, arr)) out.set(`${metric}@${t}`, v); return out; };
    add('Per-second series per sampler', name, m(A), m(B));
  }
  const errKey = list => Object.fromEntries((list ?? []).map(e => [`${e.samplerName} | ${e.responseCode}`, { count: e.occurrenceCount, percentageOfErrors: e.percentageOfErrors, percentageOfAllSamples: e.percentageOfAllSamples, message: e.responseMessage }]));
  add('Error Summary rows', '', errKey(A.errorSummaries), errKey(B.errorSummaries));
  // but for the places that the report of the run may have changed at the 500th
  const { left, taken, notJudged } = ctx.jtl?.swaps ?? NO_SWAPS, one = taken.length === 1;
  const withoutOnes = (records, ones) => { const out = [...(records ?? [])]; for (const f of ones) { const i = out.findIndex(e => recordKey(e.timestamp, e.sampler, e.code) === recordKey(f.start, f.label, f.code)); if (i >= 0) out.splice(i, 1); } return out.map(e => [e.timestamp, e.sampler, e.code, e.message]); };
  add('Error records (first 500: time, sampler, code, message)', '', withoutOnes(A.errorRecords, taken), withoutOnes(B.errorRecords, left),
    taken.length ? { note: `${taken.length} request${one ? '' : 's'} that changed places at the 500th ${one ? 'is' : 'are'} left out${notJudged ? `: not judged, as ${notJudged}` : ''}.`, notJudged: !!notJudged } : {});
  add('Transaction hierarchy and hidden samplers', '', { transactionHierarchy: A.transactionHierarchy ?? {}, hiddenSamplers: A.hiddenSamplers ?? [] }, { transactionHierarchy: B.transactionHierarchy ?? {}, hiddenSamplers: B.hiddenSamplers ?? [] });
  ctx.rows.push(...rows);
  return { checked: rows.length, equal: rows.filter(r => r.status === 'equal').length, differs: rows.filter(r => r.status === 'differs').length };
}

// ============================================================================================ display check (another tool)
function readDisplayCheck(outDir) {
  const file = path.join(outDir, 'display', 'display-check.json');
  if (!fs.existsSync(file)) return null;
  try {
    const d = JSON.parse(fs.readFileSync(file, 'utf8'));
    const shots = (d.screenshots ?? []).map(s => ({ ...s, wir: s.wir ? path.posix.join(...String(s.wir).split(/[\\/]/)) : s.wir, jmeter: s.jmeter ? path.posix.join(...String(s.jmeter).split(/[\\/]/)) : s.jmeter }));
    return { ...d, screenshots: shots, file: path.relative(outDir, file).split(path.sep).join('/') };
  } catch (e) {
    return { error: `display-check.json could not be read: ${e.message}` };
  }
}

// ============================================================================================ verdicts and outputs
function sectionCounts(rows) {
  const c = { checked: rows.length, equal: 0, differs: 0, no_counterpart: 0, not_applicable: 0 };
  for (const r of rows) c[r.status] = (c[r.status] ?? 0) + 1;
  return c;
}
const csvCell = v => { const s = v === null || v === undefined ? '' : typeof v === 'number' ? formatPlain(v) : String(v); return /[",\n\r]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s; };

function couldNotRun(caseDir, reason) {
  console.error(`could not run: ${reason}`);
  if (caseDir && fs.existsSync(caseDir)) {
    const outDir = LAYOUT.out ?? path.join(caseDir, 'comparison');
    fs.mkdirSync(outDir, { recursive: true });
    fs.writeFileSync(path.join(outDir, 'summary.txt'), `jmeter_vs_web_insight_report_could_not_run (${reason.replace(/[\r\n]+/g, ' ')})\n`);
    fs.writeFileSync(path.join(outDir, `${OUTPUT_BASENAME}.json`), JSON.stringify({ case_id: path.basename(caseDir), generated: new Date().toISOString(), could_not_run: reason, verdicts: null }, null, 2));
  }
  process.exit(2);
}

function findWebInsightReportVersion(caseDir) {
  for (const dir of [path.join(CAMPAIGN_DIR, 'jmeter', 'lib', 'ext'), path.join(caseDir, '..', '..', 'jmeter', 'lib', 'ext')]) {
    try { const jar = fs.readdirSync(dir).find(f => /^jmeter-web-insight-report-.+\.jar$/.test(f)); if (jar) return { version: jar.replace(/^jmeter-web-insight-report-|\.jar$/g, ''), jar: path.join(dir, jar) }; } catch { /* next */ }
  }
  // A run-jmeter.sh run records the jars it ran with in inputs/jmeter-command.txt ("# plugins in lib/ext: ...").
  try {
    const m = fs.readFileSync(path.join(caseDir, 'inputs', 'jmeter-command.txt'), 'utf8').match(/jmeter-web-insight-report-([^\s,;]+?)\.jar/);
    if (m) return { version: m[1], jar: `jmeter-web-insight-report-${m[1]}.jar` };
  } catch { /* none */ }
  return { version: 'unknown', jar: null };
}
function findJmeterVersion(caseDir) {
  for (const log of [`${JMETER_REPORT_DIR}.log`, 'jmeter.log']) {
    try { const m = fs.readFileSync(path.join(caseDir, log), 'utf8').match(/o\.a\.j\.JMeter: Version (\S+)/); if (m) return m[1]; } catch { /* next */ }
  }
  return 'unknown';
}

async function main() {
  const arg = process.argv[2];
  if (!arg) { console.error('usage: node scripts/jmeter/jmeter-vs-web-insight-report.mjs <caseDir>'); process.exit(2); }
  const caseDir = path.resolve(arg);
  if (!fs.existsSync(caseDir)) couldNotRun(null, `no such folder ${caseDir}`);
  readLayout(caseDir, process.argv.slice(3));
  const outDir = LAYOUT.out;
  fs.mkdirSync(outDir, { recursive: true });
  const caseId = path.basename(caseDir);
  const t0 = Date.now();
  let caseResult = null;
  try { caseResult = JSON.parse(fs.readFileSync(path.join(caseDir, 'case-result.json'), 'utf8')); } catch { /* optional */ }
  const caseArguments = [...(caseResult?.jmeter_args ?? []), ...LAYOUT.jmeterArgs];
  const startIsTimestamp = !caseArguments.some(a => /^-Jsampleresult\.timestamp\.start=false$/i.test(a));

  const sources = WEB_INSIGHT_REPORT_SOURCES.map(s => readWebInsightReport(caseDir, s)).filter(Boolean);
  const broken = sources.filter(s => s.error);
  const usable = sources.filter(s => !s.error);
  if (!usable.length) couldNotRun(caseDir, broken.length ? broken.map(b => `${b.id}: ${b.error}`).join('; ') : 'no Web Insight Report folder (web-insight-report or web-insight-report-rebuilt)');
  const jmeter = readJmeterReport(LAYOUT.dirs[JMETER_REPORT_DIR]);
  if (!jmeter || !jmeter.statistics) couldNotRun(caseDir, `JMeter's HTML report is missing or has no Statistics table (${LAYOUT.dirs[JMETER_REPORT_DIR]})`);
  const graphs1s = readJmeterGraphs(LAYOUT.dirs[JMETER_1S_DIR]);
  const graphs1sByStart = readJmeterGraphs(LAYOUT.dirs[JMETER_1S_BY_START_DIR]);
  const jtlFile = path.join(caseDir, 'results.jtl');
  const apdexThreshold = usable[0].data.apdexThreshold ?? 500, apdexToleratedThreshold = apdexToleratedOf(usable[0].data);
  let jtl = null, jtlError = null;
  if (fs.existsSync(jtlFile)) { try { jtl = await readResultsFile(jtlFile, { startIsTimestamp, apdexThreshold, apdexToleratedThreshold, recordsOfTheRun: usable.find(s => s.id === 'web-insight-report')?.data.errorRecords ?? [] }); } catch (e) { jtlError = String(e.message || e); } } else jtlError = 'results.jtl not found';
  const percentilesByStart = jtl ? perSecondPercentiles(jtl.elapsedByLabelSecondStart) : null;
  const percentilesByEnd = jtl ? perSecondPercentiles(jtl.elapsedByLabelSecondEnd) : null;
  if (jtl) { jtl.elapsedByLabelSecondStart = null; jtl.elapsedByLabelSecondEnd = null; }

  const { rows, check } = makeRowCollector();
  const notes = new Set();
  const timelineCharts = [];
  const ctx = { rows, check, jmeter, jtl, graphs1s, graphs1sByStart, percentilesByStart, percentilesByEnd, startIsTimestamp, notes, timelineCharts };
  if (!graphs1s) notes.add(`${JMETER_1S_DIR} is missing: Timeline "as shipped" counts are not available.`);
  if (!graphs1sByStart) notes.add(`${JMETER_1S_BY_START_DIR} is missing: Timeline "by start" counts are not available.`);
  if (jtlError) notes.add(`results.jtl could not be read (${jtlError}): checks that need it are marked as such.`);
  if (jtl?.malformedRows) notes.add(`results.jtl has ${groupThousands(jtl.malformedRows)} rows with too few fields or a non-numeric time; they were skipped.`);
  if (jtl?.missingColumns.length) notes.add(`results.jtl has no ${jtl.missingColumns.join(', ')} column(s).`);
  if (!startIsTimestamp) notes.add('This case writes results.jtl stamped by end time (sampleresult.timestamp.start=false); each sample\'s start is its timeStamp less the time it took and paused, as the Web Insight Report reads it.');
  if (jmeter.statisticsJson) {
    let mismatched = 0;
    for (const it of jmeter.statistics.items ?? []) { const j = jmeter.statisticsJson[it.data[0]]; if (j && it.data[0] !== 'Total' && j.sampleCount !== it.data[1]) mismatched++; }
    if (mismatched) notes.add(`statistics.json and the Statistics table disagree on #Samples for ${mismatched} labels.`);
  }
  for (const b of broken) notes.add(`${b.id} could not be read: ${b.error}`);

  const display = readDisplayCheck(outDir);
  const verdicts = {};
  for (const src of usable) {
    const before = rows.length;
    compareSummary(ctx, src);
    compareTimeline(ctx, src);
    compareSamplers(ctx, src);
    compareErrors(ctx, src);
    const mine = rows.slice(before);
    const displayCounts = display && !display.error ? (Number.isFinite(display.verdict?.checked) ? display.verdict : display.totals) : null;
    // the display check names the report it opened; attach it there (or to the first report when it names none present)
    const displayHere = displayCounts && src === (usable.find(s => s.id === display.report) ?? usable[0]);
    if (displayHere) for (const c of display.charts ?? []) {
      // A chart differs when a drawn point is not equal to its expected value; issues the display check lists
      // without a value mismatch (notes, partial windows) are shown in the notes, not judged here.
      const differs = (Number.isFinite(c.points_checked) && Number.isFinite(c.points_equal) && c.points_equal < c.points_checked) || c.status === 'differs';
      const issueText = i => (typeof i === 'string' ? i : [i.x_time, i.series, i.reason ? i.reason.replace(/_/g, ' ') + ':' : '', i.detail ?? i.expected ?? ''].filter(Boolean).join(' '));
      const view = [c.granularity_ms ? `${c.granularity_ms / 1000} s` : '', c.sigma_total_ticked ? 'Σ Total ticked' : '', c.default_view === true ? 'default view' : 'not the default view'].filter(Boolean).join(', ');
      rows.push({ source: src.id, section: 'Display', item: c.chart ?? c.name ?? 'chart', label: view, wir_exact: c.points_equal ?? null, wir_shown: null, jmeter_exact: c.points_checked ?? null, jmeter_shown: null, diff: c.issues_total ?? null, diff_pct: null, status: c.drawn === false && !differs ? 'not_applicable' : differs ? 'differs' : 'equal', reference: 'display check: points drawn vs the per-second values (display/display-check.json)', default_view: c.default_view !== false, note: [c.drawn === false ? 'Not drawn.' : '', ...(c.notes ?? []).map(String), ...(c.issues ?? []).slice(0, 3).map(issueText), (c.issues ?? []).length > 3 ? `(${c.issues.length - 3} more issues in display-check.json)` : ''].filter(Boolean).join(' | ') });
    }
    verdicts[src.id] = {
      summary: sectionCounts(mine.filter(r => r.section === 'Summary')), samplers: sectionCounts(mine.filter(r => r.section === 'Samplers')), errors: sectionCounts(mine.filter(r => r.section === 'Errors')),
      timeline: null, display: displayHere ? { checked: displayCounts.checked ?? 0, equal: displayCounts.equal ?? 0, differs: displayCounts.differs ?? 0, counted_from: displayCounts === display.verdict ? 'verdict' : 'totals' } : null,
    };
  }
  for (const src of usable) {
    const charts = timelineCharts.filter(c => c.source === src.id && c.judged);
    // A point = a second the Web Insight Report holds, plus every second only the reference holds (a point the chart lacks).
    verdicts[src.id].timeline = {
      charts_checked: charts.length, charts_equal_as_shipped: charts.filter(c => c.equal_as_shipped).length, charts_equal_by_start: charts.filter(c => c.equal_by_start).length,
      points_checked: charts.reduce((a, c) => a + c.wir_points + c.only_jmeter_as_shipped, 0), points_equal_as_shipped: charts.reduce((a, c) => a + c.points_equal_as_shipped, 0),
      points_checked_by_start: charts.reduce((a, c) => a + c.wir_points + c.only_jmeter_by_start, 0), points_equal_by_start: charts.reduce((a, c) => a + c.points_equal_by_start, 0),
      points_in_web_insight_report: charts.reduce((a, c) => a + c.wir_points, 0), common_seconds_as_shipped: charts.reduce((a, c) => a + c.wir_points - c.missing_as_shipped, 0),
      charts_shown_not_judged: timelineCharts.filter(c => c.source === src.id && !c.judged).length,
    };
  }
  const runReport = usable.find(s => s.id === 'web-insight-report'), rebuilt = usable.find(s => s.id === 'web-insight-report-rebuilt');
  verdicts[RUN_REPORT_VS_REBUILT] = runReport && rebuilt ? compareRunReportWithRebuilt(ctx, runReport, rebuilt) : null;

  // headline (all Web Insight Reports present added up; the display check counted once)
  const sum = (section, key) => usable.reduce((a, s) => a + (verdicts[s.id][section]?.[key] ?? 0), 0);
  const tlPoints = sum('timeline', 'points_checked'), tlEqual = sum('timeline', 'points_equal_as_shipped');
  const displayVerdict = usable.map(s => verdicts[s.id].display).find(Boolean) ?? null;
  const parts = {
    summary: [sum('summary', 'differs'), sum('summary', 'checked')], samplers: [sum('samplers', 'differs'), sum('samplers', 'checked')], errors: [sum('errors', 'differs'), sum('errors', 'checked')],
    timeline: [tlPoints - tlEqual, tlPoints],
  };
  const anyDiffers = parts.summary[0] + parts.samplers[0] + parts.errors[0] + parts.timeline[0] + (displayVerdict?.differs ?? 0) > 0;
  const g = groupThousands;
  const headline = anyDiffers
    ? `jmeter_vs_web_insight_report_differs (summary ${g(parts.summary[0])} of ${g(parts.summary[1])}, samplers ${g(parts.samplers[0])} of ${g(parts.samplers[1])}, errors ${g(parts.errors[0])} of ${g(parts.errors[1])}, timeline ${g(parts.timeline[0])} of ${g(parts.timeline[1])} points, display ${displayVerdict ? `${g(displayVerdict.differs)} of ${g(displayVerdict.checked)}` : 'not run'})`
    : 'jmeter_vs_web_insight_report_all_equal';

  const runWindowSource = usable[0].data.runWindow;
  const result = {
    case_id: caseId, generated: new Date().toISOString(), tool: 'scripts/jmeter/jmeter-vs-web-insight-report.mjs', seconds: null,
    wir_version: findWebInsightReportVersion(caseDir).version, jmeter_version: findJmeterVersion(caseDir), case_arguments: caseArguments,
    sources: usable.map(s => ({ id: s.id, title: s.title, short: s.short, page: path.relative(caseDir, s.file).split(path.sep).join('/'), data_storage: s.storage, jar_version: findWebInsightReportVersion(caseDir).version })),
    sources_not_readable: broken.map(b => ({ id: b.id, error: b.error })),
    references: { jmeter_html_report: JMETER_REPORT_DIR, per_second_as_shipped: graphs1s ? JMETER_1S_DIR : null, per_second_by_start: graphs1sByStart ? JMETER_1S_BY_START_DIR : null, results_file: jtl ? 'results.jtl' : null },
    results_file: jtl ? { rows: jtl.rows, transaction_controller_rows: jtl.transactionControllerRows, failed_rows: jtl.failedRows, failed_rows_without_transaction_controllers: jtl.failedRowsWithoutTransactionControllers, malformed_rows: jtl.malformedRows, first_start: new Date(jtl.firstStart).toISOString(), last_end: new Date(jtl.lastEnd).toISOString(), columns: jtl.columns, missing_columns: jtl.missingColumns } : { error: jtlError },
    run_window: runWindowSource ? { start: new Date(runWindowSource.start).toISOString(), end: new Date(runWindowSource.end).toISOString(), duration_ms: runWindowSource.end - runWindowSource.start } : null,
    jmeter_rows: jmeter.statistics?.overall?.data?.[1] ?? null,
    notes: [...notes], verdicts, headline, rows, timeline_charts: timelineCharts, display,
  };
  result.seconds = (Date.now() - t0) / 1000;

  fs.writeFileSync(path.join(outDir, `${OUTPUT_BASENAME}.json`), JSON.stringify(result));
  const csvColumns = ['source', 'section', 'item', 'label', 'wir_exact', 'wir_shown', 'jmeter_exact', 'jmeter_shown', 'diff', 'diff_pct', 'status', 'precision', 'reference', 'note', 'wir_at_display_precision', 'jmeter_at_display_precision'];
  fs.writeFileSync(path.join(outDir, `${OUTPUT_BASENAME}.csv`), '﻿' + [csvColumns.join(','), ...rows.map(r => csvColumns.map(c => csvCell(r[c])).join(','))].join('\r\n') + '\r\n');
  fs.writeFileSync(path.join(outDir, 'summary.txt'), headline + '\n');
  fs.writeFileSync(path.join(outDir, `${OUTPUT_BASENAME}.html`), renderPage(result));
  console.log(`${caseId}: ${headline}`);
  for (const s of usable) {
    const v = verdicts[s.id];
    console.log(`  ${s.id}: summary ${v.summary.differs}/${v.summary.checked} differ, samplers ${v.samplers.differs}/${v.samplers.checked}, errors ${v.errors.differs}/${v.errors.checked}, timeline ${v.timeline.points_equal_as_shipped}/${v.timeline.points_checked} points equal as shipped, ${v.timeline.points_equal_by_start}/${v.timeline.points_checked_by_start} by start`);
  }
  if (verdicts[RUN_REPORT_VS_REBUILT]) console.log(`  run report vs rebuilt: ${verdicts[RUN_REPORT_VS_REBUILT].differs} of ${verdicts[RUN_REPORT_VS_REBUILT].checked} groups differ`);
  console.log(`  ${(Date.now() - t0) / 1000}s -> ${path.join(outDir, `${OUTPUT_BASENAME}.html`)}`);
  process.exitCode = anyDiffers ? 1 : 0;
}

// ============================================================================================ the page
function renderPage(result) {
  // The page renders from this JSON in the browser; per-label timeline rows stay in timeline_charts only.
  const pageData = { ...result, rows: result.rows.filter(r => r.section !== 'Timeline') };
  const json = JSON.stringify(pageData).replace(/</g, '\\u003c').replace(new RegExp('[\\u2028\\u2029]', 'g'), c => '\\u' + c.charCodeAt(0).toString(16));
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>JMeter vs Web Insight Report: ${escapeHtml(result.case_id)}</title>
<style>
:root{--bg:#f6f7f9;--panel:#ffffff;--text:#1d2330;--muted:#5d6676;--border:#dde1e8;--head:#eef1f5;--equal:#1d7a46;--equal-bg:#e3f4ea;--differs:#b4232c;--differs-bg:#fbe6e7;--nocp:#2a5db0;--nocp-bg:#e5edfa;--na:#6b7280;--na-bg:#eef0f3;--accent:#3557c8;--code:#f1f3f6}
@media (prefers-color-scheme: dark){:root:not([data-theme="light"]){--bg:#12151b;--panel:#1a1f27;--text:#e3e7ee;--muted:#9aa4b4;--border:#2c333f;--head:#222935;--equal:#6fd39b;--equal-bg:#173327;--differs:#ff8a8f;--differs-bg:#3d1c20;--nocp:#8db4ff;--nocp-bg:#1b2a45;--na:#a0a7b4;--na-bg:#262c36;--accent:#8aa4ff;--code:#222935}}
:root[data-theme="dark"]{--bg:#12151b;--panel:#1a1f27;--text:#e3e7ee;--muted:#9aa4b4;--border:#2c333f;--head:#222935;--equal:#6fd39b;--equal-bg:#173327;--differs:#ff8a8f;--differs-bg:#3d1c20;--nocp:#8db4ff;--nocp-bg:#1b2a45;--na:#a0a7b4;--na-bg:#262c36;--accent:#8aa4ff;--code:#222935}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--text);font:14px/1.45 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
header.page{padding:20px 16px 12px;max-width:1500px;margin:0 auto}
h1{font-size:22px;margin:0 0 6px}
h2{font-size:18px;margin:0}
.headline{font-family:ui-monospace,Consolas,monospace;font-size:13px;padding:8px 10px;border-radius:6px;border:1px solid var(--border);background:var(--panel);word-break:break-word}
.headline.bad{border-color:var(--differs);color:var(--differs)}.headline.good{border-color:var(--equal);color:var(--equal)}
.meta{display:grid;grid-template-columns:repeat(auto-fill,minmax(230px,1fr));gap:6px 18px;margin:12px 0 0;font-size:13px}
.meta div span{color:var(--muted);display:block;font-size:12px}
.notes{margin:10px 0 0;padding-left:18px;color:var(--muted);font-size:13px}
.bar{position:sticky;top:0;z-index:5;background:var(--bg);border-bottom:1px solid var(--border)}
.bar-inner{max-width:1500px;margin:0 auto;padding:8px 16px;display:flex;flex-wrap:wrap;gap:8px 14px;align-items:center}
.seg{display:inline-flex;flex-wrap:wrap;border:1px solid var(--border);border-radius:6px;overflow:hidden}
.explain,.note,code,.meta div,.headline{overflow-wrap:anywhere}
.seg button{border:0;background:var(--panel);color:var(--text);padding:6px 10px;cursor:pointer;font:inherit;font-size:13px}
.seg button.on{background:var(--accent);color:#fff}
.bar label{font-size:13px;display:inline-flex;gap:6px;align-items:center;cursor:pointer}
.bar input[type=search]{font:inherit;font-size:13px;padding:5px 8px;border:1px solid var(--border);border-radius:6px;background:var(--panel);color:var(--text);min-width:180px}
nav.sections{display:flex;flex-wrap:wrap;gap:6px}
nav.sections a{color:var(--text);text-decoration:none;font-size:13px;padding:4px 8px;border:1px solid var(--border);border-radius:14px;background:var(--panel)}
nav.sections a b{color:var(--differs)}
.theme{margin-left:auto;border:1px solid var(--border);background:var(--panel);color:var(--text);border-radius:6px;padding:5px 9px;cursor:pointer;font:inherit;font-size:13px}
main{max-width:1500px;margin:0 auto;padding:8px 16px 40px}
section.block{background:var(--panel);border:1px solid var(--border);border-radius:8px;margin:14px 0;padding:14px}
.block-head{display:flex;flex-wrap:wrap;gap:8px 14px;align-items:baseline;margin-bottom:10px}
.counts{display:flex;flex-wrap:wrap;gap:6px}
.chip{font-size:12px;padding:2px 8px;border-radius:10px;background:var(--na-bg);color:var(--na)}
.chip.equal{background:var(--equal-bg);color:var(--equal)}.chip.differs{background:var(--differs-bg);color:var(--differs)}.chip.no_counterpart{background:var(--nocp-bg);color:var(--nocp)}
.explain{color:var(--muted);font-size:13px;margin:0 0 10px}
.scroll{overflow-x:auto}
table{border-collapse:collapse;width:100%;font-size:13px}
th,td{border-bottom:1px solid var(--border);padding:5px 7px;text-align:left;vertical-align:top}
th{background:var(--head);position:sticky;top:0;font-weight:600;white-space:nowrap}
td.num{text-align:right;font-variant-numeric:tabular-nums;white-space:nowrap}
td.note{color:var(--muted);min-width:260px;max-width:560px}
td.chart{min-width:280px}
tr.detail td{border-bottom:2px solid var(--border);padding-top:0}
.st{font-size:12px;font-weight:600;padding:1px 7px;border-radius:9px;white-space:nowrap}
.st.equal{background:var(--equal-bg);color:var(--equal)}.st.differs{background:var(--differs-bg);color:var(--differs)}.st.no_counterpart{background:var(--nocp-bg);color:var(--nocp)}.st.not_applicable{background:var(--na-bg);color:var(--na)}
tr.differs td:first-child{box-shadow:inset 3px 0 0 var(--differs)}
.matrix td{text-align:right;font-variant-numeric:tabular-nums;white-space:nowrap;cursor:help}
.matrix td.lbl{text-align:left;cursor:default;max-width:320px;overflow:hidden;text-overflow:ellipsis}
.matrix td.equal{background:var(--equal-bg)}.matrix td.differs{background:var(--differs-bg)}.matrix td.not_applicable{background:var(--na-bg)}.matrix td.no_counterpart{background:var(--nocp-bg)}
.matrix .w{display:block;font-weight:600}.matrix .j{display:block;color:var(--muted);font-size:12px}
details{margin:4px 0}summary{cursor:pointer;color:var(--accent)}
code{background:var(--code);padding:1px 4px;border-radius:4px;font-size:12px}
.shots{display:grid;grid-template-columns:1fr;gap:16px}
.pair{display:grid;grid-template-columns:1fr 1fr;gap:10px}
.pair figure{margin:0;border:1px solid var(--border);border-radius:6px;padding:6px;background:var(--bg)}
.pair img{width:100%;height:auto;display:block}
.pair figcaption{font-size:12px;color:var(--muted);margin-top:4px}
.empty{color:var(--muted);font-style:italic}
@media (max-width:760px){.pair{grid-template-columns:1fr}.theme{margin-left:0}}
</style>
</head>
<body>
<header class="page" id="top"></header>
<div class="bar"><div class="bar-inner" id="bar"></div></div>
<main id="main"></main>
<script type="application/json" id="comparison-data">${json}</script>
<script>
(function(){
'use strict';
var D = JSON.parse(document.getElementById('comparison-data').textContent);
var state = { source: D.sources[0] ? D.sources[0].id : '', onlyDifferences: false, query: '' };
try { var saved = localStorage.getItem('jvwir-theme'); if (saved) document.documentElement.setAttribute('data-theme', saved); } catch (e) {}
var esc = function (s) { return String(s === null || s === undefined ? '' : s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;'); };
var fmt = function (v) {
  if (v === null || v === undefined || v === '') return '';
  if (typeof v !== 'number') return String(v);
  if (!isFinite(v)) return String(v);
  if (Number.isInteger(v)) return v.toLocaleString('en-US');
  var a = Math.abs(v); return v.toLocaleString('en-US', { maximumFractionDigits: a >= 100 ? 3 : a >= 1 ? 4 : 6 });
};
var pct = function (v) { return v === null || v === undefined ? '' : (Math.abs(v) < 0.005 && v !== 0 ? v.toExponential(1) : v.toFixed(2)) + '%'; };
var STATUS_TEXT = { equal: 'equal', differs: 'differs', no_counterpart: 'no counterpart', not_applicable: 'not applicable' };
var st = function (s) { return '<span class="st ' + esc(s) + '">' + esc(STATUS_TEXT[s] || s) + '</span>'; };
var matches = function (r) {
  if (state.onlyDifferences && r.status !== 'differs') return false;
  if (!state.query) return true;
  var q = state.query.toLowerCase();
  return (String(r.item) + ' ' + String(r.label)).toLowerCase().indexOf(q) >= 0;
};
function counts(rows) { var c = { checked: rows.length, equal: 0, differs: 0, no_counterpart: 0, not_applicable: 0 }; rows.forEach(function (r) { c[r.status] = (c[r.status] || 0) + 1; }); return c; }
function chips(c) {
  return '<div class="counts"><span class="chip">' + fmt(c.checked) + ' checked</span><span class="chip equal">' + fmt(c.equal) + ' equal</span><span class="chip differs">' + fmt(c.differs) + ' differ</span>' +
    (c.no_counterpart ? '<span class="chip no_counterpart">' + fmt(c.no_counterpart) + ' no counterpart</span>' : '') + (c.not_applicable ? '<span class="chip">' + fmt(c.not_applicable) + ' not applicable</span>' : '') + '</div>';
}
function header() {
  var rf = D.results_file || {};
  var html = '<h1>JMeter vs Web Insight Report: ' + esc(D.case_id) + '</h1>';
  html += '<div class="headline ' + (D.headline.indexOf('all_equal') >= 0 ? 'good' : 'bad') + '">' + esc(D.headline) + '</div>';
  html += '<div class="meta">';
  var m = function (k, v) { html += '<div><span>' + esc(k) + '</span>' + v + '</div>'; };
  m('Case', esc(D.case_id) + (D.case_arguments && D.case_arguments.length ? ' <code>' + esc(D.case_arguments.join(' ')) + '</code>' : ''));
  m('results.jtl rows', rf.rows !== undefined ? fmt(rf.rows) + (rf.transaction_controller_rows ? ' (' + fmt(rf.transaction_controller_rows) + ' transaction-controller rows)' : '') + ', ' + fmt(rf.failed_rows) + ' failed' : esc(rf.error || ''));
  m("Rows in JMeter's Total", fmt(D.jmeter_rows));
  m('Web Insight Report jar', esc(D.wir_version));
  m('JMeter', esc(D.jmeter_version));
  if (D.run_window) m('Run window', esc(new Date(D.run_window.start).toLocaleString()) + ' to ' + esc(new Date(D.run_window.end).toLocaleString()) + ' (' + fmt(Math.round(D.run_window.duration_ms / 1000)) + ' s)');
  m('Reports compared', D.sources.map(function (s) { return '<code>' + esc(s.page) + '</code> (' + esc(s.data_storage) + ')'; }).join('<br>'));
  m('Generated', esc(new Date(D.generated).toLocaleString()) + ' in ' + fmt(D.seconds) + ' s');
  html += '</div>';
  if (D.notes && D.notes.length) html += '<ul class="notes">' + D.notes.map(function (n) { return '<li>' + esc(n) + '</li>'; }).join('') + '</ul>';
  document.getElementById('top').innerHTML = html;
}
function bar() {
  var v = D.verdicts[state.source] || {};
  var sec = [['summary','Summary'],['timeline','Timeline'],['samplers','Samplers'],['errors','Errors'],['display','Display']];
  var html = '<div class="seg" role="group" aria-label="Web Insight Report">' + D.sources.map(function (s) { return '<button type="button" data-source="' + esc(s.id) + '" class="' + (s.id === state.source ? 'on' : '') + '">' + esc(s.short) + '</button>'; }).join('') + '</div>';
  html += '<label><input type="checkbox" id="onlyDiff"' + (state.onlyDifferences ? ' checked' : '') + '> Show only differences</label>';
  html += '<input type="search" id="query" placeholder="Filter by sampler or item" value="' + esc(state.query) + '">';
  html += '<nav class="sections">' + sec.map(function (s) {
    var c = v[s[0]], d = '';
    if (s[0] === 'timeline' && c) d = fmt(c.points_checked - c.points_equal_as_shipped);
    else if (c) d = fmt(c.differs);
    return '<a href="#' + s[0] + '">' + s[1] + (c ? ' <b>' + d + '</b>' : '') + '</a>';
  }).join('') + (D.verdicts.run_report_vs_rebuilt ? '<a href="#run-vs-rebuilt">Run report vs rebuilt <b>' + fmt(D.verdicts.run_report_vs_rebuilt.differs) + '</b></a>' : '') + '</nav>';
  html += '<button type="button" class="theme" id="theme">Light / dark</button>';
  var el = document.getElementById('bar'); el.innerHTML = html;
  el.querySelectorAll('[data-source]').forEach(function (b) { b.onclick = function () { state.source = b.getAttribute('data-source'); bar(); body(); }; });
  document.getElementById('onlyDiff').onchange = function (e) { state.onlyDifferences = e.target.checked; body(); };
  document.getElementById('query').oninput = function (e) { state.query = e.target.value; body(); };
  document.getElementById('theme').onclick = function () {
    var cur = document.documentElement.getAttribute('data-theme') || (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
    var next = cur === 'dark' ? 'light' : 'dark'; document.documentElement.setAttribute('data-theme', next); try { localStorage.setItem('jvwir-theme', next); } catch (e) {}
  };
}
function rowTable(rows, opts) {
  opts = opts || {};
  var shown = rows.filter(matches);
  if (!shown.length) return '<p class="empty">' + (rows.length ? 'Nothing to show with the current filter.' : 'No checks.') + '</p>';
  var h = '<div class="scroll"><table><thead><tr><th>Item</th>' + (opts.noLabel ? '' : '<th>Label</th>') + '<th>Web Insight Report shows</th><th>Web Insight Report exact</th><th>JMeter shows</th><th>JMeter / reference exact</th><th>Diff</th><th>Diff %</th><th>Status</th><th>Reference and notes</th></tr></thead><tbody>';
  shown.forEach(function (r) {
    h += '<tr class="' + esc(r.status) + '"><td>' + esc(r.item) + '</td>' + (opts.noLabel ? '' : '<td>' + esc(r.label) + '</td>') + '<td>' + esc(r.wir_shown) + '</td><td class="num">' + esc(fmt(r.wir_exact)) + '</td><td>' + esc(r.jmeter_shown) + '</td><td class="num">' + esc(fmt(r.jmeter_exact)) + '</td><td class="num">' + esc(fmt(r.diff)) + '</td><td class="num">' + esc(pct(r.diff_pct)) + '</td><td>' + st(r.status) + '</td><td class="note">' + esc(r.reference) + (r.precision ? ' <i>(' + esc(r.precision) + ')</i>' : '') + (r.note ? '<br>' + esc(r.note) : '') + '</td></tr>';
  });
  return h + '</tbody></table></div>' + (shown.length < rows.length ? '<p class="explain">' + fmt(rows.length - shown.length) + ' rows hidden by the filter.</p>' : '');
}
function rowsOf(section) { return D.rows.filter(function (r) { return r.source === state.source && r.section === section; }); }
function block(id, title, inner, c, explain) {
  return '<section class="block" id="' + id + '"><div class="block-head"><h2>' + esc(title) + '</h2>' + (c ? chips(c) : '') + '</div>' + (explain ? '<p class="explain">' + explain + '</p>' : '') + inner + '</section>';
}
function timelineBlock() {
  var charts = D.timeline_charts.filter(function (c) { return c.source === state.source; });
  var v = (D.verdicts[state.source] || {}).timeline || {};
  var c = '<div class="counts"><span class="chip">' + fmt(v.charts_checked) + ' charts, ' + fmt(v.points_checked) + ' points</span><span class="chip ' + (v.points_equal_as_shipped === v.points_checked ? 'equal' : 'differs') + '">as shipped: ' + fmt(v.points_equal_as_shipped) + ' points equal, ' + fmt(v.charts_equal_as_shipped) + ' charts</span><span class="chip ' + (v.points_equal_by_start === v.points_checked ? 'equal' : 'differs') + '">by start: ' + fmt(v.points_equal_by_start) + ' points equal, ' + fmt(v.charts_equal_by_start) + ' charts</span>' + (v.charts_shown_not_judged ? '<span class="chip">' + fmt(v.charts_shown_not_judged) + ' shown, not judged</span>' : '') + '</div>';
  var shown = charts.filter(function (ch) {
    if (state.onlyDifferences && ch.judged && ch.equal_as_shipped && ch.equal_by_start) return false;
    if (state.onlyDifferences && !ch.judged) return false;
    if (state.query) { var q = state.query.toLowerCase(); if ((ch.chart + ' ' + ch.labels.map(function (l) { return l.label; }).join(' ')).toLowerCase().indexOf(q) < 0) return false; }
    return true;
  });
  var h = '<div class="scroll"><table><thead><tr><th>Chart</th><th>Reference</th><th>Labels</th><th>Points</th><th>Equal as shipped</th><th>Equal by start</th><th>Max abs diff (shipped / start)</th><th>First differing second (shipped / start)</th><th>Status</th></tr></thead><tbody>';
  shown.forEach(function (ch) {
    var s = !ch.judged ? 'no_counterpart' : ch.equal_as_shipped ? (ch.no_counterpart ? 'no_counterpart' : 'equal') : 'differs';
    var ex = function (list) { return list.length ? '<ul>' + list.map(function (e) { return '<li><code>' + esc(e.second.slice(11, 19)) + '</code> ' + esc(e.label) + ': report ' + esc(e.wir === null ? 'no point' : fmt(e.wir)) + ', reference ' + esc(e.jmeter === null ? 'no point' : fmt(e.jmeter)) + '</li>'; }).join('') + '</ul>' : '<p class="empty">none</p>'; };
    var lbls = ch.labels.filter(function (l) { return !state.onlyDifferences || !(l.as_shipped && l.as_shipped.equal_all && l.by_start && l.by_start.equal_all); });
    var cap = 300;
    var lt = '<div class="scroll"><table><thead><tr><th>Label</th><th>Points</th><th>As shipped: equal</th><th>missing / only in reference</th><th>max abs diff</th><th>first differing</th><th>By start: equal</th><th>missing / only in reference</th><th>max abs diff</th><th>first differing</th></tr></thead><tbody>' +
      lbls.slice(0, cap).map(function (l) { var a = l.as_shipped || {}, b = l.by_start || {};
        return '<tr><td>' + esc(l.label) + (l.note ? ' <i>' + esc(l.note) + '</i>' : '') + '</td><td class="num">' + fmt(l.wir_points) + '</td><td class="num">' + fmt(a.equal) + '</td><td class="num">' + fmt(a.missing_in_jmeter) + ' / ' + fmt(a.only_in_jmeter) + '</td><td class="num">' + fmt(a.max_abs_diff) + '</td><td>' + esc(a.first_differing_second ? a.first_differing_second.slice(11, 19) : '') + '</td><td class="num">' + fmt(b.equal) + '</td><td class="num">' + fmt(b.missing_in_jmeter) + ' / ' + fmt(b.only_in_jmeter) + '</td><td class="num">' + fmt(b.max_abs_diff) + '</td><td>' + esc(b.first_differing_second ? b.first_differing_second.slice(11, 19) : '') + '</td></tr>'; }).join('') + '</tbody></table></div>' + (lbls.length > cap ? '<p class="explain">' + fmt(lbls.length - cap) + ' more labels in the JSON file.</p>' : '');
    var detailRow = '<tr class="detail"><td colspan="9"><details><summary>' + esc(ch.chart) + ': per label and first differing points</summary><p><b>First differing points as shipped</b></p>' + ex(ch.examples_as_shipped) + '<p><b>By start</b></p>' + ex(ch.examples_by_start) + lt + '</details></td></tr>';
    h += '<tr class="' + s + '"><td class="chart"><b>' + esc(ch.chart) + '</b>' + (ch.note ? '<br><span class="explain">' + esc(ch.note) + '</span>' : '') + (ch.by_start_note ? '<br><span class="explain">' + esc(ch.by_start_note) + '</span>' : '') +
      '</td><td class="note">' + esc(ch.reference) + ' <i>(' + esc(ch.precision) + ')</i></td><td class="num">' + fmt(ch.labels_checked) + '</td><td class="num">' + fmt(ch.wir_points) + '</td><td class="num">' + fmt(ch.points_equal_as_shipped) + (ch.only_jmeter_as_shipped ? '<br><span class="explain">+' + fmt(ch.only_jmeter_as_shipped) + ' only in reference</span>' : '') + '</td><td class="num">' + fmt(ch.points_equal_by_start) + (ch.only_jmeter_by_start ? '<br><span class="explain">+' + fmt(ch.only_jmeter_by_start) + ' only in reference</span>' : '') + '</td><td class="num">' + fmt(ch.max_abs_as_shipped) + ' / ' + fmt(ch.max_abs_by_start) + '</td><td>' + esc(ch.first_differing_second_as_shipped ? ch.first_differing_second_as_shipped.slice(11, 19) : '') + ' / ' + esc(ch.first_differing_second_by_start ? ch.first_differing_second_by_start.slice(11, 19) : '') + '</td><td>' + st(s) + '</td></tr>' + detailRow;
  });
  h += '</tbody></table></div>';
  if (!shown.length) h = '<p class="empty">Nothing to show with the current filter.</p>';
  return '<section class="block" id="timeline"><div class="block-head"><h2>Timeline</h2>' + c + '</div><p class="explain">The numbers behind each Timeline chart, one point per second, against JMeter at 1-second buckets: <b>as shipped</b> (JMeter places a request at the second it ended, Hits/s at the second it started) and <b>by start</b> (JMeter rebuilt to place every request at the second it started, as the Web Insight Report does). The verdict is taken as shipped. Points = the seconds the Web Insight Report holds; seconds only in the reference make a chart unequal too. Times in UTC.</p>' + h + '</section>';
}
function samplersBlock() {
  var rows = rowsOf('Samplers'); var c = counts(rows);
  var metrics = []; rows.forEach(function (r) { if (metrics.indexOf(r.item) < 0 && r.item !== 'Sampler present in both reports') metrics.push(r.item); });
  var byLabel = {}; var order = [];
  rows.forEach(function (r) { if (!byLabel[r.label]) { byLabel[r.label] = {}; order.push(r.label); } byLabel[r.label][r.item] = r; });
  order.sort(function (a, b) { return a === '\\u03a3 Total' ? -1 : b === '\\u03a3 Total' ? 1 : a < b ? -1 : a > b ? 1 : 0; });
  var shown = order.filter(function (l) {
    var rs = Object.keys(byLabel[l]).map(function (k) { return byLabel[l][k]; });
    if (state.onlyDifferences && !rs.some(function (r) { return r.status === 'differs'; })) return false;
    if (state.query && l.toLowerCase().indexOf(state.query.toLowerCase()) < 0 && !rs.some(function (r) { return r.item.toLowerCase().indexOf(state.query.toLowerCase()) >= 0; })) return false;
    return true;
  });
  var h = '<div class="scroll"><table class="matrix"><thead><tr><th>Sampler</th>' + metrics.map(function (m) { return '<th>' + esc(m) + '</th>'; }).join('') + '</tr></thead><tbody>';
  shown.forEach(function (l) {
    var rs = byLabel[l];
    if (rs['Sampler present in both reports']) { var p = rs['Sampler present in both reports']; h += '<tr><td class="lbl" title="' + esc(l) + '">' + esc(l) + '</td><td class="differs" colspan="' + metrics.length + '" style="text-align:left">' + esc(p.note) + '</td></tr>'; return; }
    h += '<tr><td class="lbl" title="' + esc(l) + '">' + (l === '\\u03a3 Total' ? '<b>' + esc(l) + '</b>' : esc(l)) + '</td>';
    metrics.forEach(function (m) {
      var r = rs[m]; if (!r) { h += '<td></td>'; return; }
      var tip = m + ' | ' + STATUS_TEXT[r.status] + '\\nWeb Insight Report exact: ' + fmt(r.wir_exact) + (r.wir_shown ? ' (shows ' + r.wir_shown + ')' : '') + '\\nJMeter exact: ' + fmt(r.jmeter_exact) + (r.jmeter_shown ? ' (shows ' + r.jmeter_shown + ')' : '') + '\\nDiff: ' + fmt(r.diff) + (r.diff_pct !== null ? ' (' + pct(r.diff_pct) + ')' : '') + '\\nReference: ' + r.reference + ' (' + (r.precision || '') + ')' + (r.note ? '\\n' + r.note : '');
      var w = r.wir_shown !== null && r.wir_shown !== '' ? r.wir_shown : (r.wir_at_display_precision !== null && r.wir_at_display_precision !== undefined ? fmt(r.wir_at_display_precision) + ' *' : fmt(r.wir_exact));
      if (r.status === 'not_applicable') w = 'n/a';
      h += '<td class="' + esc(r.status) + '" title="' + esc(tip) + '"><span class="w">' + esc(w) + '</span><span class="j">' + esc(r.jmeter_shown !== null && r.jmeter_shown !== undefined ? r.jmeter_shown : fmt(r.jmeter_exact)) + '</span></td>';
    });
    h += '</tr>';
  });
  h += '</tbody></table></div>';
  if (!shown.length) h = '<p class="empty">Nothing to show with the current filter.</p>';
  return block('samplers', 'Samplers', h + '<details><summary>Every check as a list (exact values, diff, diff %)</summary>' + rowTable(rows) + '</details>', c,
    'Each cell: <b>what the Web Insight Report shows</b> (top; * = not displayed by the page, its data at display precision) and what <span style="color:var(--muted)">JMeter\\'s Statistics / APDEX tables show</span> (below). Green = equal at the precision the Web Insight Report displays, red = differs. Hover a cell for both exact values, the diff, the diff % and the note. The <b>\\u03a3 Total</b> row is the Samplers tab\\'s own total row (shown when \\u03a3 Total is ticked), compared with JMeter\\'s Total.');
}
function displayBlock() {
  var d = D.display;
  if (!d) return block('display', 'Display', '<p class="empty">Display check not run.</p>');
  if (d.error) return block('display', 'Display', '<p class="empty">' + esc(d.error) + '</p>');
  var t = (d.verdict && isFinite(d.verdict.checked)) ? d.verdict : (d.totals || {});
  var c = { checked: t.checked || 0, equal: t.equal || 0, differs: t.differs || 0 };
  var h = '';
  var drows = rowsOf('Display');
  if (d.report && d.report !== state.source) h += '<p class="explain">The display check ran on <code>' + esc(d.report) + '</code>; switch to that report above to see its chart results.</p>';
  if (drows.length) {
    var shownRows = drows.filter(function (r) { return matches(r); });
    h += '<div class="scroll"><table><thead><tr><th>Chart</th><th>View</th><th>Points drawn equal</th><th>Points checked</th><th>Issues</th><th>Status</th><th>Notes</th></tr></thead><tbody>' + shownRows.map(function (r) { return '<tr class="' + esc(r.status) + '"><td>' + esc(r.item) + '</td><td>' + esc(r.label) + '</td><td class="num">' + fmt(r.wir_exact) + '</td><td class="num">' + fmt(r.jmeter_exact) + '</td><td class="num">' + fmt(r.diff) + '</td><td>' + st(r.status) + '</td><td class="note">' + esc(r.note) + '</td></tr>'; }).join('') + '</tbody></table></div>';
  }
  var kv = function (title, o) {
    if (!o) return '';
    if (typeof o !== 'object') return '<p class="explain"><b>' + esc(title) + ':</b> ' + esc(o) + '</p>';
    return '<p class="explain"><b>' + esc(title) + ':</b> ' + Object.keys(o).map(function (k) { var v = o[k]; return esc(k.replace(/_/g, ' ')) + ' ' + esc(typeof v === 'object' && v !== null ? Object.keys(v).map(function (x) { return x.replace(/_/g, ' ') + ' ' + v[x]; }).join(', ') : fmt(v)); }).join('; ') + '</p>';
  };
  h += kv('Display check verdict (counted here: every view and granularity)', d.verdict) + kv('Display check totals', d.totals) + kv('Display check summary', d.summary);
  var shots = d.screenshots || [];
  if (shots.length) {
    h += '<h3 id="display-screenshots">Screenshots: Web Insight Report chart beside JMeter\\'s chart</h3><div class="shots">' + shots.map(function (s) {
      return '<div><b>' + esc(s.chart) + '</b><div class="pair"><figure><a href="' + esc(s.wir) + '" target="_blank" rel="noopener"><img loading="lazy" src="' + esc(s.wir) + '" alt="Web Insight Report: ' + esc(s.chart) + '"></a><figcaption>Web Insight Report: ' + esc(s.chart) + '</figcaption></figure><figure><a href="' + esc(s.jmeter) + '" target="_blank" rel="noopener"><img loading="lazy" src="' + esc(s.jmeter) + '" alt="JMeter: ' + esc(s.jmeter_chart_title || '') + '"></a><figcaption>JMeter: ' + esc(s.jmeter_chart_title || '') + '</figcaption></figure></div></div>';
    }).join('') + '</div>';
  }
  if (!h) h = '<p class="empty">The display check wrote no chart results.</p>';
  return block('display', 'Display', h, c, 'What each Timeline chart actually draws, read from the chart in a headless browser (written by the display check, <code>' + esc(d.file || 'display/display-check.json') + '</code>).');
}
function body() {
  var html = '';
  var sr = rowsOf('Summary');
  html += block('summary', 'Summary', rowTable(sr, { noLabel: false }), counts(sr), 'The Summary tab\\'s tiles and Top 5 Slowest Samplers against JMeter\\'s Statistics Total, APDEX and Requests Summary. Max Threads has no JMeter counterpart: it is checked against results.jtl.');
  html += timelineBlock();
  html += samplersBlock();
  var er = rowsOf('Errors');
  html += block('errors', 'Errors', rowTable(er), counts(er), 'The Web Insight Report keeps one Error Summary row per sampler + response code; JMeter one Errors-table row per code/message (or assertion message) across samplers. The Web Insight Report rows are re-added into JMeter\\'s rows through results.jtl. Every failed request must land in exactly one row on each side. The first-500 views have no JMeter counterpart and are checked against the first 500 failed rows of results.jtl.');
  html += displayBlock();
  if (D.verdicts.run_report_vs_rebuilt) {
    var rr = D.rows.filter(function (r) { return r.source === 'run_report_vs_rebuilt'; });
    var rrShown = rr.filter(matches);
    var rrTable = rrShown.length ? '<div class="scroll"><table><thead><tr><th>What</th><th>Sampler / series</th><th>Values equal</th><th>Values that differ</th><th>Status</th><th>First differences (report written during the run vs rebuilt)</th></tr></thead><tbody>' + rrShown.map(function (r) {
      return '<tr class="' + esc(r.status) + '"><td>' + esc(r.item) + '</td><td>' + esc(r.label) + '</td><td>' + esc(r.wir_exact) + '</td><td class="num">' + fmt(r.diff) + (r.diff ? ' (' + pct(r.diff_pct) + ')' : '') + '</td><td>' + st(r.status) + '</td><td class="note">' + esc(r.note.replace(/^First differences \(run report vs rebuilt\): /, '')) + '</td></tr>';
    }).join('') + '</tbody></table></div>' : '<p class="empty">Nothing to show with the current filter.</p>';
    html += block('run-vs-rebuilt', 'Run report vs rebuilt: where the two Web Insight Reports differ', rrTable, counts(rr), 'The report the listener wrote during the run against the one jmeter -g rebuilt from results.jtl with the same jar, value by value (whole numbers and times exactly, decimals within 1e-9 relative). Transaction controllers and per-second percentiles above 128 samples per second (a random sample) are expected to differ.');
  }
  document.getElementById('main').innerHTML = html;
}
header(); bar(); body();
})();
</script>
</body>
</html>
`;
}

// Runs as a script (compare-with-jmeter.sh); its tests import it. realpath: a link to this file still runs it, as
// Node resolves the entry point's links; case: Windows paths may differ only in case.
const isEntryPoint = (() => {
  if (!process.argv[1]) return false;
  let entry; try { entry = fs.realpathSync(path.resolve(process.argv[1])); } catch { return false; }
  const self = fileURLToPath(import.meta.url);
  return process.platform === 'win32' ? entry.toLowerCase() === self.toLowerCase() : entry === self;
})();
if (isEntryPoint) {
  main().catch(e => {
    console.error(e && e.stack ? e.stack : e);
    try { couldNotRun(process.argv[2] ? path.resolve(process.argv[2]) : null, String(e && e.message ? e.message : e)); } catch { process.exit(2); }
  });
}
