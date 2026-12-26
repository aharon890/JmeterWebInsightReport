/**
 * The edges of the page's server judge that no other test held: each case here was a change of the code that every test let
 * pass (mutation testing, test-plans/scripts/mutation-test.mjs page --scope server-judge). Payloads are a few points long,
 * and every expected value is worked out by hand from the documented rules (ServerKpiEvaluator, Coverage and
 * RuleResult.worstJudged state them). server-parity-vectors.json stays the definition; this file adds what a shared payload of
 * 15-second points cannot show: a point on the window's edge, a payload with no window, a coverage exactly on its floor.
 */
'use strict';

const assert = require('assert');
const { loadReportJs, loadReportPage, loadCatalogue } = require('./harness');

const SK = loadReportJs().serverKpis;
const tests = [];
const test = (name, fn) => tests.push({ name, fn });
/* What the page's own context made is of another realm: compared by its text. */
const same = (actual, expected, what) => assert.strictEqual(JSON.stringify(actual), JSON.stringify(expected), what);

/** Points of [second, value] pairs. */
const at = (...pairs) => pairs.map(([s, v]) => [s * 1000, v]);
/** One value at each of these seconds. */
const each = (value, ...seconds) => seconds.map((s) => [s * 1000, value]);

/** The payload of one series "q": `o.instances` is a list of point lists, `o.source` and `o.series` are laid over the record. */
function payload(o) {
    return {
        window: o.window === undefined ? { start: 0, end: 60000 } : o.window,
        sources: [Object.assign({ id: 'metrics', type: 'prometheus', status: 'OK', stepMillis: 1000, stepFrom: 'given' }, o.source)],
        series: [Object.assign({
            source: 'metrics', component: 'c', query: 'q', resolvedQuery: 'q', status: 'OK', coverage: 1,
            instances: (o.instances || []).map((points, i) => ({ labels: { instance: 'i-' + i }, points }))
        }, o.series)]
    };
}

/** One assert over it, through the page's own parser: `o.kpi` is laid over {max of q, fail above 1000}. */
function kpi(json) {
    return SK.kpisFromDocument({
        components: { c: { type: 'custom' } },
        asserts: [Object.assign({ id: 'k', component: 'c', query: 'q', reduce: { kind: 'max' }, fail: { gt: 1000 } }, json)]
    })[0];
}

function judge(o) {
    const config = SK.configFromDocument({ collection: o.collection || {} });
    if (o.minimumPoints !== undefined) config.minimumPoints = o.minimumPoints;
    return SK.evaluate([kpi(o.kpi)], config, payload(o), o.run || { samplers: [], overall: {} })[0];
}

/** Why an assert is refused, in the page's words; fails when it is judged. */
function refusal(json, instances) {
    const r = judge({ kpi: json, instances: instances || [each(1, 0, 1, 2)] });
    assert.strictEqual(r.notJudged, 'INVALID_RULE', JSON.stringify(json) + ' was judged ' + r.status);
    return r.notJudgedDetail;
}

const over = (kind, tolerance) => ({ reduce: { kind, over: tolerance } });

test('an average over its limit by the fifteenth digit fails, and by the sixteenth it does not', () => {
    // 0.300000000000001 and 0.3000000000000001 against 0.3: the first is a difference, the second is the noise of a sum.
    for (const [second, status] of [[0.300000000000002, 'FAIL'], [0.3000000000000002, 'PASS']]) {
        assert.strictEqual(judge({ kpi: { reduce: { kind: 'avg' }, fail: { gt: 0.3 } }, instances: [at([0, 0.3], [1, second])] }).status, status);
        assert.strictEqual(judge({ kpi: { across: 'avg', fail: { gt: 0.3 } }, instances: [at([0, 0.3]), at([0, second])] }).status, status, 'of two instances');
    }
});

/* ---- which points are judged ------------------------------------------------------------------ */

test('a point on either edge of the window is judged and one outside is not', () => {
    const window = { start: 2000, end: 7000 };
    const wide = at([1, 900], [2, 5], [4, 7], [7, 9], [8, 900]);
    const r = judge({ window, instances: [wide] });
    assert.strictEqual(r.actual, 9);
    assert.strictEqual(r.pointsJudged, 3);
    assert.strictEqual(judge({ window, instances: [wide], kpi: { reduce: { kind: 'min' }, fail: { lt: 1 } } }).actual, 5);
    // An instance counts when it has a point in the judged time, its edges included.
    assert.strictEqual(judge({ window, instances: [wide, each(1, 2), each(1, 7), each(1, 1), each(1, 8)] }).instances, 3);
});

test('points are read in the order of their time, whatever order the payload has', () => {
    const shuffled = at([4, 40], [1, 10], [3, 30], [0, 1], [2, 20]);
    assert.strictEqual(judge({ instances: [shuffled], kpi: { reduce: { kind: 'last' } } }).actual, 40);
    assert.strictEqual(judge({ instances: [shuffled], kpi: over('max', { sustainedFor: '2s' }) }).actual, 20, 'the best 2 s hold 20, 30, 40');
});

test('a payload that names no window is judged over all its points', () => {
    const instances = [each(1, 0, 1, 2).concat(at([3, 1200]))];
    for (const window of [null, {}, { start: null, end: 1000 }, { end: 1000 }]) {
        const r = judge({ window, instances });
        assert.strictEqual(r.status, 'FAIL', JSON.stringify(window));
        assert.strictEqual(r.actual, 1200);
        same([r.figures.points, r.figures.expected, r.coverage], [4, 4, 1], JSON.stringify(window));
    }
});

test('the ramp-up is left out only where it ends after the window began', () => {
    const instances = [at([0, 900], [1, 800], [2, 3], [3, 2], [4, 1])];
    const actual = (rampUpEnd, collection) => judge({ window: { start: 1000, end: 4000, rampUpEnd }, instances, collection }).actual;
    assert.strictEqual(actual(2000), 3);
    assert.strictEqual(actual(1000), 800);
    assert.strictEqual(actual(0), 800, 'a ramp-up that ended before the window never widens it');
    assert.strictEqual(actual(null), 800);
    assert.strictEqual(actual(undefined), 800);
    assert.strictEqual(actual(2000, { excludeRampUp: false }), 800);
});

test('the page reads excludeRampUp as the next run would read the file', () => {
    const read = (doc) => loadReportPage(Object.assign({ runId: 'r', samplers: [], overall: {} }, doc)).serverKpis._state.excludeRampUp;
    const block = (collection) => ({ annotationsDocument: { serverMetrics: { components: {}, asserts: [], collection } } });
    for (const doc of [{}, { annotationsDocument: null }, { annotationsDocument: {} }, { annotationsDocument: { serverMetrics: null } },
        block(undefined), block(null), block({}), block({ excludeRampUp: null }), block({ excludeRampUp: true }),
        block({ excludeRampUp: 'true' }), block({ excludeRampUp: 1 })]) {
        assert.strictEqual(read(doc), true, JSON.stringify(doc));
    }
    for (const off of [false, 0, 'false', 'FALSE', 'False']) assert.strictEqual(read(block({ excludeRampUp: off })), false, String(off));
});

/* ---- the number ------------------------------------------------------------------------------- */

test('no point is no level, two points are a slope, and ranking leaves the series as it was', () => {
    assert.ok(Object.is(SK._withinBudget([], 0.05, true), NaN));
    const values = [3, 1, 2];
    assert.strictEqual(SK._withinBudget(values, 0, true), 3);
    same(values, [3, 1, 2]);
    assert.ok(Object.is(SK._slopePerMinute(at([0, 5])), NaN), 'one point');
    assert.ok(Object.is(SK._slopePerMinute(at([0, 5], [0, 7])), NaN), 'two values at one moment');
    assert.ok(Math.abs(SK._slopePerMinute(at([0, 5], [1, 7])) - 120) < 1e-9, '2 a second');
});

test('a breach budget is spent only when more than that share of the points is in breach', () => {
    const cases = require('../../jmeter-report-core/src/test/resources/servermetrics/server-parity-vectors.json').budgetCases;
    assert.ok(cases.length >= 24, 'the budget cases are gone');
    const wrong = [];
    for (const [count, inBreach, breachBudget, breached] of cases) {
        for (const kind of ['max', 'min']) {
            const values = Array.from({ length: count }, (_, i) => ((i < inBreach) === (kind === 'max') ? 95 : 10));
            const status = judge({
                window: { start: 0, end: (count - 1) * 1000 },
                instances: [values.map((v, i) => [i * 1000, v])],
                kpi: Object.assign(over(kind, { breachBudget }), { fail: kind === 'max' ? { gt: 50 } : { lt: 50 } })
            }).status;
            if (status !== (breached ? 'FAIL' : 'PASS')) wrong.push([count, inBreach, breachBudget, kind, status].join(' '));
        }
    }
    same(wrong, []);
});

/* What StatCalculatorLong.getPercentPoint, the class of JMeter's Aggregate Report, answers for the same numbers. */
const percentile = (kind, values) => judge({
    window: { start: 0, end: (values.length - 1) * 1000 },
    instances: [values.map((v, i) => [i * 1000, v])], kpi: { reduce: { kind } }
}).actual;

test("a percentile is the value JMeter's Aggregate Report takes", () => {
    const readings = [95, 95];
    for (let v = 10; v < 39; v++) readings.push(v);
    assert.strictEqual(percentile('p50', readings), 25);
    assert.strictEqual(percentile('p90', readings), 37);
    assert.strictEqual(percentile('p95', readings), 38, 'round(29.45) is the 29th of 31, not the 30th');
    assert.strictEqual(percentile('p99', readings), 95);
    assert.strictEqual(percentile('p90', [1, 2, 3, 4, 5]), 4, '0.9f is a hair under 0.9, so 4.5 rounds down');
    assert.strictEqual(percentile('p0.1', [1, 2, 3, 4, 5]), 1, 'never below the smallest');
});

test('one peak in every 1,000 points is what p99.9 leaves out, at exactly 1,000 points too', () => {
    const withPeaks = (n, peaks) => Array.from({ length: n }, (_, i) => (i < peaks ? 95 : 10 + i % 30));
    assert.strictEqual(percentile('p99.9', withPeaks(999, 2)), 95);
    for (const k of [1, 2, 3]) {
        assert.strictEqual(percentile('p99.9', withPeaks(k * 1000, k)), 39, k + ',000 points');
        assert.strictEqual(percentile('p99.9', withPeaks(k * 1000 + 1, k)), 39, k + ',001 points');
        assert.strictEqual(percentile('p99.9', withPeaks(k * 1000, k + 1)), 95, 'one peak more');
    }
});

test('a breach budget sets aside that share of the worst points in either direction', () => {
    const instances = [[1, 2, 3, 4, 5, 6, 7, 8, 9, 10].map((v, i) => [i * 1000, v])];
    // 30 % of 10 points may be worse: three are set aside, so the 4th largest for a maximum, the 4th smallest for a minimum.
    assert.strictEqual(judge({ instances, kpi: over('max', { breachBudget: 0.3 }) }).actual, 7);
    assert.strictEqual(judge({ instances, kpi: over('min', { breachBudget: 0.3 }) }).actual, 4);
    assert.strictEqual(judge({ instances, kpi: over('max', { breachBudget: 0 }) }).actual, 10);
    assert.strictEqual(judge({ instances, kpi: over('max', { breachBudget: 1 }) }).actual, 1);
    assert.strictEqual(judge({ instances, kpi: over('min', { breachBudget: 1 }) }).actual, 10);
});

/* ---- a level held for a time ------------------------------------------------------------------- */

test('a held level is judged when the collection names no step', () => {
    for (const stepMillis of [0, undefined, null]) {
        const r = judge({ instances: [each(5, 0, 1, 2, 3)], source: { stepMillis, stepFrom: 'measured' }, kpi: over('max', { sustainedFor: '2s' }) });
        assert.strictEqual(r.notJudgedDetail, null, String(stepMillis));
        assert.strictEqual(r.actual, 5);
    }
});

test('a time no window can span is refused with the spacing the data has: the most common gap, the shorter of two', () => {
    const said = (...seconds) => refusal(over('max', { sustainedFor: '5s' }), [each(1, ...seconds)]);
    const sentence = (spacing) => 'reduce.over sustainedFor 5s is not a whole number of the data\'s measured ' + spacing
        + ' spacing (collected at --step 1s), so no window can ever span it - use a multiple of ' + spacing
        + ', or export the data at the --step it is collected with';
    assert.strictEqual(said(0, 3, 6, 9, 13, 17), sentence('3s'), '3 s three times, 4 s twice');
    assert.strictEqual(said(0, 4, 8, 12, 15, 18), sentence('4s'), '4 s three times, 3 s twice');
    assert.strictEqual(said(0, 3, 6, 10, 14), sentence('3s'), 'twice each');
    assert.strictEqual(said(0, 0, 0, 0, 3, 6, 10), sentence('3s'), 'a repeated time is no gap');
});

test('a time the spacing could hold, but these points do not, is no value and not a mistake in the file', () => {
    const none = (tolerance, seconds) => {
        const r = judge({ instances: [each(1, ...seconds)], kpi: over('max', { sustainedFor: tolerance }) });
        assert.strictEqual(r.notJudged, 'NO_VALUE', tolerance + ' over ' + seconds + ': ' + r.notJudgedDetail);
        assert.ok(isNaN(r.actual));
        assert.strictEqual(r.pointsJudged, seconds.length);
    };
    none('60s', [0, 1, 2, 3]);      // the data's own step, a run too short
    none('60s', [0, 2, 4, 6]);      // a whole number of the data's 2 s
    none('3s', [0, 4, 8, 12]);      // less than one gap
    none('2s', [30]);               // one point has no gap
});

/* ---- what a verdict stands on ------------------------------------------------------------------ */

test('a series\' own spacing: the most common gap, when it repeats and is at least half of all gaps', () => {
    assert.strictEqual(SK._readableSpacing([[0, 1000, 2000, 4000, 6000]]), 1000, 'twice each: the shorter, exactly half');
    assert.strictEqual(SK._readableSpacing([[0, 1000, 2000, 3000, 5000, 7000]]), 1000, 'three against two');
    assert.strictEqual(SK._readableSpacing([[0, 2000, 4000, 6000, 7000, 8000]]), 2000);
    assert.strictEqual(SK._readableSpacing([[0, 0, 0, 0, 1000, 2000]]), 1000, 'a repeated time is no gap');
    assert.strictEqual(SK._readableSpacing([[0, 1000], [500, 1500]]), 1000, 'pooled, and never a gap between two instances');
    assert.strictEqual(SK._readableSpacing([[0, 1000]]), 0, 'one gap says nothing');
    assert.strictEqual(SK._readableSpacing([[0, 1000, 2000, 5000, 9000, 14000]]), 0, 'two of five');
    assert.strictEqual(SK._readableSpacing([]), 0);
});

test('a payload that does not say where its step came from is counted on that step', () => {
    const spacing = (source) => judge({ instances: [each(1, 0, 1, 2, 3, 4)], source }).figures.spacingMillis;
    for (const stepFrom of [undefined, null, 'given']) assert.strictEqual(spacing({ stepMillis: 2000, stepFrom }), 2000, String(stepFrom));
    for (const stepFrom of ['asked', 'measured', 'assumed']) assert.strictEqual(spacing({ stepMillis: 2000, stepFrom }), 1000, stepFrom);
});

test('the spacing is read from the judged time alone, its edges included, in the order of time', () => {
    const before = [0, 0.5, 1, 1.5], after = [6.5, 7, 7.5, 8];
    for (const seconds of [[...before, 2, 4, 6], [2, 4, 6, ...after], [6, ...after, 2, ...before, 4]]) {
        const f = judge({ window: { start: 2000, end: 6000 }, instances: [each(1, ...seconds)], source: { stepFrom: 'measured' } }).figures;
        same([f.spacingMillis, f.points, f.expected], [2000, 3, 3], String(seconds));
    }
});

test('points, points expected and the longest hole, counted by hand', () => {
    const figures = (from, to, spacing, ...instances) => {
        const f = SK._dataFigures(instances.map((seconds) => ({ points: each(1, ...seconds) })), from, to, spacing);
        return [f.points, f.expected, f.firstPoint, f.lastPoint, f.gapFrom, f.gapTo];
    };
    const all = [-Infinity, Infinity];
    same(figures(...all, 1000, [0, 1, 2, 5]), [4, 6, 0, 5000, 2000, 5000]);
    same(figures(...all, 1000, [5, 0, 2, 1]), [4, 6, 0, 5000, 2000, 5000], 'in any order');
    same(figures(...all, 1000, [0, 1], [5, 1, 2]), [4, 6, 0, 5000, 2000, 5000], 'over all instances, a shared time once');
    same(figures(...all, 1000, [0, 1, 3]), [3, 4, 0, 3000, null, null], 'one point missing is not a hole');
    same(figures(...all, 1000, [0, 1, 1.2, 5]), [3, 6, 0, 5000, 1200, 5000], 'a hole starts at the last point before it');
    same(figures(0, 5000, 1000, [3, 4, 5]), [3, 6, 3000, 5000, 0, 3000], 'nothing at the start');
    same(figures(2000, 5000, 1000, [3, 4, 5]), [3, 4, 3000, 5000, null, null], 'one missing at the start');
    same(figures(0, 5000, 1000, [0, 1, 2]), [3, 6, 0, 2000, 2000, 5000], 'nothing at the end');
    same(figures(0, 3000, 1000, [0, 1, 2]), [3, 4, 0, 2000, null, null], 'one missing at the end');
    same(figures(0, 9000, 1000, [2, 3, 6, 7]), [4, 10, 2000, 7000, 0, 2000], 'two missing at the start, the middle and the end: the first');
    same(figures(0, 9000, 1000, [3, 7]), [2, 10, 3000, 7000, 0, 3000], 'three and three: the first');
    same(figures(0, 9000, 1000, [2, 6]), [2, 10, 2000, 6000, 2000, 6000], 'the longer one, wherever it is');
    same(figures(...all, 0, [0, 1, 2], [1, 2, 3]), [4, -1, 0, 3000, null, null], 'no spacing: the points, and nothing expected');
    same(figures(0, 1000, 1000, [5]), [0, -1, null, null, null, null], 'no point in the judged time');
});

test('a coverage exactly on the floor is judged, and one point below it is not', () => {
    const window = { start: 0, end: 3000 };
    const on = judge({ window, instances: [each(1, 0, 1, 3)], collection: { coverageFloor: 0.75 } });
    same([on.status, on.coverage], ['PASS', 0.75]);
    const under = judge({ window, instances: [each(1, 0, 1)], collection: { coverageFloor: 0.75 } });
    same([under.notJudged, under.coverage, under.actual], ['LOW_COVERAGE', 0.5, 1]);
});

test('a floor of 0 asks for nothing: no point is no value, and not a coverage below 0 %', () => {
    const r = judge({ window: { start: 0, end: 3000 }, instances: [each(1, 9)], collection: { coverageFloor: 0 } });
    assert.strictEqual(r.notJudged, 'NO_VALUE');
});

test('one point whose spacing cannot be read is one point, two are points', () => {
    const said = (...seconds) => judge({ instances: [each(1, ...seconds)], source: { stepFrom: 'measured' }, collection: { coverageFloor: 0.5 } })
        .notJudgedDetail;
    assert.ok(said(1).startsWith('the spacing of the 1 point in the judged time could not be read'), said(1));
    assert.ok(said(1, 2).startsWith('the spacing of the 2 points in the judged time could not be read'), said(1, 2));
});

/* ---- a result that is not judged ---------------------------------------------------------------- */

test('a not-judged row says the number it measured only where a window of its tolerance exists', () => {
    // 5 of 11 points: under the floor. The level held is 7, or 9 where only the points themselves count.
    const instances = [at([0, 9], [1, 7], [2, 7], [2.5, 7], [3, 7], [10, 1])];
    const measured = (tolerance, source) => {
        const r = judge({ window: { start: 0, end: 10000 }, instances, source, kpi: over('max', tolerance), collection: { coverageFloor: 0.9 } });
        assert.strictEqual(r.notJudged, 'LOW_COVERAGE', r.notJudgedDetail);
        return isNaN(r.actual) ? null : r.actual;
    };
    assert.strictEqual(measured({}), 9);
    assert.strictEqual(measured({ sustainedFor: '2s' }), 7);
    for (const sustainedFor of ['1s', '500ms']) assert.strictEqual(measured({ sustainedFor }), 9, 'within one step a level is a point');
    assert.strictEqual(measured({ sustainedFor: '2500ms' }), null, 'two and a half steps: refused were the coverage enough');
    assert.strictEqual(measured({ breachBudget: 0.5 }), 7);
    assert.strictEqual(measured({ sustainedFor: '2500ms' }, { stepMillis: 0 }), 7, 'no step to be a whole number of');
});

test('a metric collected under another query is not blamed on the file', () => {
    /* ServerJudgeEdgesTest holds the build to the same words. */
    const config = SK.configFromDocument({ collection: {} });
    const asked = SK.kpisFromDocument({ components: { c: { type: 'postgres' } },
        asserts: [{ component: 'c', metric: 'deadlocks', fail: { gt: 0 } }] })[0];
    const why = (metric, component) => SK.evaluate([asked], config,
        payload({ instances: [each(1, 0, 1)], series: { metric, component } }), { samplers: [], overall: {} })[0].notJudgedDetail;
    const start = 'no series was collected for query ' + asked.query + ' - ';
    const undeclared = start + 'the payload was collected against a file that did not declare this server assert; re-run wir-collect';
    assert.strictEqual(why('deadlocks', 'c'), start + 'the payload has deadlocks under another query, asked by another'
        + ' version of the report or for another match; re-run wir-collect');
    assert.strictEqual(why('commits', 'c'), undeclared);
    assert.strictEqual(why('deadlocks', 'other'), undeclared);
    assert.strictEqual(why(undefined, 'c'), undeclared);
});

test('a series the collector could not deliver keeps the coverage it reported, and none is not counted', () => {
    const covered = (series) => judge({ series });
    let r = covered({ status: 'FAILED', error: 'timed out', coverage: 0.25 });
    same([r.notJudged, r.notJudgedDetail, r.coverage, r.instances], ['SOURCE_FAILED', 'timed out', 0.25, 0]);
    r = covered({ status: 'EMPTY', coverage: 0 });
    same([r.notJudged, r.coverage], ['NO_MATCH', 0]);
    for (const coverage of [null, undefined]) assert.ok(Object.is(covered({ status: 'EMPTY', coverage }).coverage, NaN));
    for (const status of [null, undefined]) {
        r = covered({ status });
        same([r.notJudged, r.notJudgedDetail], ['INVALID_RULE', 'no series was collected for this server assert - re-run wir-collect']);
    }
    r = covered({ status: 'EMPTY', instances: undefined });
    same([r.notJudged, r.instances], ['NO_MATCH', 0], 'a record with no list of instances');
});

test('a refused assert carries no number, no coverage and no points', () => {
    const r = judge({ kpi: { enabled: false }, instances: [each(1, 0)] });
    same([r.id, r.status, r.notJudged, r.notJudgedDetail, r.instances, r.pointsJudged, r.breached, r.figures, r.decidedBy],
        ['k', 'NOT_JUDGED', 'DISABLED', 'was parked with enabled: false', 0, null, null, null, null]);
    assert.ok(Object.is(r.actual, NaN) && Object.is(r.coverage, NaN));
});

test('a band of at most is not breached above it', () => {
    const lte = (value) => judge({ instances: [each(value, 0, 1)], kpi: { fail: { lte: 5 } } }).status;
    same([lte(4), lte(5), lte(5.001)], ['FAIL', 'FAIL', 'PASS']);
});

/* ---- the load an assert needs -------------------------------------------------------------------- */

const run = (...throughputs) => ({
    overall: { totalSamples: 10, throughput: 10 },
    samplers: throughputs.map((throughput, i) => ({ name: 'GET /' + 'abc'[i], count: 10, errorCount: 0, throughput }))
});

test('the load quoted is the worst one by the band it missed', () => {
    const said = (band, ...throughputs) => judge({ instances: [each(1, 0)], run: run(...throughputs),
        kpi: { requiresLoad: Object.assign({ target: { samplers: ['GET /a', 'GET /b', 'GET /c'] } }, band) } }).notJudgedDetail;
    assert.strictEqual(said({ gte: 5 }, 4, 2, 9), 'requiresLoad not met: throughput 2/s on GET /b, where it asks for ≥ 5 /s');
    assert.strictEqual(said({ gte: 5 }, 2, 4, 2), 'requiresLoad not met: throughput 2/s on GET /a, where it asks for ≥ 5 /s', 'the first of two');
    assert.strictEqual(said({ gte: 5 }, 9, 9, 9), null);
});

test('the worst match: the highest severity, then the furthest past its own band, then the earliest', () => {
    const m = (status, actual) => ({ status, actual, sampler: status + ' ' + actual });
    const worst = (bands, ...matches) => { const w = SK._worstJudged(Object.assign({ results: matches }, bands)); return w && w.sampler; };
    const up = { fail: { op: 'gt', value: 100 } }, down = { fail: { op: 'lt', value: 10 } };
    const corridor = { warn: { op: 'lt', value: 10 }, fail: { op: 'gt', value: 100 } };
    assert.strictEqual(worst(up, m('PASS', 99), m('FAIL', 101), m('WARN', 500)), 'FAIL 101');
    assert.strictEqual(worst(up, m('FAIL', 101), m('FAIL', 300), m('FAIL', 200)), 'FAIL 300');
    assert.strictEqual(worst({ fail: { op: 'gte', value: 100 } }, m('FAIL', 101), m('FAIL', 300), m('FAIL', 200)), 'FAIL 300');
    assert.strictEqual(worst(down, m('FAIL', 5), m('FAIL', 1), m('FAIL', 3)), 'FAIL 1');
    assert.strictEqual(worst({ fail: { op: 'lte', value: 10 } }, m('FAIL', 5), m('FAIL', 1), m('FAIL', 3)), 'FAIL 1');
    assert.strictEqual(worst(corridor, m('WARN', 8), m('WARN', 2), m('PASS', 50)), 'WARN 2', 'a WARN by the warn band');
    assert.strictEqual(worst(corridor, m('PASS', 50), m('PASS', 90)), 'PASS 90', 'a PASS by the fail band');
    assert.strictEqual(worst({ warn: { op: 'lt', value: 10 } }, m('PASS', 50), m('PASS', 20)), 'PASS 20', 'or by the only one there is');
    assert.strictEqual(worst({}, m('PASS', 1), m('PASS', 2)), 'PASS 2', 'upward with no band');
    for (const none of [NaN, null, undefined]) {
        assert.strictEqual(worst(up, { status: 'PASS', actual: none, sampler: 'none' }, m('PASS', 1)), 'PASS 1', 'a measured value beats ' + none);
        assert.strictEqual(worst(up, m('PASS', 1), { status: 'PASS', actual: none, sampler: 'none' }), 'PASS 1');
        assert.strictEqual(worst(down, m('PASS', 11), { status: 'PASS', actual: none, sampler: 'none' }), 'PASS 11');
        assert.strictEqual(worst(down, { status: 'PASS', actual: none, sampler: 'none' }, m('PASS', 11)), 'PASS 11');
    }
    const first = { status: 'FAIL', actual: 7, sampler: 'first' }, second = { status: 'FAIL', actual: 7, sampler: 'second' };
    assert.strictEqual(worst(up, first, second), 'first');
    assert.strictEqual(worst(down, first, second), 'first');
    assert.strictEqual(worst(up, { status: 'NOT_JUDGED', actual: NaN, sampler: 'x' }, m('PASS', 1)), 'PASS 1');
    assert.strictEqual(worst(up, { status: 'NOT_JUDGED', actual: NaN, sampler: 'x' }), null);
    assert.strictEqual(SK._worstJudged({}), null);
});

test('a measured load as Java writes it in the sentence', () => {
    const cases = [[NaN, '-'], [0, '0'], [12, '12'], [-3, '-3'], [999999999999999, '999999999999999'], [1e15, '1000000000000000.00'],
        [Infinity, 'Infinity'], [-Infinity, '-Infinity'], [12.5, '12.50'], [-12.5, '-12.50'], [0.5, '0.50'], [0.004, '0.004']];
    for (const [value, text] of cases) assert.strictEqual(SK._javaMeasured(value, []), text, String(value));
    assert.strictEqual(SK._javaMeasured(12.5), '12.50', 'beside no band');
});

/* ---- reading the file ----------------------------------------------------------------------------- */

test('a percentile is above 0 and below 100, and a reducer is a name', () => {
    for (const kind of ['p0', 'p100', 'p100.5']) {
        assert.ok(refusal({ reduce: { kind } }).includes("'" + kind + "'"), kind);
    }
    assert.strictEqual(judge({ instances: [each(4, 0, 1)], kpi: { reduce: { kind: 'p99.9' } } }).actual, 4);
    const missing = refusal({ reduce: {} });
    for (const reduce of [{ kind: null }, { over: {} }, 'max', []]) assert.strictEqual(refusal({ reduce }), missing, JSON.stringify(reduce));
    assert.ok(refusal({ reduce: { kind: ['max'] } }).startsWith('reduce.kind must be the name of a reducer, not a list'), 'a list of one name');
    assert.ok(/max, min, avg, last, slope/.test(missing) && !/undefined/.test(missing), missing);
});

test('a tolerance of null is none, and anything that is not an object is refused by what it is', () => {
    assert.strictEqual(judge({ instances: [at([0, 9], [1, 1])], kpi: over('max', null) }).actual, 9);
    assert.ok(refusal(over('max', 5)).includes('reduce.over must be an object with sustainedFor or breachBudget'));
});

test('a band of null or {} is no band, and anything else that is not an object is refused', () => {
    const none = refusal({ fail: undefined });
    assert.strictEqual(refusal({ fail: null }), none);
    assert.strictEqual(refusal({ fail: {} }), none);
    for (const fail of [80, '80', [80], [], true]) {
        assert.ok(refusal({ fail }).startsWith('fail must be an object such as {"gt": 80}'), JSON.stringify(fail) + ': ' + refusal({ fail }));
    }
    for (const value of [[5], true, null, {}]) assert.ok(refusal({ fail: { gt: value } }).startsWith('fail gt must be a number, not '), JSON.stringify(value));
});

test('an operator that hints at a corridor is told how to write one', () => {
    for (const op of ['outside', 'min', 'max']) {
        assert.ok(refusal({ fail: { [op]: 5 } }).includes('is not one of gt, gte, lt, lte. A corridor is two bands in opposite directions'), op);
    }
    assert.ok(!refusal({ fail: { eq: 5 } }).includes('corridor'));
});

test('a load condition: throughput, at least, a positive number, an object for a target', () => {
    const load = (json) => refusal({ requiresLoad: json });
    assert.ok(load({ target: { scope: 'overall' }, metric: 5, gte: 1 }).includes('requiresLoad.metric is the number 5 - a load condition is about throughput'),
        load({ target: { scope: 'overall' }, metric: 5, gte: 1 }));
    for (const op of ['lt', 'lte']) assert.ok(load({ target: { scope: 'overall' }, [op]: 5 }).includes('requiresLoad.' + op + ' is not a load condition'), op);
    for (const [value, said] of [[0, '0'], [-1, '-1'], ['abc', 'the text "abc"'], [true, 'a boolean'], [null, 'null']]) {
        const text = load({ target: { scope: 'overall' }, gte: value });
        assert.ok(text.includes('requiresLoad.gte must be a positive number, not ') && text.includes(said), text);
    }
    for (const target of ['GET /a', 5, ['GET /a']]) {
        assert.ok(load({ target, gte: 5 }).includes('requiresLoad.target must be an object: {"sampler"'), JSON.stringify(target));
    }
    assert.strictEqual(load({ target: null, gte: 5 }), load({ gte: 5 }));
    assert.ok(!load({ gte: 5 }).includes('must be an object'), load({ gte: 5 }));
});

test('enabled is read as the next run reads it, however true is written', () => {
    const parked = (enabled) => judge({ instances: [each(1, 0)], kpi: { enabled } }).notJudged === 'DISABLED';
    for (const on of [true, 1, 'true', 'TRUE', 'True', ' true ', null, 'null', '']) assert.strictEqual(parked(on), false, String(on));
    for (const off of [false, 0, 'false', 'FALSE', 'False']) assert.strictEqual(parked(off), true, String(off));
});

test('a duration in the shortest unit it is whole in, and a share as a percent to twelve digits', () => {
    const durations = [[3600000, '1h'], [5400000, '90m'], [60000, '1m'], [90000, '90s'], [1000, '1s'], [1500, '1.5s'], [1100, '1.1s'],
        [1550, '1550ms'], [999, '999ms'], [900, '900ms'], [1, '1ms']];
    for (const [ms, text] of durations) assert.strictEqual(SK._formatDuration(ms), text);
    const shares = [[1 / 3, '33.3333333333'], [2 / 3, '66.6666666667'], [0.1, '10'], [0.02, '2'], [0.005, '0.5'], [1, '100'], [0, '0'],
        [1.23456789012e-9, '0.000000123456789012']];
    for (const [fraction, text] of shares) assert.strictEqual(SK._percentText(fraction), text);
});

/* ---- a series the page holds a thinned copy of ------------------------------------------------------ */

/** A page over a capped series "q" the build judged PASS at 300, whose own figures the payload carries. */
function cappedPage(o) {
    const declared = Object.assign({ id: 'k', component: 'c', query: 'q', reduce: { kind: 'max' }, fail: { gt: 1000 } }, o.kpi);
    const data = payload({ window: { start: 0, end: 60000, rampUpEnd: 10000 }, instances: [each(300, 10, 20, 30)],
        series: Object.assign({ instancesCapped: true, instanceCount: 21 }, o.series) });
    return loadReportPage(Object.assign({
        runId: 'capped', samplers: [], overall: { totalSamples: 0 }, serverCatalogue: loadCatalogue(), serverEvaluated: true, serverFindings: [],
        annotationsDocument: { serverMetrics: { components: { c: { type: 'custom' } }, asserts: [declared], collection: o.collection || {} } },
        serverMetrics: Object.assign({ schema: 'wir-server-metrics/1', runId: 'capped', collectionId: 'c0', collectedAt: '2026-01-01T00:00:00Z' }, data),
        serverKpis: [{ id: 'k', status: 'PASS', actual: 300, instances: 21, pointsJudged: 51 }]
    }, o.page));
}
const FIGURES = { points: 10, expected: 51, spacingMillis: 1000, firstPoint: 10000, lastPoint: 60000, gapFrom: 20000, gapTo: 50000 };
const row = (WIR) => WIR.serverKpis._board()[0];
/** The same page after its block was written anew. */
function rewritten(WIR, change) {
    const doc = JSON.parse(WIR.document.text());
    change(doc.serverMetrics);
    assert.strictEqual(WIR.document.replace(doc), null);
    return WIR;
}

test('a capped series is held to the floor and the minimum by the build\'s own count of its points', () => {
    let r = row(cappedPage({ series: { judgedFigures: FIGURES }, collection: { coverageFloor: 0.9 } }));
    same([r.status, r.notJudged, r.live, r.instances], ['NOT_JUDGED', 'LOW_COVERAGE', true, 21]);
    assert.ok(r.detail.startsWith('coverage 19% (10 of 51) of the judged time, one point every 1 s, is below the floor 90%'), r.detail);
    assert.strictEqual(r.actual, null, 'the thinned copy measures nothing');
    r = row(cappedPage({ series: { judgedFigures: FIGURES }, page: { serverMinimumPoints: 11 } }));
    same([r.notJudged, r.detail], ['TOO_FEW_POINTS', '10 points; webinsight.report.server.minimumpoints asks for 11']);
    r = row(cappedPage({ series: { judgedFigures: FIGURES }, collection: { coverageFloor: 0.19 }, page: { serverMinimumPoints: 10 } }));
    same([r.status, r.live, r.actual], ['PASS', false, 300], 'enough: the build\'s verdict');
});

test('a capped series with no count of the build\'s keeps the build\'s verdict, whatever the floor and the minimum', () => {
    const r = row(cappedPage({ collection: { coverageFloor: 0.9 }, page: { serverMinimumPoints: 40 } }));
    same([r.status, r.live, r.actual, r.instances], ['PASS', false, 300, 21]);
});

test('a capped series with no count of the build\'s still stands down for its load and refuses a time no step spans', () => {
    let r = row(cappedPage({ kpi: { requiresLoad: { target: { scope: 'overall' }, gte: 5 } }, page: { overall: { totalSamples: 10, throughput: 2 } } }));
    same([r.notJudged, r.live, r.coverage, r.instances], ['LOAD_NOT_ACHIEVED', true, null, 21]);
    r = row(cappedPage({ kpi: over('max', { sustainedFor: '2500ms' }) }));
    same([r.notJudged, r.live, r.coverage], ['INVALID_RULE', true, null]);
});

test('the build\'s count answers for the window it judged and for no other', () => {
    const WIR = rewritten(cappedPage({ series: { judgedFigures: FIGURES } }), (block) => { block.collection.coverageFloor = 0.9; });
    same([row(WIR).notJudged, row(WIR).live], ['LOW_COVERAGE', true], 'a floor added on the page');
    rewritten(WIR, (block) => { block.collection.excludeRampUp = false; });
    same([row(WIR).status, row(WIR).withheld], [null, true], 'the ramp-up kept: for the next run to answer');
});

test('judged directly, a capped series is counted on the page\'s copy', () => {
    const r = judge({ instances: [each(5, 0, 1, 2)], window: { start: 0, end: 2000 },
        series: { instancesCapped: true, instanceCount: 21, judgedFigures: FIGURES } });
    same([r.status, r.actual, r.figures.points, r.instances], ['PASS', 5, 3, 21]);
});

test('on a page with nothing collected, an assert that cannot run says so and the rest wait', () => {
    const page = (kpi) => row(cappedPage({ kpi, page: { serverMetrics: null, serverEvaluated: false, serverKpis: [] } }));
    same([page({ enabled: false }).notJudged, page({ fail: { gt: 'x' } }).notJudged], ['DISABLED', 'INVALID_RULE']);
    const short = page({ requiresLoad: { target: { scope: 'overall' }, gte: 5 } });
    same([short.notJudged, page({}).status], ['LOAD_NOT_ACHIEVED', null]);
});

let failed = 0;
for (const { name, fn } of tests) {
    try {
        fn();
        console.log('  ok   ' + name);
    } catch (e) {
        failed++;
        console.log('  FAIL ' + name);
        console.log('       ' + (e && e.message ? e.message.split('\n').slice(0, 6).join('\n       ') : e));
    }
}
console.log((tests.length - failed) + ' of ' + tests.length + ' tests passed');
process.exit(failed ? 1 : 0);
