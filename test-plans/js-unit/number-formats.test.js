/**
 * The page's small number functions that only a browser test ran: bytes, elapsed time on an axis, the response time axis'
 * unit, the largest value of a chart, the elapsed pairs of the Compare charts, the changes that make a REGRESSION,
 * the Top 5 CSV's figures, a seeded floor, both sides of a compared row and how its change is written and coloured, the
 * parts of a response time, a figure as the Samplers table writes it, the labels of a time axis. Mutation testing
 * (test-plans/scripts/mutation-test.mjs) found that a change of any of them went unnoticed here. Expected values: the
 * definitions (1 KB is 1,024 bytes, a minute 60 seconds) and hand arithmetic, on both sides of every limit.
 */
'use strict';

const assert = require('assert');
const { loadReportJs, loadReportScope } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });
/* What the page's own context made is of another realm: compared by its text. */
const same = (actual, expected, what) => assert.strictEqual(JSON.stringify(actual), JSON.stringify(expected), what);

test('bytes: B under 1,024, KB from there, MB from 1,048,576, one decimal', () => {
    const { formatBytes } = loadReportScope();
    assert.strictEqual(formatBytes(0), '0 B');
    assert.strictEqual(formatBytes(1023), '1023 B');
    assert.strictEqual(formatBytes(1024), '1.0 KB');
    assert.strictEqual(formatBytes(1536), '1.5 KB');
    assert.strictEqual(formatBytes(1047552), '1023.0 KB');
    assert.strictEqual(formatBytes(1048576), '1.0 MB');
    assert.strictEqual(formatBytes(2621440), '2.5 MB');
});

test('an elapsed axis label: seconds while less than an hour is in view, hours and minutes above', () => {
    const { formatElapsed } = loadReportScope();
    for (const range of [60000, 119999, 120000, 3599999]) {
        assert.strictEqual(formatElapsed(0, range), '0:00', range + ' ms in view');
        assert.strictEqual(formatElapsed(59999, range), '0:59', 'a second begun is not a second passed');
        assert.strictEqual(formatElapsed(60000, range), '1:00');
        assert.strictEqual(formatElapsed(605000, range), '10:05');
        assert.strictEqual(formatElapsed(3599000, range), '59:59');
        assert.strictEqual(formatElapsed(3600000, range), '1:00:00');
        assert.strictEqual(formatElapsed(3725000, range), '1:02:05');
        assert.strictEqual(formatElapsed(-5000, range), '0:00', 'before the start is the start');
    }
    assert.strictEqual(formatElapsed(2700000, 3600000), '45m');
    assert.strictEqual(formatElapsed(3600000, 3600000), '1:00');
    assert.strictEqual(formatElapsed(3725000, 7200000), '1:02');
});

test('an elapsed axis label with no range given reads the range in view', () => {
    const scope = loadReportScope();
    scope.getEffectiveVisibleRange = () => 7200000;
    assert.strictEqual(scope.formatElapsed(3725000), '1:02');
    scope.getEffectiveVisibleRange = () => 60000;
    assert.strictEqual(scope.formatElapsed(3725000), '1:02:05');
});

test('the time axis counts from the start of the test in timer mode and reads the clock otherwise', () => {
    const scope = loadReportScope();
    scope.getEffectiveVisibleRange = () => 60000;
    scope.getTestStart = () => 1700000000000;
    scope.formatClock = (v) => 'clock ' + v;
    scope.timeDisplayMode = 'timer';
    assert.strictEqual(scope.formatTimeAxis(1700000065000), '1:05');
    scope.timeDisplayMode = 'clock';
    assert.strictEqual(scope.formatTimeAxis(1700000065000), 'clock 1700000065000');
});

test('the response time axis: ms under a second, then sec, min and hr with one decimal', () => {
    const { getResponseTimeUnit, makeResponseTimeAxisFormatter } = loadReportScope();
    const unit = (max) => { const u = getResponseTimeUnit(max); return [u.divisor, u.suffix, u.decimals]; };
    same(unit(999), [1, 'ms', 0]);
    same(unit(1000), [1000, 'sec', 1]);
    same(unit(59999), [1000, 'sec', 1]);
    same(unit(60000), [60000, 'min', 1]);
    same(unit(3599999), [60000, 'min', 1]);
    same(unit(3600000), [3600000, 'hr', 1]);
    assert.strictEqual(makeResponseTimeAxisFormatter(800)(250), '250');
    assert.strictEqual(makeResponseTimeAxisFormatter(5000)(2500), '2.5');
    assert.strictEqual(makeResponseTimeAxisFormatter(5000)(0), '0', 'zero has no decimals');
    assert.strictEqual(makeResponseTimeAxisFormatter(120000)(90000), '1.5');
    assert.strictEqual(makeResponseTimeAxisFormatter(7200000)(5400000), '1.5');
});

test('a chart value is a time, but the threads\' line is a whole number of threads', () => {
    const scope = loadReportScope();
    assert.strictEqual(scope.formatChartValue(12.6, scope.MAX_THREADS_SERIES), 13);
    assert.strictEqual(scope.formatChartValue(3000, 'GET /'), '3.00 s');
});

/* What a chart's tooltip says of the series under the cursor, its first line (the time) left out. */
function tooltipLines(scope, formatter, values) {
    scope.globalChartData = { timestamps: [1700000000000], reportTimeZone: 'UTC' };
    const params = Object.entries(values).map(([seriesName, v]) => ({ seriesName, marker: '', value: [1700000031000, v] }));
    return formatter(params).split('<br/>').slice(1).filter(Boolean).map((line) => line.replace(/<\/?b>/g, '').trim());
}

test('a series with no value under the cursor is left out of the tooltip, never written as 0 (F-257)', () => {
    const scope = loadReportScope();
    same(tooltipLines(scope, scope.chartTooltipFormatter, { 'GET /alpha': null, 'GET /beta': 320, [scope.MAX_THREADS_SERIES]: 2 }),
        ['GET /beta: 320 ms', scope.MAX_THREADS_SERIES + ': 2']);
    same(tooltipLines(scope, scope.chartTooltipFormatter, { 'GET /alpha': 0, [scope.MAX_THREADS_SERIES]: null }), ['GET /alpha: 0 ms'],
        'an answer in 0 ms is a value');
});

test('a detail chart writes a rate and a percent in their own unit, the others as times (F-255)', () => {
    const scope = loadReportScope();
    const read = (chart, v) => tooltipLines(scope, scope.detailTooltipFormatter(scope.DETAIL_CHART_RENDERERS[chart]), { x: v })[0];
    for (const [v, text] of [[8 / 60, '0.13/s'], [1 / 60, '0.02/s'], [1 / 600, '0.0017/s'], [4, '4/s'], [1.6, '1.6/s'], [1234.567, '1234.57/s']]) {
        assert.strictEqual(read('throughput', v), 'x: ' + text);
    }
    for (const [v, text] of [[12.5, '12.5%'], [100 / 9, '11.11%'], [100, '100%'], [0, '0%'], [0.004, '0.004%']]) {
        assert.strictEqual(read('errorRate', v), 'x: ' + text);
    }
    for (const chart of ['throughput', 'errorRate']) assert.strictEqual(read(chart, null), undefined, chart);
    for (const chart of ['responseTime', 'connectLatency', 'percentiles', 'timingParts']) assert.strictEqual(read(chart, 1200), 'x: 1.20 s', chart);
});

test('the largest value of a chart, whatever shape its points have', () => {
    const { getMaxFromSeries } = loadReportScope();
    assert.strictEqual(getMaxFromSeries([]), 0);
    assert.strictEqual(getMaxFromSeries([{}, { data: [] }]), 0);
    assert.strictEqual(getMaxFromSeries([{ data: [3, 9, 4] }]), 9);
    assert.strictEqual(getMaxFromSeries([{ data: [[1000, 7], [2000, 5]] }]), 7, 'a pair\'s value, never its time');
    assert.strictEqual(getMaxFromSeries([{ data: [{ value: [1000, 11] }, { value: [2000, 2] }] }]), 11);
    assert.strictEqual(getMaxFromSeries([{ data: [[1, 2]] }, {}, { data: [[1, 8], [2, null]] }, { data: [null, 6] }]), 8);
    assert.strictEqual(getMaxFromSeries([{ data: [[1, '99'], [2, 4]] }]), 4, 'text is no value');
});

test('the Compare charts\' pairs: time since the run\'s own start, a bucket with no value left out', () => {
    const { zipElapsed } = loadReportScope();
    same(zipElapsed([5000, 6000, 7000], [1, null, 0], 5000), [[0, 1], [2000, 0]]);
    same(zipElapsed([5000, 6000, 7000], [1, 2], 5000), [[0, 1], [1000, 2]], 'values shorter than times');
    same(zipElapsed([5000], [1, 2], 5000), [[0, 1]], 'times shorter than values');
});

test('a REGRESSION: a change over its limit, not one on it, a throughput that fell, and no judging without a limit', () => {
    const { comparisonCrossed, regressionFigures } = loadReportScope();
    const change = { p95: 10.001, errorRate: 2.004, mean: 5, p99: -30, throughput: -20.5 };
    const limits = (all) => ({ p95: all, errorRate: all, mean: all, p99: all, throughput: all });
    same(comparisonCrossed(change, { p95: 10, errorRate: 2, mean: 5, p99: 0, throughput: 20 }), ['p95', 'errorRate', 'throughput']);
    same(comparisonCrossed(change, limits(0)), ['p95', 'errorRate', 'mean', 'throughput'], 'p99 got better');
    same(comparisonCrossed(change, limits(-1)), [], 'every limit off');
    same(comparisonCrossed(change, limits(NaN)), [], 'an emptied field');
    same(comparisonCrossed({ throughput: 40 }, limits(0)), [], 'faster is no regression, and what a row lacks is not judged');
    same(comparisonCrossed(undefined, limits(0)), [], 'a row of one run only');
    const row = { change, crossed: ['p95', 'errorRate', 'throughput'], currThroughput: 0, deltaThroughput: 0 };
    assert.strictEqual(regressionFigures(row), '+2.0 points Error %, +10.0% on the 95% Line, -20.5% Throughput');
});

/* As the Notes tab writes it, from the changes as Java ships them: a P95 from `was` to `is` ms. */
function whatChanged(rows) {
    const scope = loadReportScope();
    const drawn = { whatChangedSection: { style: {} }, whatChangedContent: { innerHTML: '' } };
    scope.document.getElementById = (id) => drawn[id];
    const comparisonDiffs = rows.map(([name, was, is]) => ({
        name, isNew: false, removed: false, regression: false, crossed: [], currP95: is, deltaP95: is - was,
        change: { p95: (is - was) / was * 100, errorRate: 0, mean: 0, p99: 0, throughput: 0 }
    }));
    scope.initWhatChanged({ hasComparison: true, sameTool: true, metadata: {}, comparisonDiffs });
    return drawn.whatChangedContent.innerHTML.split(/<[^>]*>/).join('');   // what a reader sees: the texts between the tags
}

test('What Changed: an improvement is judged and written from the exact change, as a regression is (F-173)', () => {
    assert.strictEqual(whatChanged([['Login', 101, 86]]), 'Improvements (1)Login (-14.9% on the 95% Line)', '-14.851%');
    assert.strictEqual(whatChanged([['Search', 1019, 968]]), 'Improvements (1)Search (-5.0% on the 95% Line)', '-5.005% is better by more than 5%');
    assert.strictEqual(whatChanged([['Order', 100, 95]]), 'No significant changes detected.', '-5% is not');
    assert.strictEqual(whatChanged([['Search', 1019, 968], ['Login', 101, 86], ['Order', 100, 95]]),
        'Improvements (2)Login (-14.9% on the 95% Line), Search (-5.0% on the 95% Line)', 'the best first');
});

test('a CSV figure: fixed decimals when asked, the number as it is otherwise, nothing for no number', () => {
    const { fmtNum } = loadReportScope();
    assert.strictEqual(fmtNum(1.005, 1), '1.0');
    assert.strictEqual(fmtNum(12, 2), '12.00');
    assert.strictEqual(fmtNum(12.345, 0), '12');
    assert.strictEqual(fmtNum(12.345), '12.345');
    assert.strictEqual(fmtNum(0, 2), '0.00');
    for (const none of [null, undefined, NaN, 'x']) assert.strictEqual(fmtNum(none, 2), '');
});

test('an Apdex has three decimals', () => {
    const { formatApdex } = loadReportScope();
    assert.strictEqual(formatApdex(1), '1.000');
    assert.strictEqual(formatApdex(0.8765), '0.876');
});

test('a compared row: both sides as the Samplers table writes them, the error share out of that side\'s own samples', () => {
    const scope = loadReportScope();
    const row = {
        baseSamples: 200, baseErrors: 5, baseMean: 10.4, baseMedian: 9, baseP90: 20.5, baseP95: 30, baseP99: 40, baseMin: 1, baseMax: 50,
        baseThroughput: 2, baseRecvKBs: 1.234,
        currSamples: 400, currErrors: 1, currMean: 11, currMedian: 12, currP90: 13, currP95: 14, currP99: 15, currMin: 2, currMax: 16,
        currThroughput: 0.5, currRecvKBs: 0
    };
    const text = (figures) => Object.values(figures).join(' | ');
    assert.strictEqual(text(scope.comparisonBaseFigures(row)), '200 | 5 | 2.50% | 10 | 9 | 21 | 30 | 40 | 1 | 50 | 2.0/s | 1.23');
    assert.strictEqual(text(scope.comparisonFigures(row)), '400 | 1 | 0.25% | 11 | 12 | 13 | 14 | 15 | 2 | 16 | 30.0/min | 0.00');
    // Rounded once, from the figure as measured (F-173)
    const edge = scope.comparisonFigures({ currSamples: 200, currMean: 100.495, currThroughput: 200 / 10.025, currRecvKBs: 2.125 });
    same([edge.mean, edge.throughput, edge.recv], ['100', '20.0/s', '2.12']);
    const none = { baseSamples: 0, currSamples: 0 };
    assert.deepStrictEqual([scope.comparisonBaseFigures(none), scope.comparisonFigures(none)].map((x) => [x.samples, x.errors, x.errorPct, x.throughput, x.recv]),
        [['0', '0', '0.00%', '—', '—'], ['—', '0', '0.00%', '—', '—']]);
    same(scope.comparisonFigures(Object.assign({ removed: true }, row)), {}, 'this run did not have it');
    same(scope.comparisonBaseFigures(Object.assign({ isNew: true }, row)), {}, 'the baseline did not have it');
});

test('the whole run in the comparison: each side from its own run, and the rows added up only where a run has no whole-run figures', () => {
    const scope = loadReportScope();
    const whole = { totalSamples: 3, totalErrors: 1, min: 1, max: 9, mean: 5.4, median: 5, p90: 8, p95: 8, p99: 9, throughput: 1.5, receivedBytesPerSec: 2048 };
    const text = (figures) => Object.values(figures).join(' | ');
    scope.globalChartData = { samplers: [], overall: Object.assign({}, whole, { totalSamples: 4, totalErrors: 1 }) };
    assert.strictEqual(text(scope.comparisonBaseFigures({ total: true, baselineOverall: whole })), '3 | 1 | 33.33% | 5 | 5 | 8 | 8 | 9 | 1 | 9 | 1.5/s | 2.00');
    assert.strictEqual(text(scope.comparisonFigures({ total: true })), '4 | 1 | 25.00% | 5 | 5 | 8 | 8 | 9 | 1 | 9 | 1.5/s | 2.00');

    const rows = [
        { name: 'a', sampleCount: 100, errorRate: 2, min: 5, max: 7 }, { name: 'b', count: 300, errorCount: 4, min: 3, max: 90 },
        { name: 'child', count: 1000, errorCount: 1000, min: 0, max: 9999 }, { name: 'nothing' }];
    for (const missing of ['totalSamples', 'totalErrors', 'min', 'max']) {
        const overall = Object.assign({}, whole);
        delete overall[missing];
        const f = scope.totalRowFigures({ overall, samplers: rows }, (name) => name === 'child');
        same([f.samples, f.errors, f.min, f.max, f.errorPct], [400, 6, 3, 90, 1.5], 'no ' + missing);
    }
    const nothing = scope.totalRowFigures({}, () => false);
    same([nothing.samples, nothing.errors, nothing.min, nothing.max, nothing.errorPct, nothing.receivedKBs, nothing.sentKBs], [0, 0, 0, 0, 0, null, null]);
});

test('a change beside a figure is signed, in the unit a reader reads, and nothing where nothing changed', () => {
    const { deltaText, pairRateDelta } = loadReportScope();
    for (const [val, suffix, text] of [
        [0, ' ms', ''], [null, ' ms', ''], [undefined, '%', ''],
        [12.4, ' ms', '+12'], [-12.4, ' ms', '-12'], [999, ' ms', '+999'], [1000, ' ms', '+1.0s'], [-1500, ' ms', '-1.5s'], [59940, ' ms', '+59.9s'],
        [60000, ' ms', '+1m0s'], [119600, ' ms', '+2m0s'], [-90000, ' ms', '-1m30s'],
        [3, '', '+3'], [-3, '', '-3'], [2.5, '%', '+2.5%'], [-0.5, '%', '-0.5%']]) {
        assert.strictEqual(deltaText(val, suffix), text, val + suffix);
    }
    // In the unit of the larger of the two rates: a second from 1/s, a minute from 1/min, an hour below that.
    for (const [change, base, curr, text] of [
        [0, 1, 1, '0'], [0.5, 1, 1.5, '+0.5/s'], [-0.5, 1, 0.5, '-0.5/s'], [1 / 60, 0, 1 / 60, '+1.0/min'], [-0.25, 0.75, 0.5, '-15.0/min'],
        [0.01, 0, 0.01, '+36.0/hour'], [-2, 2, null, '-2.0/s'], [2, null, 2, '+2.0/s']]) {
        assert.strictEqual(pairRateDelta(change, base, curr), text, base + ' to ' + curr);
    }
});

test('a change is red where it is worse: up for a time, down for a rate, neither for a count', () => {
    const { inlineDelta } = loadReportScope();
    const colour = (val, invert) => (/class="delta-(\w+)">text</.exec(inlineDelta(val, 'text', invert)) || [])[1];
    same([colour(1), colour(-1)], ['bad', 'good']);
    same([colour(1, true), colour(-1, true)], ['good', 'bad']);
    same([colour(1, 'neutral'), colour(-1, 'neutral')], ['neutral', 'neutral']);
    same([inlineDelta(0, 'text'), inlineDelta(null, 'text')], ['', '']);
});

test('the word of a compared row, and none of a verdict where two tools are compared', () => {
    const scope = loadReportScope();
    const words = () => [{ removed: true }, { isNew: true }, { regression: true }, {}].map((d) => scope.comparisonStatus(d));
    same(words(), ['REMOVED', 'NEW', 'REGRESSION', 'OK']);
    scope.globalChartData = { samplers: [], hasComparison: true, sameTool: false };
    const two = words();
    same(two.slice(2), [null, null], 'nothing is judged');
    assert.ok(two[0] && two[1] && two[0] !== 'REMOVED' && two[1] !== 'NEW' && two[0] !== two[1], two.join());
});

test('the breakdown of a response: connect, then latency without it, then the rest, each sampler by its samples of that second', () => {
    const { connectLatencyBreakdown } = loadReportScope();
    const split = (perSampler, names, n) => {
        const r = connectLatencyBreakdown(perSampler, names, n);
        const at = (l) => l.map((v) => (v === null ? null : Number(v.toFixed(6))));
        return [r.hasData, at(r.connect), at(r.latency), at(r.processing), r.connectWeights, r.latencyWeights, r.processingWeights];
    };
    // Second 1: 1 sample of a and 3 of b. Second 2: a clock that gives a latency under the connect, or an elapsed under the latency, counts
    // as nothing left, never as less than nothing; b recorded no connect and no count. Second 3: a response time alone has no parts.
    const two = {
        a: { connectTime: [10, 4, null], latency: [30, 2, null], responseTime: [100, 50, 70], samples: [1, 2, 5] },
        b: { connectTime: [20, null, null], latency: [60, 10, null], elapsed: [80, 5, null], samples: [3, null, null] }
    };
    same(split(two, ['a', 'b', 'not drawn'], 3), [true,
        [17.5, 4, null], [35, 3.333333, null], [32.5, 32, null],
        [4, 2, 0], [4, 3, 0], [4, 3, 0]]);
    same(split(two, ['b'], 1), [true, [20], [40], [20], [3], [3], [3]], 'a sampler that is hidden is left out');
    // A file without one of the columns, and a second with no samples counted.
    same(split({ a: { connectTime: [7], responseTime: [9], samples: [0] } }, ['a'], 1), [true, [7], [null], [null], [1], [0], [0]]);
    same(split({ a: { latency: [7], responseTime: [9] } }, ['a'], 1), [true, [null], [7], [2], [0], [1], [1]]);
    same(split({ a: { latency: [0], connectTime: [0] } }, ['a'], 1), [true, [0], [0], [null], [1], [1], [0]]);
    for (const nothing of [{}, { a: { responseTime: [9] } }, { a: { connectTime: [null], latency: [null], responseTime: [9] } }]) {
        same(split(nothing, ['a'], 1), [false, [null], [null], [null], [0], [0], [0]]);
    }
});

/** The page of a run whose first and last points are at these moments, its report built in this zone. */
const during = (from, to, zone) => {
    const scope = loadReportScope();
    scope.globalChartData = { timestamps: from === to ? [Date.parse(from)] : [Date.parse(from), Date.parse(to)], reportTimeZone: zone || 'UTC' };
    return scope;
};

test('a clock label carries the date when the run crosses midnight in the zone of the report, and only then', () => {
    const at = (scope, moment) => scope.formatClock(Date.parse(moment), 20000);
    assert.strictEqual(at(during('2026-01-31T23:59:50Z', '2026-02-01T00:00:10Z'), '2026-02-01T00:00:10Z'), '02/01 00:00:10');
    assert.strictEqual(at(during('2026-01-31T23:59:50Z', '2026-02-01T00:00:10Z'), '2026-01-31T23:59:50Z'), '01/31 23:59:50');
    assert.strictEqual(at(during('2026-01-31T00:00:00Z', '2026-01-31T23:59:59Z'), '2026-01-31T23:59:59Z'), '23:59:59');
    // New York is five hours behind in winter: its midnight is 05:00 UTC, and UTC's is an evening like any other there.
    assert.strictEqual(at(during('2026-02-01T04:59:50Z', '2026-02-01T05:00:10Z', 'America/New_York'), '2026-02-01T05:00:10Z'), '02/01 00:00:10');
    assert.strictEqual(at(during('2026-01-31T23:59:50Z', '2026-02-01T00:00:10Z', 'America/New_York'), '2026-02-01T00:00:10Z'), '19:00:10');
    assert.strictEqual(at(during('2026-02-01T00:00:10Z', '2026-02-01T00:00:10Z'), '2026-02-01T00:00:10Z'), '00:00:10', 'one point crosses nothing');
    const day = during('2026-01-31T10:00:00Z', '2026-01-31T10:05:00Z');
    assert.strictEqual(day.formatClock(Date.parse('2026-01-31T10:01:02Z'), 119999), '10:01:02');
    assert.strictEqual(day.formatClock(Date.parse('2026-01-31T10:01:02Z'), 120000), '10:01', 'no seconds from two minutes in view');
});

test('a small chart counts seconds up to two minutes, minutes up to two hours, and shows the clock above', () => {
    const label = (length, after) => {
        const start = Date.parse('2026-01-31T10:00:00Z');
        return during('2026-01-31T10:00:00Z', new Date(start + length).toISOString()).formatMiniTimeAxis(start + after);
    };
    assert.deepStrictEqual([0, 400, 59600, 120000].map((ms) => label(120000, ms)), ['0s', '0s', '60s', '120s']);
    assert.strictEqual(label(120000, -5000), '0s', 'before the start is the start');
    assert.deepStrictEqual([0, 59600, 119600, 605000].map((ms) => label(121000, ms)), ['0:00', '1:00', '2:00', '10:05']);
    assert.strictEqual(label(7200000, 7200000), '120:00');
    assert.strictEqual(label(7201000, 3600000), '11:00');
    assert.strictEqual(during('2026-01-31T10:00:00Z', '2026-01-31T10:00:00Z').formatMiniTimeAxis(Date.parse('2026-01-31T10:00:07Z')), '10:00:07', 'one point has no length to count in');
});

test('a server chart in elapsed time counts from the start of the run, over the span of its own axis', () => {
    const scope = during('2026-01-31T10:00:00Z', '2026-01-31T12:00:00Z');
    const after = (span, ms) => scope.timeAxisFormatterOver(span)(Date.parse('2026-01-31T10:00:00Z') + ms);
    assert.strictEqual(after(60000, 65000), '10:01:05');
    scope.timeDisplayMode = 'timer';
    assert.deepStrictEqual([after(60000, 65000), after(3600000, 65000), after(3600000, 3660000)], ['1:05', '1m', '1:01']);
});

test('a rate is per second, per minute under one a second and per hour under one a minute, as JMeter writes it', () => {
    const { formatRate } = loadReportScope();
    const minute = 1 / 60, hour = minute / 60;
    for (const [perSecond, text] of [[34.2, '34.2/s'], [1, '1.0/s'], [0.999, '59.9/min'], [20.7 * minute, '20.7/min'], [minute, '1.0/min'],
        [43 * hour, '43.0/hour'], [59.94 * hour, '59.9/hour'], [hour, '1.0/hour'], [0.36 * hour, '.4/hour'], [0, '.0/hour']]) {
        assert.strictEqual(formatRate(perSecond), text, perSecond + ' a second');
    }
});

test('a figure of the Samplers table is written as java.text.DecimalFormat writes it', () => {
    // Every text is what DecimalFormat itself wrote on JDK 21 (patterns "#0", "#0.0", "#0.00", "#0.000" and "#.0", Locale.US):
    // half goes to the even digit, and a half is only a half when the double is exactly one (2.675 and 1.005 lie below it).
    const { decimalFormat } = loadReportJs().javaText;
    const texts = (decimals, pairs, leadingZero) => {
        for (const [value, text] of pairs) assert.strictEqual(decimalFormat(value, decimals, leadingZero), text, value + ' at ' + decimals);
    };
    texts(0, [[0, '0'], [0.5, '0'], [1.5, '2'], [2.5, '2'], [3.5, '4'], [-1.5, '-2'], [-2.5, '-2'], [2.675, '3'], [0.95, '1'], [99.5, '100'],
        [1234.5678, '1235'], [1e20, '100000000000000000000'], [-12.345, '-12']]);
    texts(1, [[0, '0.0'], [0.5, '0.5'], [0.125, '0.1'], [0.375, '0.4'], [0.05, '0.1'], [0.15, '0.1'], [0.25, '0.2'], [0.95, '0.9'], [9.95, '9.9'],
        [9.995, '10.0'], [99.5, '99.5'], [-12.345, '-12.3'], [0.04, '0.0']]);
    texts(2, [[0, '0.00'], [0.125, '0.12'], [0.375, '0.38'], [0.135, '0.14'], [2.675, '2.67'], [1.005, '1.00'], [0.995, '0.99'], [9.995, '9.99'],
        [1234.5678, '1234.57'], [-12.345, '-12.35'], [0.04, '0.04']]);
    texts(3, [[0.0949, '0.095'], [0.0010000001, '0.001'], [-0.001, '-0.001'], [1234.5678, '1234.568'], [1.005, '1.005']]);
    // JMeter's rate column drops the zero before the point, and no other digit.
    texts(1, [[0, '.0'], [0.5, '.5'], [0.95, '.9'], [1.5, '1.5'], [9.995, '10.0'], [-12.345, '-12.3']], false);
    for (const decimals of [0, 2]) {
        texts(decimals, [[NaN, 'NaN'], [Infinity, '\u221E'], [-Infinity, '-\u221E']]);
    }
    // The one difference, on purpose: a negative that rounds to nothing has no sign here ("-0.00" there). No figure of the table is negative.
    texts(2, [[-0.001, '0.00'], [-0, '0.00']]);
});

// ---------------------------------------------------------------------------

let failed = 0;
for (const t of tests) {
    try {
        t.fn();
        console.log('  ok   ' + t.name);
    } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name);
        console.log('       ' + (e && e.message ? e.message.split('\n')[0] : e));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
if (failed) process.exit(1);
