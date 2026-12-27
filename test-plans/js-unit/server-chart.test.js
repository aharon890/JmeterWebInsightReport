/**
 * Unit tests for the pure half of the Server tab's charts (WIR.serverKpis).
 *
 * The chart draws per-instance lines, the fail band as a dashed line, and a red wash over the
 * stretches where a line is past that band. The wash is computed by a pure function, so whether
 * it covers the instance that actually breached is a question for node, not for Chromium against
 * a fixture that happens to contain such an instance (E26 does not: its many-instances KPI passes).
 * So are the gap markers, the y-axis bounds that keep a band on the plot, and the cost of the one
 * reducer whose naive form is quadratic.
 *
 * The rule for what belongs here is asserts-pure.test.js's: no DOM, no fixture, no browser.
 */
'use strict';

const assert = require('assert');
const path = require('path');
const { loadReportJs, loadReportScope } = require('./harness');

const WIR = loadReportJs();
const SK = WIR.serverKpis;

if (!SK || !SK._breachAreasAcross || !SK._bandAxisBounds) {
    throw new Error('report.js exposed no WIR.serverKpis chart seams — the harness is stale');
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

/** Strip the vm realm off a value before comparing it (see asserts-pure.test.js). */
/* A component every assert here can name: custom, so each writes its own query (C9). Undeclared,
   every assert on it is INVALID_RULE, as it is in Java. */
const COMP = { c: { type: 'custom' } };

const plain = (v) => JSON.parse(JSON.stringify(v === undefined ? null : v));
const spans = (areas) => plain(areas).map((a) => [a[0].xAxis, a[1].xAxis]);

const flat = [[0, 10], [1000, 10], [2000, 10], [3000, 10], [4000, 10]];

/* ---- the wash ------------------------------------------------------------------------------ */

test('L9-12: a breach on an instance other than the first is shaded', () => {
    // across: max, fail gt 100. p0 never comes near the band; p1 crosses it from 2000 to 3000.
    // The verdict is FAIL (max across instances is 500). The wash used to be drawn from p0 alone,
    // so this chart showed a FAIL row over an unshaded chart.
    const p1 = [[0, 10], [1000, 10], [2000, 500], [3000, 500], [4000, 10]];
    const areas = SK._breachAreasAcross([flat, p1], { gt: 100 });
    // ...to the point that recovered (R3-10), not to the last breaching one.
    assert.deepStrictEqual(spans(areas), [[2000, 4000]]);
    // ...and the per-instance function, which is all the chart asked before, sees nothing on p0.
    assert.deepStrictEqual(spans(SK._breachAreas(flat, { gt: 100 })), []);
});

test('overlapping stretches from different instances merge into one wash', () => {
    const a = [[0, 10], [1000, 500], [2000, 500], [3000, 10], [4000, 10]];
    const b = [[0, 10], [1000, 10], [2000, 500], [3000, 500], [4000, 10]];
    assert.deepStrictEqual(spans(SK._breachAreasAcross([a, b], { gt: 100 })), [[1000, 4000]]);
});

test('disjoint stretches stay apart, in time order whatever the instance order', () => {
    const late = [[0, 10], [1000, 10], [2000, 10], [3000, 500], [4000, 500]];
    const early = [[0, 500], [1000, 10], [2000, 10], [3000, 10], [4000, 10]];
    // early runs to its recovery at 1000; late is still breaching at the end, so it runs one
    // spacing past its last point.
    assert.deepStrictEqual(spans(SK._breachAreasAcross([late, early], { gt: 100 })),
        [[0, 1000], [3000, 5000]]);
});

test('a downward band shades where any instance dips under it', () => {
    const dip = [[0, 50], [1000, 5], [2000, 50]];
    assert.deepStrictEqual(spans(SK._breachAreasAcross([[[0, 50], [1000, 50], [2000, 50]], dip], { lt: 10 })),
        [[1000, 2000]]);
});

test('nothing breaching, no instances, or no band draws no wash', () => {
    assert.deepStrictEqual(spans(SK._breachAreasAcross([flat, flat], { gt: 100 })), []);
    assert.deepStrictEqual(spans(SK._breachAreasAcross([], { gt: 100 })), []);
    assert.deepStrictEqual(spans(SK._breachAreasAcross([flat], null)), []);
});

test('R3-10: a breach of one sample is a stretch with a width, not a zero-width area', () => {
    // The commonest way a `max` assert fails: one spike. The area used to run from the spike to
    // the spike — [{xAxis:1000},{xAxis:1000}] — which ECharts draws as nothing, beside a FAIL row.
    const areas = spans(SK._breachAreas([[0, 1], [1000, 900], [2000, 1]], { gt: 500 }));
    assert.strictEqual(areas.length, 1);
    assert.ok(areas[0][1] > areas[0][0], `zero-width area ${JSON.stringify(areas[0])}`);
    assert.deepStrictEqual(areas, [[1000, 2000]]);
});

test('R3-10: a stretch still breaching at the end runs one bucket on, clipped to the axis', () => {
    const tail = [[0, 1], [1000, 1], [2000, 900]];
    // The width the chart passes (max of step and bucket) wins over the inferred spacing.
    assert.deepStrictEqual(spans(SK._breachAreas(tail, { gt: 500 }, 5000)), [[2000, 7000]]);
    // Clipped to where the x-axis ends...
    assert.deepStrictEqual(spans(SK._breachAreas(tail, { gt: 500 }, 1000, 2500)), [[2000, 2500]]);
    // ...and where that leaves nothing — the spike IS the last point on the axis — it starts at
    // the point before, so the rise into it is shaded rather than nothing at all.
    assert.deepStrictEqual(spans(SK._breachAreas(tail, { gt: 500 }, 1000, 2000)), [[1000, 2000]]);
});

test('R3-11 + R3-10: a gap marker ends a stretch', () => {
    const gapped = [[0, 900], [1000, 900], [2000, null], [60000, 900]];
    assert.deepStrictEqual(spans(SK._breachAreas(gapped, { gt: 500 }, 1000)),
        [[0, 2000], [60000, 61000]]);
});

/* ---- what lies outside the judged time (F-836) ----------------------------------------------- */

/* A run from 14:00:30 to 14:05:30 with a row a minute, as CloudWatch writes them: the row of 14:00 and the one of
   14:06 are shipped (up to one step either side is), drawn, and judged by nothing. */
const MINUTE = 60000;
const JUDGED = { start: 30000, end: 5 * MINUTE + 30000 };
const minutes = (values) => values.map((v, i) => [i * MINUTE, v]);

test('F-836: a value outside the judged time paints nothing red, before the run or after it', () => {
    const before = minutes([1, 0, 0, 0, 0, 0, 0]);
    const after = minutes([0, 0, 0, 0, 0, 0, 1]);
    for (const [name, points] of [['before', before], ['after', after]]) {
        assert.deepStrictEqual(spans(SK._breachAreasAcross([points], { gt: 0 }, MINUTE, JUDGED.end, JUDGED.start)), [], name);
    }
    // "less than" is the same rule, and so is a run whose ramp-up is left out (the start is then the ramp-up's end).
    assert.deepStrictEqual(spans(SK._breachAreasAcross([minutes([5, 99, 99, 99, 99, 99, 5])], { lt: 90 }, MINUTE, JUDGED.end, JUDGED.start)), []);
    assert.deepStrictEqual(spans(SK._breachAreasAcross([minutes([97, 97, 97, 40, 40, 40, 40])], { gt: 90 }, MINUTE, JUDGED.end, 2 * MINUTE + 30000)), []);
});

test('F-836: a judged value that breaks the limit is red at its own time, whatever stands outside', () => {
    // A FAIL at 14:03 was also red at 14:00:30, for a row that did not count.
    assert.deepStrictEqual(spans(SK._breachAreasAcross([minutes([1, 0, 0, 1, 0, 0, 1])], { gt: 0 }, MINUTE, JUDGED.end, JUDGED.start)),
        [[3 * MINUTE, 4 * MINUTE]]);
    // The first and the last judged value: from their own time, never from the row outside, and to the axis' end.
    assert.deepStrictEqual(spans(SK._breachAreasAcross([minutes([1, 1, 0, 0, 0, 1, 1])], { gt: 0 }, MINUTE, JUDGED.end, JUDGED.start)),
        [[MINUTE, 2 * MINUTE], [5 * MINUTE, JUDGED.end]]);
    // A judged value on the very end of the time is still seen (R3-10), with a row after it as without one.
    for (const points of [[[0, 0], [1000, 0], [2000, 9]], [[0, 0], [1000, 0], [2000, 9], [3000, 0]]]) {
        assert.deepStrictEqual(spans(SK._breachAreas(points, { gt: 5 }, 1000, 2000, 0)), [[1000, 2000]]);
    }
});

test('F-836: the piece of a line that hangs on a value outside the judged time is named, with that value', () => {
    const points = minutes([1, 0, 0, 0, 0, 0, 2]);
    assert.deepStrictEqual(plain(SK._outsidePieces(points, JUDGED)), [
        { from: 30000, to: MINUTE, at: 0, value: 1, before: true },
        { from: 5 * MINUTE, to: JUDGED.end, at: 6 * MINUTE, value: 2, before: false }]);
    // Nothing hangs outside: no row there, a row on the very start, or a gap between (no line is drawn over it).
    assert.deepStrictEqual(plain(SK._outsidePieces(points.slice(1, 6), JUDGED)), []);
    assert.deepStrictEqual(plain(SK._outsidePieces([[0, 1], [30000, 0], [MINUTE, 0]], JUDGED)), []);
    assert.deepStrictEqual(plain(SK._outsidePieces([[0, 1], [20000, null], [MINUTE, 0]], JUDGED)), []);
    assert.deepStrictEqual(plain(SK._outsidePieces([], JUDGED)), []);
    assert.deepStrictEqual(plain(SK._outsidePieces(points, null)), [], 'no window is known, so nothing is outside it');
    // Of a ramp-up left out, only the last value before the judged time draws a line into the chart.
    assert.deepStrictEqual(plain(SK._outsidePieces(points, { start: 2 * MINUTE + 30000, end: JUDGED.end })).map((p) => p.at),
        [2 * MINUTE, 6 * MINUTE]);
});

test('F-836: grey where a line hangs on such a value, over all lines, and never under a red stretch', () => {
    const grey = (lines, red) => plain(SK._notJudgedSpans(lines, JUDGED, red || []));
    assert.deepStrictEqual(grey([minutes([1, 0, 0, 0, 0, 0, 0])]), [[30000, MINUTE], [5 * MINUTE, JUDGED.end]]);
    assert.deepStrictEqual(grey([minutes([1, 0, 0, 0, 0, 0]), [[20000, 0], [80000, 0]]]), [[30000, 80000]], 'two lines, one area');
    assert.deepStrictEqual(grey([minutes([0, 0, 0, 0, 0, 0]).slice(1)]), []);
    // The last judged value breaks the limit: its red runs to the end, and what is red is not grey.
    const last = minutes([0, 0, 0, 0, 0, 1, 0]);
    const red = SK._breachAreasAcross([last], { gt: 0 }, MINUTE, JUDGED.end, JUDGED.start);
    assert.deepStrictEqual(grey([last], red), [[30000, MINUTE]]);
    assert.deepStrictEqual(grey([[[0, 0], [2 * MINUTE, 0]]], [[{ xAxis: 50000 }, { xAxis: 70000 }]]), [[30000, 50000], [70000, 2 * MINUTE]]);
});

test('F-836: "Not judged" never stands over a judged value', () => {
    // For each grey piece of these lines: does it carry the words?
    const named = (lines, w) => plain(SK._notJudgedSpans(lines, w || JUDGED, []))
        .map((s) => SK._isGreyNamed(s, lines, w || JUDGED));
    assert.deepStrictEqual(named([minutes([1, 0, 0, 0, 0, 0, 0])]), [true, false], 'at the start, up to the first judged value');
    // A run of 40 s with a row a minute: one value is judged, and both its neighbours hang outside. The two pieces are one.
    const short = { start: 40000, end: 80000 };
    assert.deepStrictEqual(plain(SK._notJudgedSpans([minutes([0, 7, 0])], short, [])), [[40000, 80000]]);
    assert.deepStrictEqual(named([minutes([0, 7, 0])], short), [false]);
    assert.deepStrictEqual(named([[[0, 0], [80000, 7]]], short), [false], 'the one judged value is on the very end');
    assert.deepStrictEqual(named([[[0, 0], [120000, 7]]], short), [true], 'no value is judged at all');
    // Another line's judged value lies in it, or on its start
    assert.deepStrictEqual(named([[[0, 0], [2 * MINUTE, 0]], [[50000, 3], [3 * MINUTE, 3]]]), [false]);
    assert.deepStrictEqual(named([[[0, 0], [2 * MINUTE, 0]], [[30000, 3], [3 * MINUTE, 3]]]), [false]);
    assert.deepStrictEqual(named([[[0, 0], [2 * MINUTE, 0]], [[50000, null], [3 * MINUTE, 3]]]), [true], 'a gap is no value');
});

test('F-836: a coarser rung folds no value from after the judged time into a judged bucket', () => {
    // At 2 min the last bucket holds 14:04:30 to 14:06:30: the 9 of 14:06 is not the run's, the 1 of 14:05 is.
    const line = (rung, mode) => plain(SK._linePoints({ points: minutes([7, 1, 1, 1, 1, 1, 9]) }, rung, mode, JUDGED, MINUTE));
    assert.deepStrictEqual(line(2 * MINUTE, 'max').slice(1), [[30000, 1], [30000 + 2 * MINUTE, 1], [30000 + 4 * MINUTE, 1]]);
    assert.deepStrictEqual(line(0, 'max'), minutes([7, 1, 1, 1, 1, 1, 9]), 'at the collection\'s step every row is drawn');
});

test('F-836: the note under the chart names the value outside the judged time, and when it was', () => {
    const kpi = (band) => SK.kpisFromDocument({ components: COMP, asserts: [Object.assign(
        { id: 'deadlocks', component: 'c', query: 'dl', unit: '/min', reduce: { kind: 'max' } }, band)] })[0];
    const state = SK._state;
    const before = state.metrics;
    const passed = { status: 'PASS' };
    // What a reader sees of it: each piece after a tag's end
    const words = (html) => html.split('<').map((s, i) => (i ? s.slice(s.indexOf('>') + 1) : s)).join('');
    const note = (instances, band, v) => words(String(SK._seriesNote(kpi(band || { fail: { gt: 0 } }),
        { instances, instanceCount: instances.length }, v === undefined ? passed : v)));
    const T = 1700000000000;
    const at = (values) => values.map((v, i) => [T + i * MINUTE, v]);
    try {
        state.metrics = { window: { start: T + 30000, end: T + JUDGED.end }, sources: [], series: [] };
        // The page names no zone here, so its clock is this machine's.
        const clock = (i) => ((d) => [d.getHours(), d.getMinutes(), d.getSeconds()]
            .map((n) => String(n).padStart(2, '0')).join(':'))(new Date(T + i * MINUTE));
        const one = note([{ points: at([1, 0, 0, 0, 0, 0, 3]) }]);
        assert.ok(one.includes('not judged: 1 /min at ' + clock(0) + ', before the judged time, and 3 /min at '
            + clock(6) + ', after it'), one);
        assert.ok(!note([{ points: at([1, 0, 0, 0, 0, 0]).slice(1) }]).includes('not judged'), 'nothing outside, nothing said');
        // Several lines: the one furthest past the limit, by the limit's own direction, with its name.
        const pods = [{ labels: { pod: 'p1' }, points: at([4, 0]) }, { labels: { pod: 'p2' }, points: at([8, 0]) }];
        assert.ok(note(pods).includes('not judged: 8 /min at ' + clock(0) + ' (pod=p2, the highest of 2 instances), before'), note(pods));
        assert.ok(note(pods, { fail: { lt: 5 } }).includes('4 /min at ' + clock(0) + ' (pod=p1, the lowest of 2 instances)'),
            note(pods, { fail: { lt: 5 } }));
        const hostile = note([{ labels: { pod: '<b>x' }, points: at([4, 0]) }, { labels: { pod: 'y' }, points: at([1, 0]) }]);
        assert.ok(hostile.includes('pod=&lt;b&gt;x'), hostile);
        // A row that decided nothing says that, once.
        const undecided = note([{ points: at([1, 0, 0]) }], null, { status: 'NOT_JUDGED', notJudged: 'NO_VALUE' });
        assert.strictEqual(undecided.split('not judged').length, 2, undecided);
    } finally {
        state.metrics = before;
    }
});

/* ---- gaps ---------------------------------------------------------------------------------- */

const outage = [[0, 10], [1000, 12], [2000, 11], [120000, 90], [121000, 91]];

test('R3-11: a two-minute outage breaks the line instead of being drawn as a ramp', () => {
    // Exactly the call the finding probed: bucketed at 1s, no step known.
    const bucketed = plain(SK._aggregateServerPoints(outage, 1000, 'max', 0));
    const inGap = bucketed.filter((p) => p[0] > 2000 && p[0] < 120000);
    assert.deepStrictEqual(inGap, [[3000, null]], JSON.stringify(bucketed));
    // ...and unbucketed, at the source's 1s step — the default when the ladder is per-second.
    const raw = plain(SK._aggregateServerPoints(outage, 0, 'max', 0, 1000));
    assert.deepStrictEqual(raw, [[0, 10], [1000, 12], [2000, 11], [3000, null], [120000, 90], [121000, 91]]);
});

test('REV-10: a coarser rung keeps the spike of a max assert and the dip of a min one; every other reducer averages', () => {
    // Two points in one bucket are what tells the modes apart: every other call here has one per
    // bucket, so a max drawn as an average - washing out the spike the verdict judged, SF39's
    // defect class - passed them all (Stage 6).
    const pts = [[0, 1], [1000, 9], [2000, 2], [10000, 5]];
    assert.deepStrictEqual(plain(SK._aggregateServerPoints(pts, 10000, 'max', 0)), [[0, 9], [10000, 5]]);
    assert.deepStrictEqual(plain(SK._aggregateServerPoints(pts, 10000, 'min', 0)), [[0, 1], [10000, 5]]);
    assert.deepStrictEqual(plain(SK._aggregateServerPoints(pts, 10000, 'avg', 0)), [[0, 4], [10000, 5]]);
    // The dip is not the bucket's first point, nor its last: the lowest is searched for, not met.
    const dip = [[0, 4], [1000, 7], [2000, 2], [3000, 6], [10000, 5]];
    assert.deepStrictEqual(plain(SK._aggregateServerPoints(dip, 10000, 'min', 0)), [[0, 2], [10000, 5]]);
    assert.deepStrictEqual(plain(SK._aggregateServerPoints(dip, 10000, 'max', 0)), [[0, 7], [10000, 5]]);
});

test('the grid of a coarser rung starts where the chart starts, and at the first point where no start is given', () => {
    const late = [[1200, 1], [1600, 3], [5200, 5]];
    // From 500 on, by the second: 1200 lies in 500-1499, 1600 in 1500-2499, 5200 in 4500-5499; the first empty one is 2500.
    assert.deepStrictEqual(plain(SK._aggregateServerPoints(late, 1000, 'max', 500)), [[500, 1], [1500, 3], [2500, null], [4500, 5]]);
    for (const none of [undefined, null]) {
        assert.deepStrictEqual(plain(SK._aggregateServerPoints(late, 1000, 'max', none)), [[1200, 3], [2200, null], [5200, 5]], String(none));
    }
    assert.deepStrictEqual(plain(SK._aggregateServerPoints([[0, 1], [5000, 2]], 1000, 'max', 0)), [[0, 1], [1000, null], [5000, 2]], 'two points are enough for a gap');
    for (const nothing of [[], null, undefined]) {
        assert.deepStrictEqual(plain(SK._aggregateServerPoints(nothing, 1000, 'max', 0)), [], 'no point, no line');
        assert.deepStrictEqual(plain(SK._aggregateServerPoints(nothing, 1000, 'max')), [], 'no point, no line');
    }
    assert.deepStrictEqual(plain(SK._aggregateServerPoints([[700, 4]], 1000, 'max')), [[700, 4]]);
});

test('R3-11: a series at its own cadence is not broken, and a coarse step is not a gap', () => {
    const regular = [[0, 1], [15000, 2], [30000, 3], [45000, 4]];
    assert.deepStrictEqual(plain(SK._aggregateServerPoints(regular, 0, 'avg', 0, 15000)), regular);
    // Bucketed at 5s, a 15s step leaves two empty buckets between every pair. That is the
    // source's resolution, not a missing scrape, so the unit is max(step, bucket).
    assert.ok(plain(SK._aggregateServerPoints(regular, 5000, 'avg', 0, 15000))
        .every((p) => p[1] !== null));
    // With no step and no bucket there is no cadence to call anything a gap against.
    assert.deepStrictEqual(plain(SK._aggregateServerPoints(outage, 0, 'max', 0)), outage);
});

/** `n` points `step` apart from 0, with the ones at [from, to) taken out (an outage). */
function series(n, step, from, to) {
    const out = [];
    for (let i = 0; i < n; i++) {
        if (from !== undefined && i >= from && i < to) continue;
        out.push([i * step, 50 + (i % 7)]);
    }
    return out;
}

/**
 * ServerMetricsPayloadWriter.thin, as written (F6): the first and last point kept, the points
 * between split into (max - 2) / 2 consecutive buckets, and each bucket's lowest and highest point
 * kept in time order (one when they are one point; a bucket of nothing but NaN keeps its first).
 */
function thin(points, max) {
    const n = points.length;
    if (n <= max) return points;
    const out = [points[0]];
    const interior = n - 2;
    const buckets = Math.floor((max - 2) / 2);
    for (let b = 0; b < buckets; b++) {
        const from = 1 + Math.floor(b * interior / buckets);
        const to = 1 + Math.floor((b + 1) * interior / buckets);
        let lo = -1;
        let hi = -1;
        for (let i = from; i < to; i++) {
            const v = points[i][1];
            if (Number.isNaN(v)) continue;
            if (lo < 0 || v < points[lo][1]) lo = i;
            if (hi < 0 || v > points[hi][1]) hi = i;
        }
        if (lo < 0) {
            if (from < to) out.push(points[from]);
            continue;
        }
        out.push(points[Math.min(lo, hi)]);
        if (lo !== hi) out.push(points[Math.max(lo, hi)]);
    }
    out.push(points[n - 1]);
    return out;
}

const gapsIn = (points) => plain(points).filter((p) => p[1] === null).length;

/** `n` points `step` apart whose thinning buckets (thin's own bounds, for `max`) hold both their
    extremes at their start and at their end in turn: the kept points of two adjacent buckets as
    far apart as thinning puts them. */
function edgeExtremes(n, step, max) {
    const out = [];
    for (let i = 0; i < n; i++) out.push([i * step, 50]);
    const interior = n - 2;
    const buckets = Math.floor((max - 2) / 2);
    for (let b = 0; b < buckets; b++) {
        const from = 1 + Math.floor(b * interior / buckets);
        const to = 1 + Math.floor((b + 1) * interior / buckets);
        if (to - from < 2) continue;
        const at = b % 2 === 0 ? from : to - 2;
        out[at][1] = 10;
        out[at + 1][1] = 90;
    }
    return out;
}

test('R3-11: a thinned instance is spaced by its buckets by construction, not an outage', () => {
    // 7200 points at 1s, thinned to the writer's 4000. Judged against the 1s step alone, every
    // wider spacing was an "outage" — 3200 markers, a chart of dots beside a note saying the series
    // was thinned. The writer says what it thinned from.
    const thinned = thin(series(7200, 1000), 4000);
    assert.ok(thinned.length <= 4000, 'precondition: ' + thinned.length + ' points shipped');
    assert.strictEqual(gapsIn(SK._aggregateServerPoints(thinned, 1000, 'max', 0, 1000, 7200)), 0);
    assert.strictEqual(gapsIn(SK._aggregateServerPoints(thinned, 0, 'max', 0, 1000, 7200)), 0);
    // Just over the cap (4500 -> 4000), points are still two and more steps apart now and then.
    const barely = thin(series(4500, 1000), 4000);
    assert.strictEqual(gapsIn(SK._aggregateServerPoints(barely, 1000, 'max', 0, 1000, 4500)), 0);
    assert.strictEqual(gapsIn(SK._aggregateServerPoints(barely, 0, 'max', 0, 1000, 4500)), 0);
});

test('F6: a bucket-thinned instance whose extremes sit at its buckets\' far ends draws no break', () => {
    // The writer keeps each bucket's lowest and highest point, so two kept points of a series that
    // missed nothing can be the FIRST of one bucket and the LAST of the next: 2 x bucket - 1 steps
    // apart, not the every-k-th stride's ceil(stride). Measured against that stride, 1.5 x 2s called
    // every such spacing an outage on a series that missed no scrape.
    // [n, max, whether the far ends are wider than 1.5 x the every-k-th stride's spacing]. Just
    // over the cap they are not (buckets of 2 or 3), and nothing may break there either.
    [[7200, 4000, true], [12007, 4000, true], [4100, 4000, false]].forEach(([n, max, wide]) => {
        const buckets = Math.floor((max - 2) / 2);
        const size = Math.ceil((n - 2) / buckets);
        const raw = edgeExtremes(n, 1000, max);
        const thinned = thin(raw, max);
        assert.ok(thinned.length <= max, n + ': ' + thinned.length + ' points shipped');
        const widest = thinned.slice(1).reduce((w, p, i) => Math.max(w, p[0] - thinned[i][0]), 0);
        // The far ends of two adjacent buckets: wider than the every-k-th stride ever put them.
        if (wide) {
            assert.ok(widest > 1000 * Math.ceil((n - 1) / (thinned.length - 1)) * 1.5,
                n + ': precondition, kept points at most ' + widest + 'ms apart (bucket ' + size + ')');
        }
        assert.strictEqual(gapsIn(SK._aggregateServerPoints(thinned, 1000, 'max', 0, 1000, n)), 0, n + ' at 1s');
        assert.strictEqual(gapsIn(SK._aggregateServerPoints(thinned, 0, 'max', 0, 1000, n)), 0, n + ' unbucketed');
        // ...and a series whose every bucket is flat ships one point per bucket, still unbroken.
        const flatRaw = series(n, 1000).map((p) => [p[0], 7]);
        const flatThinned = thin(flatRaw, max);
        assert.strictEqual(gapsIn(SK._aggregateServerPoints(flatThinned, 1000, 'max', 0, 1000, n)), 0, n + ' flat');
    });
});

test('R3-11: a thinned instance still breaks where the collector really saw nothing', () => {
    // Five minutes missing from the middle of a two-hour 1s series, then thinned.
    const raw = series(7200, 1000, 3000, 3300);
    const thinned = thin(raw, 4000);
    assert.strictEqual(gapsIn(SK._aggregateServerPoints(thinned, 1000, 'max', 0, 1000, raw.length)), 1);
    assert.strictEqual(gapsIn(SK._aggregateServerPoints(thinned, 5000, 'max', 0, 1000, raw.length)), 1);
    assert.strictEqual(gapsIn(SK._aggregateServerPoints(thinned, 0, 'max', 0, 1000, raw.length)), 1);
});

test('R3-11: a step just above the bucket rung is the source\'s cadence, not a gap', () => {
    // Bucketed at 10s, a regular 12s series leaves an empty bucket every few points: two bucket
    // starts up to step + bucket apart, which is more than 1.5 x the step. Judged after bucketing,
    // 100 regular points drew 19 markers. The same at 6s on 5s and 1.2s on 1s.
    [[12000, 10000], [6000, 5000], [1200, 1000]].forEach(([step, bucket]) => {
        const regular = series(100, step);
        assert.strictEqual(gapsIn(SK._aggregateServerPoints(regular, bucket, 'avg', 0, step)), 0,
            `${step}ms on ${bucket}ms`);
        // ...and a real outage there is still one break.
        const gapped = series(100, step, 40, 50);
        assert.strictEqual(gapsIn(SK._aggregateServerPoints(gapped, bucket, 'avg', 0, step)), 1,
            `${step}ms on ${bucket}ms, ten scrapes missing`);
    });
});

test('R3-11: a gap shorter than a bucket leaves no bucket empty and draws no break', () => {
    // A 3s hole in a 1s series, bucketed at 10s: every bucket still holds a point, so the line at
    // that resolution has nothing missing to show.
    const holed = series(60, 1000, 21, 24);
    assert.strictEqual(gapsIn(SK._aggregateServerPoints(holed, 10000, 'max', 0, 1000)), 0);
    // Unbucketed, the same hole is a break: 1s on, nothing answered.
    const raw = plain(SK._aggregateServerPoints(holed, 0, 'max', 0, 1000));
    assert.deepStrictEqual(raw.filter((p) => p[1] === null), [[21000, null]]);
});

/* ---- lone points ---------------------------------------------------------------------------- */

test('R3-11: only a point with a gap on both sides is a lone point', () => {
    // One lone scrape turned symbols on for the WHOLE series, so a dense 3600-point line with one
    // island drew a dot on every point. The chart marks these indices and nothing else.
    const mixed = [[0, 1], [1000, 2], [2000, null], [3000, 5], [4000, null], [5000, 1], [6000, 1]];
    assert.deepStrictEqual(plain(SK._islands(mixed)), [3]);
    // At either end, the series' edge is the other gap.
    assert.deepStrictEqual(plain(SK._islands([[0, 1], [1000, null], [2000, 2], [3000, 3]])), [0]);
    assert.deepStrictEqual(plain(SK._islands([[0, 1], [1000, 2], [2000, null], [3000, 3]])), [3]);
    assert.deepStrictEqual(plain(SK._islands([[0, 1]])), [0]);
    assert.deepStrictEqual(plain(SK._islands(flat)), []);
    assert.deepStrictEqual(plain(SK._islands([])), []);
});

/* ---- the y-axis ---------------------------------------------------------------------------- */

test('R3-3: a band above the data widens the axis so its line and handle are on the plot', () => {
    // E26's cpu-headroom: data up to 70%, fail gt 95. The axis was scaled to the data, so the
    // fail line and its handle sat 43px above the canvas.
    const b = plain(SK._bandAxisBounds(40, 70, [95]));
    assert.ok(b.max !== null && b.max >= 95 * 1.05, JSON.stringify(b));
    assert.strictEqual(b.min, null, 'a non-negative series keeps the axis at zero');
    // A seeded assert: fail at 1.5x the observed maximum, by construction above the data.
    const seeded = plain(SK._bandAxisBounds(0, 900, [1350]));
    assert.ok(seeded.max >= 1350 * 1.05, JSON.stringify(seeded));
    // A threshold 300x the data still has to be reachable, at the cost of a flat line.
    assert.ok(plain(SK._bandAxisBounds(0, 35, [10000])).max > 10000);
});

test('R3-3: bands inside the data leave the axis to ECharts', () => {
    // lag-spike: data to 900, warn 300, fail 500 — nothing to widen.
    assert.deepStrictEqual(plain(SK._bandAxisBounds(0, 900, [300, 500])), { min: null, max: null });
    // No band at all (a slope assert, whose bands are not drawn).
    assert.deepStrictEqual(plain(SK._bandAxisBounds(0, 900, [])), { min: null, max: null });
});

test('R3-3: a band just under the top gets headroom, and a negative band gets room below', () => {
    // A band at the data's maximum would sit on the top edge, its handle half off the grid.
    const top = plain(SK._bandAxisBounds(0, 100, [99]));
    assert.ok(top.max > 99, JSON.stringify(top));
    const below = plain(SK._bandAxisBounds(10, 50, [-20]));
    assert.ok(below.min !== null && below.min <= -20, JSON.stringify(below));
    // ...but `lt 0` on a non-negative series does not push the axis below zero.
    assert.strictEqual(plain(SK._bandAxisBounds(0, 50, [0])).min, null);
    // Round numbers, not 104.50000000000001.
    const nice = plain(SK._bandAxisBounds(0, 0.07, [0.095]));
    assert.strictEqual(String(nice.max).length <= 5, true, JSON.stringify(nice));
});

/* ---- the units the bands are drawn in ------------------------------------------------------ */

test('C-7: a slope assert draws no bands — they are per minute, and the line is not', () => {
    const kpi = SK.kpisFromDocument({ components: COMP, asserts: [{
        id: 'heap-growth', component: 'c', query: 'heap', unit: 'MB',
        reduce: { kind: 'slope' }, fail: { gt: 5 } }] })[0];
    const frame = plain(SK._chartFrame(kpi));
    assert.strictEqual(frame.bands, false);
    assert.strictEqual(frame.by, undefined, 'C5: nothing is divided any more, so a frame has no divisor');
    assert.ok(/per minute/.test(frame.note), frame.note);
    assert.strictEqual(frame.name, 'MB', 'the axis keeps the series\' unit');
});

test('SF16: a slope note names the verdict\'s unit', () => {
    // It said "in % per minute" beside a board reading "%/min". C5: no divisor is named any more; a
    // ratio is divided inside the query, and divideBy is refused as a retired key.
    const [cpu, bare] = SK.kpisFromDocument({ components: COMP, asserts: [
        { id: 'cpu-slope', component: 'c', query: 'cpu', unit: '%', reduce: { kind: 'slope' }, fail: { gt: 5 } },
        { id: 'dl-slope', component: 'c', query: 'dl', reduce: { kind: 'slope' }, fail: { gt: 5 } }] });
    const r = plain(SK._chartFrame(cpu));
    assert.strictEqual(r.note, 'the bands judge the slope of a least-squares fit per minute, in '
        + '%/min, so they are not drawn against the series itself');
    assert.strictEqual(r.name, '%');
    assert.ok(/ in units\/min, /.test(plain(SK._chartFrame(bare)).note), plain(SK._chartFrame(bare)).note);
});

test('C-7: any other assert draws its bands on the series it judges, unscaled', () => {
    const kpi = SK.kpisFromDocument({ components: COMP, asserts: [{
        id: 'cpu', component: 'c', query: 'cpu', reduce: { kind: 'p95' }, fail: { gt: 90 } }] })[0];
    assert.deepStrictEqual(plain(SK._chartFrame(kpi)), { bands: true, name: '', note: null });
});

/* ---- the drag handles follow the legend ------------------------------------------------------ */

/*
 * On the bundled ECharts itself, server-side rendered, as asserts-cosmetics.test.js runs the Asserts
 * tab's handles: the event a legend action dispatches is the event under test, and a stand-in chart
 * could only fire what the test already believed it fired. Whether initChartFor binds the watch at
 * all is the browser's question (server-seeding.spec.ts, "REV-15").
 */
const ECHARTS = path.resolve(__dirname,
    '../../jmeter-web-insight-report/src/main/resources/static/js/echarts.min.js');

const T0 = 1700000000000;
const atSeconds = (values) => values.map((v, i) => [T0 + i * 1000, v]);

/**
 * A row's chart as initChartFor draws one: a line per instance, the band lines as the first
 * instance's markLine, a legend because there are two, and the frame of an assert whose bands are
 * drawn. `instance=b` is the tall one: hiding it takes the auto-scaled axis from 0..70 to 0..50.
 */
function serverChart(kpi) {
    const echarts = require(ECHARTS);
    const chart = echarts.init(null, null, { renderer: 'svg', ssr: true, width: 835, height: 320 });
    const marks = ['warn', 'fail'].filter((kind) => kpi[kind]).map((kind) => ({ yAxis: kpi[kind].value }));
    chart.setOption({
        animation: false,
        legend: { type: 'scroll', bottom: 0 },
        grid: { left: 60, right: 24, top: 24, bottom: 48 },
        xAxis: { type: 'time' },
        yAxis: { type: 'value' },
        series: [
            { name: 'instance=a', type: 'line', data: atSeconds([40, 46, 43, 44]),
                markLine: { silent: true, symbol: 'none', data: marks } },
            { name: 'instance=b', type: 'line', data: atSeconds([61, 65, 63, 62]) }
        ]
    });
    chart.__wirFrame = { by: 1, bands: true, name: '', note: null };
    return chart;
}

/** Each handle's anchor, by its element id: the pixel a drag reads its value from. */
function handlesOn(chart) {
    const graphic = chart.getOption().graphic;
    const elements = graphic && graphic[0] ? graphic[0].elements || [] : [];
    const out = {};
    plain(elements).filter((e) => /^wir-server-handle-/.test(e.id))
        .forEach((e) => { out[e.id] = e.position ? e.position[1] : e.y; });
    return out;
}

/** Where each band's line is on the axis as it now stands, under its handle's id. */
function bandPixels(chart, kpi) {
    const out = {};
    ['warn', 'fail'].filter((kind) => kpi[kind]).forEach((kind) => {
        out['wir-server-handle-' + kpi.key + '-' + kind] =
            chart.convertToPixel({ gridIndex: 0 }, [0, kpi[kind].value])[1];
    });
    return out;
}

function withServerChart(kpi, fn) {
    SK._state.declaredKpis = [kpi];
    const chart = serverChart(kpi);
    try {
        // As initChartFor does: watched from the start, drawn once the grid is laid out.
        SK._watchHandles(chart, kpi.key);
        SK._drawDragHandles(chart, kpi);
        fn(chart);
    } finally {
        // An SSR instance runs zrender's frame loop on a timer: undisposed, node never exits.
        chart.dispose();
        SK._state.declaredKpis = [];
    }
}

const LEGEND_KPI = { key: 'r-legend', id: 'cpu', warn: { op: 'gt', value: 30 }, fail: { op: 'gt', value: 45 } };

test('REV-15: precondition: the bands sit inside the data, so initChartFor leaves the axis to ECharts', () => {
    // A band above the data bounds the axis (R3-3), and a bounded axis does not rescale.
    assert.deepStrictEqual(plain(SK._bandAxisBounds(40, 65, [30, 45])), { min: null, max: null });
});

/* Every legend event the client's handles redraw on, each from the action that fires it. `setup`
   puts the legend where the action has something to change; the action then rescales the axis. */
const LEGEND_ACTIONS = [
    { event: 'legendselectchanged', setup: [], action: { type: 'legendToggleSelect', name: 'instance=b' } },
    { event: 'legendunselected', setup: [], action: { type: 'legendUnSelect', name: 'instance=b' } },
    { event: 'legendselected', setup: [{ type: 'legendUnSelect', name: 'instance=b' }],
        action: { type: 'legendSelect', name: 'instance=b' } },
    { event: 'legendselectall', setup: [{ type: 'legendUnSelect', name: 'instance=b' }],
        action: { type: 'legendAllSelect' } },
    // The carrier hidden first, so Inverse both shows it and hides the tall one.
    { event: 'legendinverseselect', setup: [{ type: 'legendUnSelect', name: 'instance=a' }],
        action: { type: 'legendInverseSelect' } }
];

LEGEND_ACTIONS.forEach(({ event, setup, action }) => {
    test(`REV-15: ${action.type} (${event}) rescales the axis, and the handles go back on their bands`, () => {
        // Hiding or showing a tall instance rescales y to the instances drawn, and fires neither
        // resize nor a tab switch, the only two moments the handles were placed: they stayed at the
        // old pixels, beside lines that had moved, and a drag from one wrote a value nobody saw.
        withServerChart(LEGEND_KPI, (chart) => {
            setup.forEach((a) => chart.dispatchAction(a));
            const before = bandPixels(chart, LEGEND_KPI);
            // Where the setup left them, so the action has to move them: back to where the first
            // draw put them is no evidence of a redraw.
            const carrierShown = chart.getModel().getComponent('legend').isSelected('instance=a');
            assert.deepStrictEqual(handlesOn(chart), carrierShown ? before : {});
            chart.dispatchAction(action);
            const after = bandPixels(chart, LEGEND_KPI);
            const moved = Object.keys(after).map((id) => Math.abs(after[id] - before[id]));
            assert.ok(Math.min.apply(null, moved) > 20,
                `precondition: the axis rescaled (${JSON.stringify(before)} -> ${JSON.stringify(after)})`);
            assert.deepStrictEqual(handlesOn(chart), after);
        });
    });
});

test('REV-15: while the instance carrying the band lines is hidden, so are the handles', () => {
    // The band lines are the first instance's markLine: a legend click that hides it takes the
    // lines with it, and a handle left standing would drag a line that is not drawn.
    const kpi = { key: 'r-carrier', id: 'cpu', fail: { op: 'gt', value: 45 } };
    withServerChart(kpi, (chart) => {
        assert.deepStrictEqual(Object.keys(handlesOn(chart)), ['wir-server-handle-r-carrier-fail']);
        assert.deepStrictEqual(handlesOn(chart), bandPixels(chart, kpi));
        chart.dispatchAction({ type: 'legendToggleSelect', name: 'instance=a' });
        assert.deepStrictEqual(handlesOn(chart), {});
        // Shown again, the handle is back, on its band as the axis now draws it.
        chart.dispatchAction({ type: 'legendToggleSelect', name: 'instance=a' });
        assert.deepStrictEqual(handlesOn(chart), bandPixels(chart, kpi));
        // A row deleted since draws nothing more on a chart about to be disposed: the handle stays
        // where the last draw put it, though the axis has moved under it.
        const left = handlesOn(chart);
        SK._state.declaredKpis = [];
        chart.dispatchAction({ type: 'legendToggleSelect', name: 'instance=b' });
        assert.deepStrictEqual(handlesOn(chart), left);
        assert.notDeepStrictEqual(bandPixels(chart, kpi), left);
    });
});

/* ---- sustainedFor, in one pass -------------------------------------------------------------- */

/** The definition, written independently of report.js: every window rescanned. */
function sustainedReference(points, d, step, high) {
    if (d <= step) {
        return points.reduce((b, p) => (high ? Math.max(b, p[1]) : Math.min(b, p[1])),
            high ? -Infinity : Infinity);
    }
    let best = NaN;
    for (let i = 0; i < points.length; i++) {
        const start = points[i][0];
        let level = points[i][1];
        let last = start;
        for (let j = i; j < points.length && points[j][0] <= start + d; j++) {
            level = high ? Math.min(level, points[j][1]) : Math.max(level, points[j][1]);
            last = points[j][0];
        }
        if (last - start < d) continue;
        best = isNaN(best) ? level : (high ? Math.max(best, level) : Math.min(best, level));
    }
    return best;
}

/** A small deterministic PRNG, so a failing seed can be replayed. */
function rng(seed) {
    let s = seed >>> 0;
    return () => {
        s = (s * 1664525 + 1013904223) >>> 0;
        return s / 4294967296;
    };
}

test('5.3: Per instance bars go worst first, as a Datadog top list or a sorted Grafana bar gauge', () => {
    // Highest first under across max (and avg, Datadog's default direction), lowest first under min;
    // an instance with no value last; ties keep the collector's order.
    assert.strictEqual(typeof SK._orderBars, 'function', 'report.js exposes no _orderBars seam');
    const names = ['a', 'b', 'c', 'd', 'e'];
    const values = [10, null, 30, 10, 5];
    // A plain copy: the arrays come from report.js's own realm.
    const order = (across) => JSON.parse(JSON.stringify(SK._orderBars(names, values, across)));
    assert.deepStrictEqual(order('max'),
        { names: ['c', 'a', 'd', 'e', 'b'], values: [30, 10, 10, 5, null] });
    assert.deepStrictEqual(order('avg'),
        { names: ['c', 'a', 'd', 'e', 'b'], values: [30, 10, 10, 5, null] });
    assert.deepStrictEqual(order('min'),
        { names: ['e', 'a', 'd', 'c', 'b'], values: [5, 10, 10, 30, null] });
});

/* Spec 007's one count (FR-003, FR-004): CoverageTest's cases, one for one, so the page's readableSpacing and
   dataFigures cannot drift from Coverage.readableSpacingMillis and Coverage.over. The parity vectors hold the same rules
   through the judge; these hold the edges a vector would be long to write. */
const MIN = 60000;
const one = (...ts) => [{ points: ts.map((t) => [t, 1]) }];
const figures = (instances, from, to, spacing) => JSON.parse(JSON.stringify(SK._dataFigures(instances, from, to, spacing)));
const holed = () => {
    const ts = [];
    for (let t = 10000; t < 60 * MIN; t += 5 * MIN) {
        if (t !== 10000 + 25 * MIN && t !== 10000 + 30 * MIN && t !== 10000 + 35 * MIN) ts.push(t);
    }
    return ts;
};

test('spec 007: three points at one gap give their spacing, two say nothing (CoverageTest)', () => {
    assert.strictEqual(SK._readableSpacing([[0, 20 * MIN, 40 * MIN]]), 20 * MIN);
    assert.strictEqual(SK._readableSpacing([[0, 20 * MIN]]), 0);
    assert.strictEqual(SK._readableSpacing([[0]]), 0);
    assert.strictEqual(SK._readableSpacing([]), 0);
    assert.strictEqual(SK._readableSpacing([[0, 15001, 30003, 45002, 60005, 75004]]), 0, 'a jittered export');
    assert.strictEqual(SK._readableSpacing([[0, 60000, 120000, 130000, 145000, 172000]]), 0, 'two of five gaps');
    assert.strictEqual(SK._readableSpacing([[0, 60000, 120000, 180000, 190000, 215000]]), 60000, 'three of five');
    assert.strictEqual(SK._readableSpacing([[0, 60000], [5000, 65000]]), 60000, 'pooled, never joined');
});

test('spec 007: the figures are counted on the data\'s own grid (CoverageTest)', () => {
    let f = figures(one(10 * MIN, 30 * MIN, 50 * MIN), 0, 60 * MIN, 20 * MIN);
    assert.deepStrictEqual([f.points, f.expected, f.firstPoint, f.lastPoint, f.spacingMillis, f.gapFrom],
        [3, 3, 10 * MIN, 50 * MIN, 20 * MIN, null], 'scenario 01');
    const every = []; for (let t = 5000; t < 10 * MIN; t += MIN) every.push(t);
    f = figures(one(...every), 0, 10 * MIN + 300, MIN);
    assert.deepStrictEqual([f.points, f.expected], [10, 10], 'scenario 07');
    f = figures(one(...holed()), 0, 60 * MIN, 5 * MIN);
    assert.deepStrictEqual([f.points, f.expected, f.gapFrom, f.gapTo], [9, 12, 10000 + 20 * MIN, 10000 + 40 * MIN],
        'scenario 12: a hole from the last point before it to the first after it');
    f = figures(one(3 * MIN, 4 * MIN, 5 * MIN, 6 * MIN, 7 * MIN, 8 * MIN, 9 * MIN, 10 * MIN), 0, 10 * MIN, MIN);
    assert.deepStrictEqual([f.points, f.expected, f.gapFrom, f.gapTo], [8, 11, 0, 3 * MIN], 'a hole at the start');
    f = figures(one(0, MIN, 2 * MIN, 3 * MIN, 4 * MIN, 5 * MIN, 6 * MIN, 7 * MIN), 0, 10 * MIN, MIN);
    assert.deepStrictEqual([f.gapFrom, f.gapTo], [7 * MIN, 10 * MIN], 'a hole at the end');
    assert.strictEqual(figures(one(0, MIN, 3 * MIN, 4 * MIN), 0, 4 * MIN, MIN).gapFrom, null, 'one miss is no hole');
    const month = 30 * 24 * 3600 * 1000;
    f = figures(one(0, 1), 0, month, 1);
    assert.deepStrictEqual([f.points, f.expected, f.gapFrom, f.gapTo], [2, month + 1, 1, month], 'memory by points');
    f = figures(one(0, 3 * MIN, 6 * MIN, 7 * MIN), 0, 7 * MIN, MIN);
    assert.deepStrictEqual([f.gapFrom, f.gapTo], [0, 3 * MIN], 'the longest, the earliest on a tie');
    const ramp = []; for (let t = 90000; t <= 10 * MIN; t += 15000) ramp.push(t);
    f = figures(one(...ramp), 2 * MIN, 10 * MIN, 15000);
    assert.deepStrictEqual([f.points, f.expected], [33, 33], 'scenario 14: only the judged time');
    f = figures(one(0, MIN, 2 * MIN + 1), 0, 2 * MIN, MIN);
    assert.deepStrictEqual([f.points, f.expected], [2, 3], 'a point just after the end');
    f = figures(one(-1, MIN - 1, 2 * MIN - 1), 0, 2 * MIN, MIN);
    assert.deepStrictEqual([f.points, f.expected], [2, 2], 'a point just before the start');
    f = figures([{ points: [[0, 1], [2 * MIN, 1], [4 * MIN, 1]] }, { points: [[MIN, 1], [3 * MIN, 1], [4 * MIN, 1]] }],
        0, 4 * MIN, MIN);
    assert.deepStrictEqual([f.points, f.expected], [5, 5], 'instances fill each other, one grid time counts once');
    f = figures(one(7000, 22000, 37000, 52000), 0, 60000, 15000);
    assert.deepStrictEqual([f.points, f.expected], [4, 4], 'the grid is the data\'s own');
    f = figures(one(20 * MIN), 0, 60 * MIN, 0);
    assert.deepStrictEqual([f.points, f.expected, f.spacingMillis, f.gapFrom, f.firstPoint], [1, -1, 0, null, 20 * MIN],
        'no spacing: the points, nothing else');
    assert.strictEqual(figures(one(10 * MIN, 50 * MIN), 0, 60 * MIN, 0).points, 2);
    f = figures(one(61 * MIN), 0, 60 * MIN, MIN);
    assert.deepStrictEqual([f.points, f.firstPoint, f.gapFrom], [0, null, null], 'no point in the judged time');
});

test('spec 007: the figures are written in the owner\'s words, as JUnit writes them (CoverageTest)', () => {
    const f = SK._dataFigures(one(...holed()), 0, 60 * MIN, 5 * MIN);
    assert.strictEqual(SK._pointsText(f), 'on 9 points · one point every 5 min · coverage 75% (9 of 12)');
    assert.strictEqual(SK._figureGapText(f), 'no point between 1970-01-01T00:20:10Z and 1970-01-01T00:40:10Z (1200 s)');
    assert.strictEqual(SK._pointsText(SK._dataFigures(one(0), 0, 10 * MIN, MIN)),
        'on 1 point · one point every 1 min · coverage 9% (1 of 11)');
    assert.strictEqual(SK._pointsText(SK._dataFigures(one(0, MIN), 0, 10 * MIN, 0)),
        'on 2 points · spacing not known, so coverage is not counted');
    assert.strictEqual(SK._pointsText(SK._dataFigures(one(20 * MIN), 0, 10 * MIN, MIN)), 'no point in the judged time');
    assert.strictEqual(SK._figureGapText(SK._dataFigures(one(0, MIN, 2 * MIN), 0, 2 * MIN, MIN)), null);
    assert.strictEqual(SK._coverageText(9, 12), '75% (9 of 12)');
    assert.strictEqual(SK._coverageText(249, 250), '99% (249 of 250)');
    assert.strictEqual(SK._coverageText(2, 3), '66% (2 of 3)');
    assert.strictEqual(SK._coverageText(3, 3), '100% (3 of 3)');
    assert.deepStrictEqual([MIN, 5 * MIN, 15000, 90000, 120 * MIN, 250].map(SK._durationText),
        ['1 min', '5 min', '15 s', '90 s', '2 h', '250 ms']);
});

test('R3-13: the one-pass sustainedFor agrees with the rescan on random irregular series', () => {
    for (let seed = 1; seed <= 300; seed++) {
        const r = rng(seed);
        const step = 1000;
        const points = [];
        let t = 0;
        const n = 5 + Math.floor(r() * 60);
        for (let i = 0; i < n; i++) {
            // Mostly one step, sometimes a missed scrape or three, sometimes a repeated value.
            t += step * (r() < 0.8 ? 1 : 1 + Math.floor(r() * 4));
            const v = r() < 0.2 && points.length ? points[points.length - 1][1] : Math.round(r() * 100);
            points.push([t, v]);
        }
        for (const d of [2000, 3000, 5000, 10000]) {
            for (const high of [true, false]) {
                const want = sustainedReference(points, d, step, high);
                const got = SK._sustained(points, d, step, high);
                assert.ok((isNaN(want) && isNaN(got)) || want === got,
                    `seed ${seed}, d ${d}, ${high ? 'max' : 'min'}: want ${want}, got ${got}`);
            }
        }
    }
});

test('R3-13: one `max sustainedFor 5m` over 20 pods x 3600 points reads each value a few times, never once a window', () => {
    // The page runs the mirror on every render. Rescanning the window from every point made this
    // one assert cost ~2.4 s per evaluate — seconds per click on a soak run's board. Counted in reads, not in
    // milliseconds: a rescan reads every value 300 times, on a busy PC as on an idle one.
    let reads = 0;
    const instances = [];
    for (let p = 0; p < 20; p++) {
        const points = [];
        for (let i = 0; i < 3600; i++) {
            const value = 50 + ((i * 7 + p * 13) % 40);
            points.push(Object.defineProperty([i * 1000, 0], 1, { get: () => { reads++; return value; } }));
        }
        instances.push({ labels: { pod: 'p' + p }, points });
    }
    const payload = {
        window: { start: 0, end: 3599000 },
        sources: [{ id: 'metrics', type: 'prometheus', status: 'OK', stepMillis: 1000 }],
        series: [{ source: 'metrics', query: 'lag', resolvedQuery: 'lag', status: 'OK', coverage: 1, instances }]
    };
    const kpis = SK.kpisFromDocument({ components: COMP, asserts: [{
        id: 'lag-held', component: 'c', query: 'lag',
        reduce: { kind: 'max', over: { sustainedFor: '5m' } }, fail: { gt: 1000 } }] });
    const config = SK.configFromDocument({});
    const result = SK.evaluate(kpis, config, payload, [])[0];
    assert.strictEqual(result.status, 'PASS');
    assert.ok(reads >= 20 * 3600 && reads < 20 * 20 * 3600, `${reads / (20 * 3600)} reads of each value`);
});

/* ---- the time axis: its own span, never the Timeline's zoom (C4, the 4.1.33 review) ------- */

test('a Server time axis takes its tick floor and its labels from its own span, whatever the Timeline shows', () => {
    // The floor read the Timeline's visible range when the chart was drawn and formatClock read it again
    // at every render: drawn zoomed, a five-minute row ticked every 30 s, and after a reset the ticks
    // printed "15:48 15:49 15:49 15:50" (petstore R1 on 4.1.33, finding 8).
    const scope = loadReportScope();
    const axisOf = scope.window.WIR.serverKpis._serverTimeAxis;
    assert.strictEqual(typeof axisOf, 'function', 'no Server time axis seam');
    const at = new Date(2026, 9, 25, 15, 48, 30).getTime();
    for (const visible of [95000, 300000, 4 * 3600000]) {
        scope.visibleTimeRangeMs = visible;
        const chart = {};
        const wide = axisOf(chart, 240000, { min: 1, max: 2 });
        assert.strictEqual(wide.type, 'time');
        assert.strictEqual(wide.minInterval, 60000, 'a 240 s window ticks by the minute at visible ' + visible);
        assert.strictEqual(wide.axisLabel.hideOverlap, true);
        assert.strictEqual(wide.min, 1, 'the rest of the axis is the caller\'s');
        assert.strictEqual(wide.axisLabel.formatter(at), '15:48', 'no seconds on a minute tick, visible ' + visible);
        // Kept on the chart, so the clock / elapsed toggle does not swap in the Timeline's formatter.
        assert.strictEqual(chart.__wirTimeAxisFormatter, wide.axisLabel.formatter);
        const short = axisOf({}, 90000, {});
        assert.strictEqual(short.minInterval, undefined, 'a 90 s window may tick finer, visible ' + visible);
        assert.strictEqual(short.axisLabel.formatter(at), '15:48:30', 'with its seconds, visible ' + visible);
        // One point (the picker's, or a row with no window and one sample) spans nothing: seconds, no floor.
        const point = axisOf({}, 0, {});
        assert.strictEqual(point.minInterval, undefined);
        assert.strictEqual(point.axisLabel.formatter(at), '15:48:30', 'one point, visible ' + visible);
    }
});

/* ---- the window the KPIs were judged over ---------------------------------------------------- */

test('the judged window starts at the end of the ramp-up when that is left out, and at the run\'s start otherwise', () => {
    // ServerKpiEvaluator.judgedWindow's reading of the same payload; the board prints these two times.
    const S = SK._state, was = { metrics: S.metrics, excludeRampUp: S.excludeRampUp };
    const judged = (window, excludeRampUp) => {
        S.metrics = window === undefined ? null : { window };
        S.excludeRampUp = excludeRampUp;
        const w = SK._judgedWindow();
        return w && [w.start, w.end, w.trimmed];
    };
    try {
        assert.strictEqual(judged(undefined, true), null, 'no payload');
        assert.strictEqual(judged(null, true), null, 'a payload with no window');
        assert.strictEqual(judged({ start: null, end: 9000 }, true), null, 'a window with no start');
        assert.strictEqual(judged({ end: 9000 }, true), null);
        assert.deepStrictEqual(judged({ start: 0, end: 9000, rampUpEnd: 3000 }, true), [3000, 9000, true]);
        assert.deepStrictEqual(judged({ start: 0, end: 9000, rampUpEnd: 3000 }, false), [0, 9000, false]);
        assert.deepStrictEqual(judged({ start: 1000, end: 9000, rampUpEnd: 1000 }, true), [1000, 9000, false], 'no ramp-up');
        assert.deepStrictEqual(judged({ start: 1000, end: 9000, rampUpEnd: 500 }, true), [1000, 9000, false], 'a ramp-up before the window');
        assert.deepStrictEqual(judged({ start: 1000, end: 9000, rampUpEnd: null }, true), [1000, 9000, false]);
        assert.deepStrictEqual(judged({ start: 1000, end: 9000 }, true), [1000, 9000, false]);
    } finally { Object.assign(S, was); }
});

test('sustainedFor over a series with a value that is no number is the definition\'s answer', () => {
    // The one pass cannot order NaN, so the page rescans such a series window by window.
    const NONE = NaN;
    for (const values of [[5, 7, NONE, 9, 8, 6, 9], [NONE, 4, 4, 5], [9, 8, 7, NONE], [NONE, NONE, NONE, NONE], [NONE, 9, 9, 9, 1], [NONE, 1, 1, 1, 9]]) {
        const points = values.map((v, i) => [i * 1000, v]);
        for (const d of [2000, 3000]) for (const high of [true, false]) {
            const want = sustainedReference(points, d, 1000, high), got = SK._sustained(points, d, 1000, high);
            assert.ok(Object.is(want, got), `${values} held ${d}, ${high ? 'max' : 'min'}: want ${want}, got ${got}`);
        }
    }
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
process.exit(failed === 0 ? 0 : 1);
