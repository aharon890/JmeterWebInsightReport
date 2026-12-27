#!/usr/bin/env node
// R09's judge (test-plans/scripts/check-display-against-jmeter.sh, M-WIR-DISPLAY-02): holds one case's display check and JMeter
// comparison to what they must find, check by check, and writes each as a result line (WIR-W20-nnn).
//
//   node judge-display-check.mjs --case=<id> --dir=<caseDir> --report=<page.html> --expect=<display-expectations.json>
//                                [--plant=<fault>] [--suite-version=<commit>]
//
// It reads, in <caseDir>: display/display-check.json (web-insight-report-display-check.mjs: what each chart DRAWS
// against chartData's per-second arrays), comparison/jmeter-vs-web-insight-report.json (jmeter-vs-web-insight-report.mjs:
// chartData's per-second series against JMeter's HTML report at 1 s) and inputs/jmeter-html-report-1s/content/js/graph.js
// (JMeter's own 1 s report, for the arrays the comparison does not read). The oracle for every number is JMeter's HTML
// report over the same results file, or the results file itself where JMeter's report has no counterpart.
//
// Without --plant: a line per check, pass when it found what JMeter says, and the expectations file's reason as a skip
// for a check that is not judged on this case. With --plant: the case is a planted fault's page, and one line says
// whether exactly the checks the expectations file names for that fault failed, and every other one passed.
// Writes <caseDir>/judged.jsonl (F3 check lines, no summary). Exit 0: as expected; 1: not; 2: could not run.
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';

const arg = name => { const a = process.argv.find(x => x.startsWith(`--${name}=`)); return a ? a.slice(name.length + 3) : null; };
const caseId = arg('case'), dir = arg('dir'), reportFile = arg('report'), expectFile = arg('expect'), plant = arg('plant');
const couldNotRun = m => { console.error(`judge ${caseId || ''}: could not run: ${m}`); process.exit(2); };
if (!caseId || !dir || !reportFile || !expectFile) couldNotRun('usage: --case= --dir= --report= --expect= [--plant=]');
const readJson = f => { try { return JSON.parse(fs.readFileSync(f, 'utf8')); } catch (e) { return { __error: `${f}: ${e.message}` }; } };

const expectations = readJson(expectFile);
if (expectations.__error) couldNotRun(expectations.__error);
const caseExpect = (expectations.cases || {})[plant ? expectations.plants?.[plant]?.case : caseId];
if (!caseExpect) couldNotRun(`the expectations name no case ${plant ? 'for plant ' + plant : caseId}`);
const notJudged = caseExpect.notJudged || {};

const display = readJson(path.join(dir, 'display', 'display-check.json'));
const comparison = readJson(path.join(dir, 'comparison', 'jmeter-vs-web-insight-report.json'));

// chartData, from the page file (as both campaign scripts read it)
function chartDataOf(file) {
  const html = fs.readFileSync(file, 'utf8');
  const marker = 'var chartData = ';
  const at = html.indexOf(marker);
  if (at < 0) throw new Error('no chartData in ' + file);
  const from = at + marker.length;
  let data = JSON.parse(html.slice(from, html.indexOf(';\n', from)));
  if (typeof data === 'string') data = JSON.parse(data);
  if (data && Object.keys(data).length === 0) throw new Error('chartData is in a sidecar file; R09 reads inline pages');
  return data;
}
let chartData;
try { chartData = chartDataOf(reportFile); } catch (e) { couldNotRun(e.message); }

// JMeter's graph.js: var <name>Infos = { ... data: {"result": {...}} ...}. As the comparison reads it
// (jmeter-vs-web-insight-report.mjs readJmeterGraphs); JMeter's report JS holds bare NaN, so it is evaluated.
function readJmeterGraphs(reportDir) {
  const file = path.join(reportDir, 'content', 'js', 'graph.js');
  if (!fs.existsSync(file)) return null;
  const graphs = {};
  let current = null;
  for (const l of fs.readFileSync(file, 'utf8').split('\n')) {
    const m = l.match(/^var (\w+)Infos = \{/);
    if (m) current = m[1];
    const d = l.match(/^\s*data\s*:\s*(\{"result".*\}),\s*$/);
    if (d && current) { graphs[current] = vm.runInNewContext('(' + d[1] + ')').result; current = null; }
  }
  return graphs;
}
const graphs = readJmeterGraphs(path.join(dir, 'inputs', 'jmeter-html-report-1s'));

const lines = [];
const line = (checkId, where, status, expected, actual, oracle, note = '', evidence = null) => lines.push({
  type: 'check', suite: 'wir', checkId, family: 'W20', scenario: caseId + (plant ? ':' + plant : ''), ledgerId: null, runId: chartData.runId ?? null,
  hub: null, where, expected, actual, status, oracle, evidence, note,
});
const judge = (id, where, ok, expected, actual, oracle, note, evidence) => {
  if (notJudged[id]) return line(id, where, 'skip', expected, actual, oracle, 'not judged on this case: ' + notJudged[id], evidence);
  if (ok === null) return line(id, where, 'checker-error', expected, actual, oracle, note, evidence);
  return line(id, where, ok ? 'pass' : 'fail', expected, actual, oracle, note, evidence);
};

// ------------------------------------------------------------------ 001-009: what the charts draw
const CHART_CHECKS = [
  ['WIR-W20-001', 'summary-response-time-chart', 'Summary tab, Response Time Over Time'],
  ['WIR-W20-002', 'response-time-chart', 'Timeline tab, Response Time Over Time'],
  ['WIR-W20-003', 'throughput-chart', 'Timeline tab, Throughput Over Time'],
  ['WIR-W20-004', 'error-rate-chart', 'Timeline tab, Error Rate Over Time'],
  ['WIR-W20-005', 'bytes-throughput-chart', 'Timeline tab, Bytes Throughput Over Time'],
  ['WIR-W20-006', 'connect-latency-chart', 'Timeline tab, Connect Time vs Latency vs Processing'],
  ['WIR-W20-007', 'response-codes-chart', 'Timeline tab, Response Codes Over Time'],
];
const displayOracle = 'chartData\'s per-second arrays (held to JMeter\'s 1 s report by WIR-W20-010 to -026), folded into each view as JMeter folds a window (TimeStampKeysSelector, TimeRateAggregator)';
const displayEvidence = 'display/display-check.json';
if (display.__error || display.could_not_run) {
  for (const [id, , where] of CHART_CHECKS) judge(id, where, null, '0 issues', null, displayOracle, 'the display check did not run: ' + (display.__error || display.could_not_run), displayEvidence);
  judge('WIR-W20-008', 'tooltips', null, 'equal', null, displayOracle, 'the display check did not run', displayEvidence);
  judge('WIR-W20-009', 'default granularity and the views checked', null, '', null, displayOracle, 'the display check did not run', displayEvidence);
} else {
  for (const [id, chartId, where] of CHART_CHECKS) {
    const passes = display.charts.filter(c => c.chart_element === chartId);
    const points = passes.reduce((a, c) => a + c.points_checked, 0), issues = passes.reduce((a, c) => a + c.issues_total, 0);
    const views = passes.map(c => `${c.granularity_ms / 1000} s${c.sigma_total_ticked ? ' Σ' : ''}: ${c.points_equal}/${c.points_checked}${c.issues_total ? ` (${c.issues_total} issues ${JSON.stringify(c.issues_by_reason)})` : ''}`).join('; ');
    const first = passes.flatMap(c => c.issues.slice(0, 1).map(i => `${c.granularity_ms / 1000} s: ${i.series ?? ''} ${i.x_time ?? ''} drawn ${i.drawn} expected ${i.expected} (${i.detail})`))[0];
    judge(id, where + ', every drawn point, ' + passes.length + ' views', points === 0 ? null : issues === 0,
      '0 issues', `${issues} issues over ${points} points`, displayOracle, views + (first ? '. First: ' + first : '') + (points === 0 ? '. Compared nothing' : ''), displayEvidence);
  }
  const t = display.tooltips;
  judge('WIR-W20-008', 'tooltips, three points a chart, at the default view and one above 1 s', t.checked === 0 ? null : t.issues.length === 0,
    `${t.checked} equal`, `${t.equal} of ${t.checked}`, 'the expected value, written as the page writes it', t.issues[0] ? `first: ${t.issues[0].chart} ${t.issues[0].series}: shows ${JSON.stringify(t.issues[0].tooltip_value)}, expected ${JSON.stringify(t.issues[0].expected_text)}` : '', displayEvidence);
  const wanted = expectations.granularities || [1000, 5000, 10000, 60000];
  const missing = wanted.filter(g => !display.granularities_checked.includes(g));
  const ok = !display.default_granularity_issue && missing.length === 0 && (display.page_errors || []).length === 0;
  judge('WIR-W20-009', 'the default granularity, the views checked, no script error', ok,
    `default ${display.default_granularity_expected_ms} ms, views ${wanted.join(', ')} ms, 0 page errors`,
    `default ${display.default_granularity_ms} ms, views ${display.granularities_checked.join(', ')} ms, ${(display.page_errors || []).length} page errors`,
    'the docs\' default granularity rule (03-Timeline-Tab.md:180-186), from the stored seconds\' span',
    [display.default_granularity_issue ? 'default: ' + JSON.stringify(display.default_granularity_issue) : '', missing.length ? 'views not checked: ' + missing.join(', ') : '', ...(display.page_errors || []).slice(0, 2)].filter(Boolean).join('; '), displayEvidence);
}

// ------------------------------------------------------------------ 010-020, 026: the JMeter comparison's own sections
const COMPARED = [
  ['WIR-W20-010', 'Response Time Over Time (mean), per sampler', 'as_shipped'],
  ['WIR-W20-011', 'Latency (Connect Time vs Latency chart), per sampler', 'as_shipped'],
  ['WIR-W20-012', 'Connect Time (Connect Time vs Latency chart), per sampler', 'as_shipped'],
  ['WIR-W20-013', 'Throughput Over Time, per sampler', 'by_start'],
  ['WIR-W20-014', 'Error Rate Over Time, per sampler', 'as_shipped'],
  ['WIR-W20-015', 'Throughput Over Time, Σ Total vs Hits Per Second', 'as_shipped'],
  ['WIR-W20-016', 'Throughput Over Time, Σ Total vs Total Transactions Per Second', 'by_start'],
  ['WIR-W20-017', 'Error Rate Over Time, Σ Total', 'as_shipped'],
  ['WIR-W20-018', 'Bytes Throughput Over Time, received (Σ Total)', 'as_shipped'],
  ['WIR-W20-019', 'Bytes Throughput Over Time, sent (Σ Total)', 'as_shipped'],
  ['WIR-W20-020', 'Response Time Over Time, Σ Total (mean)', 'as_shipped'],
  ['WIR-W20-026', 'Response Time Over Time, Max per sampler', 'as_shipped'],
];
const PLACED = { as_shipped: 'placed by end time, as JMeter ships it', by_start: 'placed by start time (built with sampleresult.timestamp.start=false)' };
const comparisonEvidence = 'comparison/jmeter-vs-web-insight-report.json';
const charts = comparison.__error ? [] : (comparison.timeline_charts || []).filter(c => c.source === 'web-insight-report');
for (const [id, title, placement] of COMPARED) {
  const c = charts.find(x => x.chart === title);
  if (!c) { judge(id, 'chartData: ' + title, null, 'equal ' + placement, null, 'JMeter\'s HTML report at 1 s', comparison.__error || comparison.could_not_run || 'the comparison has no such chart', comparisonEvidence); continue; }
  const equalPoints = placement === 'as_shipped' ? c.points_equal_as_shipped : c.points_equal_by_start;
  const only = placement === 'as_shipped' ? c.only_jmeter_as_shipped : c.only_jmeter_by_start;
  const allEqual = placement === 'as_shipped' ? c.equal_as_shipped : c.equal_by_start;
  const labelsEqual = placement === 'as_shipped' ? c.labels_equal_as_shipped : c.labels_equal_by_start;
  const ex = (placement === 'as_shipped' ? c.examples_as_shipped : c.examples_by_start)[0];
  judge(id, 'chartData: ' + title, c.wir_points === 0 ? null : allEqual,
    `${c.wir_points} of ${c.wir_points} points equal, ${PLACED[placement]}`,
    `${equalPoints} of ${c.wir_points} equal, ${only} seconds only in the reference; ${labelsEqual} of ${c.labels_checked} series all equal`,
    c.reference + ' (' + c.precision + ')', ex ? `first differing: ${ex.label} ${ex.second}: WIR ${ex.wir}, reference ${ex.jmeter}` : '', comparisonEvidence);
}

// ------------------------------------------------------------------ 021-025: chartData arrays the comparison does not read
const TS = chartData.timestamps || [];
const r2 = x => Math.round(x * 100) / 100;
const fromWir = arr => { const m = new Map(); if (arr) arr.forEach((v, i) => { if (v != null && v !== 0) m.set(TS[i], v); }); return m; };
const fromJmeter = (graph, label) => {
  const s = graph?.series?.find(x => x.label === label);
  const m = new Map();
  if (s) for (const [x, y] of s.data) if (y != null && y !== 0) m.set(Number(x), y);
  return m;
};
const sum = (a, b) => { const m = new Map(a); for (const [k, v] of b) m.set(k, (m.get(k) ?? 0) + v); return m; };
function compareMaps(wir, jm) {
  let equal = 0, differ = 0, first = null;
  for (const k of new Set([...wir.keys(), ...jm.keys()])) {
    const a = wir.get(k), b = jm.get(k);
    if (a !== undefined && b !== undefined && r2(a) === r2(b)) equal++;
    else { differ++; if (!first || k < first.k) first = { k, a, b }; }
  }
  return { equal, differ, first, points: wir.size };
}
const ownOracle = 'JMeter\'s HTML report at 1 s (inputs/jmeter-html-report-1s/content/js/graph.js), as shipped: placed by end time';
const ownEvidence = 'inputs/jmeter-html-report-1s/content/js/graph.js';
function ownCheck(id, where, pairs) {
  if (!graphs) return judge(id, where, null, 'equal', null, ownOracle, 'no JMeter 1 s report in inputs/', ownEvidence);
  let equal = 0, differ = 0, points = 0, first = null;
  for (const [label, wir, jm] of pairs) {
    const r = compareMaps(wir, jm);
    equal += r.equal; differ += r.differ; points += r.points;
    if (r.first && !first) first = `${label} ${new Date(r.first.k).toISOString()}: WIR ${r.first.a ?? '(none)'}, JMeter ${r.first.b ?? '(none)'}`;
  }
  judge(id, where, points === 0 ? null : differ === 0, `every second equal, ${pairs.length} series`, `${equal} equal, ${differ} differ`, ownOracle, first ? 'first differing: ' + first : (points === 0 ? 'compared nothing' : ''), ownEvidence);
}
const codes = chartData.responseCodes || {};
ownCheck('WIR-W20-021', 'chartData.responseCodes (Response Codes Over Time): responses per second, per code', Object.keys(codes).map(code =>
  [code, fromWir(codes[code]), fromJmeter(graphs?.codesPerSecond, code.trim() ? code : 'EMPTY_RES_CODE')])
  .concat((graphs?.codesPerSecond?.series || []).filter(s => !(s.label in codes) && !(s.label === 'EMPTY_RES_CODE' && '' in codes)).map(s => [s.label + ' (only in JMeter)', new Map(), fromJmeter(graphs.codesPerSecond, s.label)])));
const totals = chartData.totalSeries || {};
ownCheck('WIR-W20-022', 'chartData.totalSeries.receivedBytes (Bytes Throughput Over Time, Σ Total (Received))', [['Σ Total (Received)', fromWir(totals.receivedBytes), fromJmeter(graphs?.bytesThroughputOverTime, 'Bytes received per second')]]);
ownCheck('WIR-W20-023', 'chartData.totalSeries.sentBytes (Bytes Throughput Over Time, Σ Total (Sent))', [['Σ Total (Sent)', fromWir(totals.sentBytes), fromJmeter(graphs?.bytesThroughputOverTime, 'Bytes sent per second')]]);
const ps = chartData.perSamplerSeries || {};
ownCheck('WIR-W20-024', 'chartData.perSamplerSeries[*].samples (the weights of every mean): samples per second, per sampler', Object.keys(ps).map(l =>
  [l, fromWir(ps[l].samples), sum(fromJmeter(graphs?.transactionsPerSecond, l + '-success'), fromJmeter(graphs?.transactionsPerSecond, l + '-failure'))]));
ownCheck('WIR-W20-025', 'chartData.sampleCounts (the weights of the Σ Total lines): samples per second', [['Σ Total', fromWir(chartData.sampleCounts),
  sum(fromJmeter(graphs?.totalTPS, 'Transaction-success'), fromJmeter(graphs?.totalTPS, 'Transaction-failure'))]]);

// ------------------------------------------------------------------ 027-029: shown, never judged here
line('WIR-W20-027', 'Max Active Threads (Response Time Over Time, Summary chart)', 'skip', null, null, 'JMeter Active Threads Over Time', 'different definitions (F9): WIR draws the most threads running in the window, JMeter the mean threads per thread group; the drawing itself is held by WIR-W20-001/-002');
line('WIR-W20-028', 'per-sampler P50, P90, P95, P99 lines', 'skip', null, null, null, 'JMeter\'s report has no per-sampler percentile over time, and its method interpolates; WIR takes the Aggregate Report\'s percentile, held per second by chart-values.spec.ts (R05)');
line('WIR-W20-029', 'the comparison\'s own Response Codes section', 'skip', null, null, null, 'it reads WIR 4.x\'s data (the first 500 failed samples); WIR-W20-021 holds chartData.responseCodes to JMeter\'s Codes per Second instead');

// ------------------------------------------------------------------ out
const judged = lines.filter(l => l.status !== 'skip');
const failing = judged.filter(l => l.status !== 'pass').map(l => l.checkId);
let exit = failing.length ? 1 : 0;
let out = lines;
if (plant) {
  const p = expectations.plants[plant];
  const mustFail = new Set(p.mustFail || []);
  const wrongPass = [...mustFail].filter(id => !failing.includes(id) && !notJudged[id]);
  const wrongFail = failing.filter(id => !mustFail.has(id));
  const ok = wrongPass.length === 0 && wrongFail.length === 0;
  out = [{
    type: 'check', suite: 'wir', checkId: p.checkId, family: 'W20', scenario: caseId + ':' + plant, ledgerId: null, runId: chartData.runId ?? null, hub: null,
    where: `planted fault "${plant}" on ${p.case}: ${p.what}`, expected: `fail: ${[...mustFail].join(', ')}; every other check passes`,
    actual: `fail: ${failing.join(', ') || 'none'}`, status: ok ? 'pass' : 'fail', oracle: 'the checks above', evidence: 'judged.jsonl',
    note: [wrongPass.length ? 'did not fail: ' + wrongPass.join(', ') : '', wrongFail.length ? 'failed beside the planted fault: ' + wrongFail.join(', ') : ''].filter(Boolean).join('; '),
  }];
  fs.writeFileSync(path.join(dir, 'judged-checks.jsonl'), lines.map(l => JSON.stringify(l)).join('\n') + '\n');
  exit = ok ? 0 : 1;
}
fs.writeFileSync(path.join(dir, 'judged.jsonl'), out.map(l => JSON.stringify(l)).join('\n') + '\n');
const count = s => lines.filter(l => l.status === s).length;
console.log(`judge ${caseId}${plant ? ' (planted ' + plant + ')' : ''}: ${count('pass')} pass, ${count('fail')} fail, ${count('skip')} not judged, ${count('checker-error')} checker errors`
  + (plant ? ` -> the plant ${out[0].status === 'pass' ? 'was caught as predicted' : 'was NOT caught as predicted: ' + out[0].note}` : ''));
// A plant's own failures are what it was planted for: only a check that answered otherwise than predicted is printed
const shown = plant ? lines.filter(l => (out[0].note || '').includes(l.checkId)) : lines.filter(l => l.status === 'fail' || l.status === 'checker-error');
for (const l of shown) console.log(`  ${l.status.toUpperCase()} ${l.checkId} ${l.where}: expected ${l.expected}, got ${l.actual}${l.note ? ' — ' + l.note : ''}`);
process.exit(exit);
