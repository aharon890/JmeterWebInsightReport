/**
 * The page's small number functions that only a browser test ran: bytes, elapsed time on an axis, the response time axis'
 * unit, the largest value of a chart, the elapsed pairs of the Compare charts, the change in percent behind a REGRESSION,
 * the Top 5 CSV's figures, a seeded floor. Mutation testing (test-plans/scripts/mutation-test.mjs) found that a change of
 * any of them went unnoticed here. Expected values: the definitions (1 KB is 1,024 bytes, a minute 60 seconds) and hand
 * arithmetic, on both sides of every limit.
 */
'use strict';

const assert = require('assert');
const { loadReportScope } = require('./harness');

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

test('the change in percent behind a REGRESSION is of the baseline', () => {
    const { comparisonPctIncrease } = loadReportScope();
    assert.strictEqual(comparisonPctIncrease(150, 50), 50);
    assert.strictEqual(comparisonPctIncrease(50, -50), -50);
    assert.strictEqual(comparisonPctIncrease(100, 0), 0);
    assert.strictEqual(comparisonPctIncrease(5, 5), 100, 'from nothing to something');
    assert.strictEqual(comparisonPctIncrease(0, 0), 0);
    assert.strictEqual(comparisonPctIncrease(null, 5), null);
    assert.strictEqual(comparisonPctIncrease(5, null), null);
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
