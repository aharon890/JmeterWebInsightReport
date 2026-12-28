/**
 * The part of the run a reader zoomed to is kept in one place, and every chart over the run is made with it (F-390, F-398).
 *
 * Each chart kept its own zoom, so a chart made after one opened at the whole run beside a Time Range that named the part:
 * a Samplers row, a tab opened for the first time, and every chart at once after nearly any change in the filter bar. A
 * zoom on such a chart then threw the reader's part away on all of them.
 *
 * What is kept is the part as the reader made it; what a chart shows of it fits its own axis, and above 1 s it is whole
 * windows of the step. ECharts moves a part that sticks out of an axis to another time, and it leaves out a point whose
 * window began before the part.
 */
'use strict';

const assert = require('assert');
const { chartPage, runOf, zoomOf, run } = require('./chart-page');

const START = Date.UTC(2026, 11, 22, 8, 0, 0);
const second = (i) => START + i * 1000;
const PART = [second(60), second(120)];

function page(options) {
    const data = runOf(START, 301, { Login: (i) => 100 + i, Search: () => 200, Late: (i) => (i >= 200 ? 900 : null) });
    data.baseline = runOf(START - 86400000, 401, { Login: () => 90, Search: () => 210 });
    data.hasComparison = true;
    data.errorRecords = [10, 90, 250].map((i) => ({ timestamp: second(i), code: '503', sampler: 'Search' }));
    const p = chartPage(data, options);
    p.getFilteredErrorRecords = () => data.errorRecords;
    p.setTruncationNote = p.appendTruncationNote = () => { };
    p.initTimeRangeSelector(data);
    p.initSummaryResponseTimeChart(data);
    p.connectCharts();
    return p;
}
const LATER = {
    'response-time-chart': 'initResponseTimeChart', 'throughput-chart': 'initThroughputChart', 'error-rate-chart': 'initErrorRateChart',
    'bytes-throughput-chart': 'initBytesThroughputChart', 'connect-latency-chart': null, 'scatter-chart': 'initScatterChart',
    'error-timeline-chart': 'initErrorTimelineChart'
};
/** The other tabs opened, and a row of the Samplers tab with two of its charts. */
function openTheRest(p) {
    Object.values(LATER).filter(Boolean).forEach((init) => p[init](p.globalChartData));
    p.initHeatmapChart(p.globalChartData);
    p.initCompareRTChart(p.globalChartData);
    p.initCompareTPChart(p.globalChartData);
    openRow(p);
    p.connectCharts();
}
function openRow(p) {
    p.initDetailChart('responseTime', 'Late', 'row-response-time');
    p.initDetailChart('bytes', 'Login', 'row-bytes');
}
/** Which charts are not at that part of the run: "id shows from..to s". */
function elsewhere(p, part) {
    const off = [];
    const check = (id, zero, scale) => {
        const chart = p.chart(id);
        if (!chart) { off.push(id + ' is not drawn'); return; }
        const seen = zoomOf(chart).values.map((v) => (v - zero) / scale);
        const want = part.map((t) => (t - START) / 1000);
        if (seen.some((v, i) => Math.abs(v - want[i]) > 0.001)) off.push(`${id} shows ${seen[0].toFixed(0)}..${seen[1].toFixed(0)} s`);
    };
    ['summary-response-time-chart', 'row-response-time', 'row-bytes'].concat(Object.keys(LATER).filter((id) => LATER[id]))
        .forEach((id) => check(id, START, 1000));
    check('heatmap-chart', 0, 1);
    check('compare-rt-chart', 0, 1000);
    check('compare-tp-chart', 0, 1000);
    return off;
}
function assertAt(p, part, when) {
    const off = elsewhere(p, part);
    assert.strictEqual(off.length, 0, (when || 'after the zoom') + ' ' + off.length + ' charts are elsewhere: ' + off.join(', '));
}
const timeRange = (p) => [p.getElement('timeRangeStart').value, p.getElement('timeRangeEnd').value].map((t) => t.slice(11)).join(' to ');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('F-390: charts made after a zoom open at the part zoomed to, on every tab', () => {
    const p = page();
    p.chart('summary-response-time-chart').dispatchAction({ type: 'dataZoom', startValue: PART[0], endValue: PART[1] });
    assert.strictEqual(timeRange(p), '08:01:00 to 08:02:00');
    openTheRest(p);
    assertAt(p, PART);
    assert.strictEqual(timeRange(p), '08:01:00 to 08:02:00');
});

test('F-390: a zoom on a chart made later goes on from the part zoomed to, on every chart', () => {
    const p = page();
    p.chart('summary-response-time-chart').dispatchAction({ type: 'dataZoom', startValue: PART[0], endValue: PART[1] });
    openTheRest(p);
    // as the wheel does: shares of the row chart's own axis, in from both ends
    const share = zoomOf(p.chart('row-response-time')).share;
    p.chart('row-response-time').dispatchAction({ type: 'dataZoom', batch: [{ start: share[0] + 5, end: share[1] - 5 }] });
    assertAt(p, [second(75), second(105)]);
    assert.strictEqual(timeRange(p), '08:01:15 to 08:01:45');
});

test('F-398: every chart drawn anew keeps the part, at a coarser step too', () => {
    const p = page();
    openTheRest(p);
    p.updateTotalRow = p.applyTicksToTables = () => { };
    p.initErrorBreakdownCharts = p.initErrorTimelineChart;
    p.window.WIR.serverKpis.refresh = () => { };
    p.chart('response-time-chart').dispatchAction({ type: 'dataZoom', startValue: PART[0], endValue: PART[1] });
    for (const granularity of [1000, 30000, 1000]) {
        p.chartGranularity = granularity;
        p.refreshAllCharts();
        openRow(p);   // the page does it 50 ms later
        assertAt(p, PART, 'at a step of ' + granularity + ' ms');
        assert.strictEqual(timeRange(p), '08:01:00 to 08:02:00');
    }
});

test('Reset takes every chart to the whole run, and one made after it', () => {
    const p = page();
    openTheRest(p);
    p.chart('throughput-chart').dispatchAction({ type: 'dataZoom', start: 20, end: 40 });
    p.resetTimeRange();
    const shares = () => ['summary-response-time-chart', 'throughput-chart', 'heatmap-chart', 'compare-rt-chart', 'row-bytes']
        .filter((id) => zoomOf(p.chart(id)).share.join() !== '0,100');
    assert.deepStrictEqual(shares(), []);
    assert.strictEqual(timeRange(p), '08:00:00 to 08:05:00');
    openTheRest(p);
    assert.deepStrictEqual(shares(), []);
});

test('a zoom on the heatmap is a part of the run like any other', () => {
    const p = page();
    openTheRest(p);
    p.chart('heatmap-chart').dispatchAction({ type: 'dataZoom', startValue: 60, endValue: 120 });
    assertAt(p, PART);
    assert.strictEqual(p.visibleTimeRangeMs, 60000, 'the labels are written for the time shown, not for a count of columns');
});

test('the Compare charts zoomed to where this run had ended leave the others as they are', () => {
    const p = page();
    openTheRest(p);
    p.chart('compare-rt-chart').dispatchAction({ type: 'dataZoom', startValue: 320000, endValue: 380000 });
    assert.deepStrictEqual(zoomOf(p.chart('compare-tp-chart')).values, [320000, 380000]);
    assert.deepStrictEqual(zoomOf(p.chart('response-time-chart')).share, [0, 100]);
    assert.strictEqual(timeRange(p), '08:00:00 to 08:05:00');
});

/* ---- what a chart shows of the part kept: a run of another length and start, at a coarser step ---- */

const LINES = ['summary-response-time-chart', 'response-time-chart', 'throughput-chart'];
/** A run of `seconds` seconds that begins `late` seconds after 08:00:00, its baseline, and the charts drawn at `step` s. */
function runAt(step, seconds, baseline, late) {
    const data = runOf(START + (late || 0) * 1000, seconds, { Login: (i) => 100 + i % 50 });
    data.baseline = runOf(START - 86400000, baseline || seconds, { Login: () => 90 });
    data.hasComparison = true;
    const p = chartPage(data);
    p.setTruncationNote = p.appendTruncationNote = p.updateTotalRow = p.applyTicksToTables = () => { };
    p.initErrorBreakdownCharts = p.initErrorTimelineChart = () => { };
    p.window.WIR.serverKpis.refresh = () => { };
    p.chartGranularity = step * 1000;
    p.initTimeRangeSelector(data);
    draw(p);
    return p;
}
function draw(p) {
    ['initSummaryResponseTimeChart', 'initResponseTimeChart', 'initThroughputChart', 'initHeatmapChart', 'initCompareRTChart', 'initCompareTPChart']
        .forEach((init) => p[init](p.globalChartData));
    p.connectCharts();
}
/** Another Granularity chosen: every chart is drawn anew. */
function stepOf(p, step) {
    p.chartGranularity = step * 1000;
    p.refreshAllCharts();
    draw(p);
}
/** Which seconds of the run a chart shows, "from..to", counted from the run's first. */
function seconds(p, id) {
    const zero = id.startsWith('compare') || id === 'heatmap-chart' ? 0 : p.globalChartData.timestamps[0];
    return zoomOf(p.chart(id)).values.map((v) => Math.round((v - zero) / (id === 'heatmap-chart' ? 1 : 1000))).join('..');
}
const all = (p, ids) => ids.map((id) => id + ' ' + seconds(p, id));
const points = (p, id) => p.chart(id).getModel().getSeriesByIndex(0).getData().count();
/** Zoom as the wheel does: by a share of the chart's own axis. */
const turn = (p, id, from, to) => p.chart(id).dispatchAction({ type: 'dataZoom', batch: [{ start: from, end: to }] });

test('a zoom on a Compare chart past this run\'s end shows the others the run\'s last part, not an earlier one', () => {
    const p = runAt(1, 601, 901);
    turn(p, 'compare-rt-chart', 50, 90);
    const want = LINES.concat('heatmap-chart').map((id) => id + ' 450..600').concat('compare-tp-chart 450..810');
    assert.deepStrictEqual(all(p, LINES.concat('heatmap-chart', 'compare-tp-chart')), want);
    assert.strictEqual(timeRange(p), '08:07:30 to 08:10:00');
    p.refreshAllCharts();
    draw(p);
    assert.deepStrictEqual(all(p, LINES.concat('heatmap-chart', 'compare-tp-chart')), want, 'drawn anew');
});

test('a zoom from the run\'s first window ends at the same time on the Compare charts, whatever the step', () => {
    for (const [step, ends] of [[600, 765], [300, 975], [60, 1059]]) {
        const p = runAt(step, 3600, 3600, 450);   // the run begins 7.5 min into a window of 10
        turn(p, 'response-time-chart', 0, 30);
        assert.ok(seconds(p, 'response-time-chart').endsWith('..' + ends), 'the chart zoomed shows ' + seconds(p, 'response-time-chart'));
        assert.deepStrictEqual(all(p, ['compare-rt-chart', 'compare-tp-chart']), ['compare-rt-chart 0..' + ends, 'compare-tp-chart 0..' + ends],
            'at a step of ' + step + ' s');
    }
});

test('a part with data in it has a line at every coarser step', () => {
    for (const [length, from, to, step, shown, range] of [
        [7200, 1810, 2300, 600, '1800..2400', '08:30:00 to 08:40:00'],
        [1800, 605, 640, 60, '600..660', '08:10:00 to 08:11:00'],
        [1800, 610, 655, 30, '600..660', '08:10:00 to 08:11:00'],
        [7200, 7150, 7190, 600, '6000..7199', '09:40:00 to 09:59:59']   // the last window has no next one to draw a line to
    ]) {
        const p = runAt(1, length);
        p.chart('response-time-chart').dispatchAction({ type: 'dataZoom', startValue: second(from), endValue: second(to) });
        stepOf(p, step);
        const where = from + '..' + to + ' s at a step of ' + step + ' s: ';
        assert.deepStrictEqual(LINES.map((id) => points(p, id) >= 2), [true, true, true], where + 'points left ' + LINES.map((id) => points(p, id)).join(', '));
        assert.deepStrictEqual(all(p, LINES), LINES.map((id) => id + ' ' + shown));
        assert.strictEqual(timeRange(p), range);
        assert.strictEqual(seconds(p, 'compare-rt-chart'), from + '..' + to, 'the Compare charts are drawn at 1 s whatever the step');
    }
});

test('a zoom on the heatmap from the run\'s start keeps the first point of the other charts', () => {
    const p = runAt(60, 301, 301, 7);   // the first window opens at 08:00:00, the run at 08:00:07
    turn(p, 'heatmap-chart', 0, 30);
    const first = p.chart('response-time-chart').getModel().getSeriesByIndex(0).getData().get('x', 0);
    assert.strictEqual(new Date(first).toISOString().slice(11, 19), '08:00:00', 'the first point drawn');
    assert.strictEqual(points(p, 'response-time-chart'), 3);
    assert.strictEqual(timeRange(p), '08:00:07 to 08:02:00', 'no time before the run began');
});

test('a zoom to before the run\'s first second, inside its first window, is that window on every chart', () => {
    const p = runAt(600, 3600, 3600, 450);   // the axis begins at 08:00:00, the run at 08:07:30
    turn(p, 'response-time-chart', 0, 5);
    const others = ['summary-response-time-chart -450..150', 'heatmap-chart 0..150', 'compare-rt-chart 0..150'];
    assert.deepStrictEqual(all(p, others.map((o) => o.split(' ')[0])), others);
    assert.strictEqual(timeRange(p), '08:07:30 to 08:10:00');
    stepOf(p, 1);
    assert.deepStrictEqual(all(p, ['response-time-chart', 'compare-rt-chart']), ['response-time-chart 0..150', 'compare-rt-chart 0..150']);
});

test('a coarser step and back ends at the part it began with', () => {
    const p = runAt(1, 7200);
    p.chart('response-time-chart').dispatchAction({ type: 'dataZoom', startValue: second(1810), endValue: second(2300) });
    for (const [step, shown, range] of [[600, '1800..2400', '08:30:00 to 08:40:00'], [60, '1800..2340', '08:30:00 to 08:39:00'], [1, '1810..2300', '08:30:10 to 08:38:20']]) {
        stepOf(p, step);
        assert.deepStrictEqual(all(p, LINES), LINES.map((id) => id + ' ' + shown), 'at a step of ' + step + ' s');
        assert.strictEqual(timeRange(p), range);
        assert.strictEqual(p.visibleTimeRangeMs / 1000, shown.split('..')[1] - shown.split('..')[0], 'the time the labels are written for');
    }
});

test('zoomed in, out and in again at a coarse step, no chart shows a longer part than before', () => {
    const p = runAt(600, 7200);
    const seen = [];
    // the wheel on one chart, then on one that followed it, which goes on from the whole windows it shows
    for (const id of ['response-time-chart', 'throughput-chart']) {
        const [from, to] = id === 'throughput-chart' ? zoomOf(p.chart(id)).share : [21, 47];
        for (const [a, b] of [[from, to], [from + 5, to - 5], [from, to], [from + 5, to - 5], [from, to]]) {
            turn(p, id, a, b);
            seen.push(seconds(p, 'summary-response-time-chart'));
        }
    }
    assert.deepStrictEqual(seen, ['1200..3600', '1800..3600', '1200..3600', '1800..3600', '1200..3600',
        '1200..3600', '1200..3600', '1200..3600', '1200..3600', '1200..3600']);
});

/** One movement of a drag on a chart, by so many seconds of the run. */
function drag(p, id, by) {
    const [from, to] = zoomOf(p.chart(id)).values;
    p.chart(id).dispatchAction({ type: 'dataZoom', startValue: from + by * 1000, endValue: to + by * 1000 });
}
/** One notch of the wheel with the mouse at `at` (0 to 1) of the chart's width. */
function notch(p, id, factor, at) {
    const [from, to] = zoomOf(p.chart(id)).share;
    const mouse = from + (to - from) * at;
    turn(p, id, mouse - (mouse - from) * factor, mouse + (to - mouse) * factor);
}
const width = (p, id) => { const [from, to] = seconds(p, id).split('..'); return to - from; };

test('dragged on one chart and then on another, over and over, the part keeps its width', () => {
    const p = runAt(300, 3600);
    p.chart('response-time-chart').dispatchAction({ type: 'dataZoom', startValue: second(1500), endValue: second(2100) });
    const shown = [];
    for (let i = 0; i < 24; i++) {
        const id = ['throughput-chart', 'summary-response-time-chart', 'response-time-chart'][i % 3];
        for (let move = 0; move < 4; move++) drag(p, id, i % 2 ? -10 : 10);   // a hand's drag is many movements
        shown.push(width(p, LINES.find((other) => other !== id)));
    }
    assert.strictEqual(Math.max(...shown), 900, 'the longest part another chart showed, s: ' + shown.join(' '));
    assert.strictEqual(timeRange(p), '08:25:00 to 08:35:00', 'back where it began');
    stepOf(p, 1);
    assert.deepStrictEqual(all(p, LINES), LINES.map((id) => id + ' 1500..2100'));
});

test('zoomed out on one chart and in on another, over and over, the part is as wide as it was', () => {
    const p = runAt(300, 3600);
    p.chart('response-time-chart').dispatchAction({ type: 'dataZoom', startValue: second(1500), endValue: second(2100) });
    const shown = [];
    for (let i = 0; i < 12; i++) {
        const at = [0.2, 0.5, 0.7][i % 3];
        for (let k = 0; k < 3; k++) notch(p, 'throughput-chart', 1.1, at);
        for (let k = 0; k < 3; k++) notch(p, 'response-time-chart', 1 / 1.1, at);
        shown.push(width(p, 'summary-response-time-chart'));
    }
    assert.ok(Math.max(...shown) <= 900, 'the other chart showed, s: ' + shown.join(' '));
    stepOf(p, 1);
    assert.deepStrictEqual(LINES.map((id) => width(p, id)), [600, 600, 600]);
});

test('zoomed far out on a chart that had followed, the others and the Time Range keep up with it', () => {
    const p = runAt(300, 7200);
    p.chart('response-time-chart').dispatchAction({ type: 'dataZoom', startValue: second(3680), endValue: second(3740) });   // a fifth of a window
    for (let k = 0; k < 24; k++) notch(p, 'throughput-chart', 1.1, 0.5);
    const [hand, other] = ['throughput-chart', 'response-time-chart'].map((id) => seconds(p, id).split('..').map(Number));
    const apart = hand.map((end, i) => Math.abs(end - other[i]) / 300);
    assert.ok(hand[1] - hand[0] > 2700, 'not far out: ' + hand.join('..'));
    assert.ok(Math.max(...apart) <= 2, 'the chart in hand shows ' + hand.join('..') + ' s, another ' + other.join('..') + ' s');
});

/** The slider under a chart, and a place on it in its own pixels. */
function sliderOf(p, id) {
    const chart = p.chart(id);
    const slider = chart._componentsMap[chart.getModel().getComponent('dataZoom', 1).__viewId];
    return { slider, px: (s) => s * 1000 / (p.globalChartData.timestamps[p.globalChartData.timestamps.length - 1] - p.globalChartData.timestamps[0]) * slider._size[0] };
}
/** A handle of the slider (0 the start's, 1 the end's) moved by so many seconds, in three movements, by ECharts' own code. */
async function moveHandle(p, id, which, by) {
    for (let i = 0; i < 3; i++) {
        const { slider, px } = sliderOf(p, id);
        slider._onDragMove(which, px(by / 3), 0, { event: { preventDefault() { }, stopPropagation() { } } });
        await new Promise((moved) => setTimeout(moved, 110));   // ECharts sends at most one movement in 100 ms
    }
}
/** 1700..2200 s of an hour at 5 min on Response Time, so the charts that follow show 1500..2400. */
function anHour(baseline, step, from, to) {
    const p = runAt(step || 300, 3600, baseline);
    p.chart('response-time-chart').dispatchAction({ type: 'dataZoom', startValue: second(from || 1700), endValue: second(to || 2200) });
    return p;
}

test('one handle of the slider, on a chart that had followed, leaves the other end where it is on every chart', async () => {
    const OTHERS = ['summary-response-time-chart', 'response-time-chart'];
    for (const [which, by, hand, others, range, itself] of [
        [0, -1200, '300..2400', '300..2400', '08:05:00 to 08:40:00', '500..2200'],
        [1, 900, '1500..3300', '1500..3300', '08:25:00 to 08:55:00', '1700..3100']
    ]) {
        const p = anHour();
        await moveHandle(p, 'throughput-chart', which, by);
        assert.strictEqual(seconds(p, 'throughput-chart'), hand, 'the chart in hand');
        assert.strictEqual(all(p, OTHERS).join(), OTHERS.map((id) => id + ' ' + others).join(), 'the others');
        assert.strictEqual(timeRange(p), range);
        // drawn by the second, these two show the part itself: the end nobody moved is the one zoomed to
        assert.strictEqual(all(p, ['heatmap-chart', 'compare-rt-chart']).join(), 'heatmap-chart ' + itself + ',compare-rt-chart ' + itself);
        stepOf(p, 300);
        assert.strictEqual(all(p, LINES).join(), LINES.map((id) => id + ' ' + others).join(), 'drawn anew');
    }
});

test('a handle moved in past the part\'s own start leaves the other end too, and moved back it leaves the part as it was', async () => {
    const p = anHour();
    await moveHandle(p, 'throughput-chart', 0, 600);
    assert.strictEqual(seconds(p, 'response-time-chart'), '2100..2400');
    assert.strictEqual(seconds(p, 'compare-rt-chart').split('..')[1], '2200', 'the part\'s end');
    await moveHandle(p, 'throughput-chart', 0, -600);
    assert.strictEqual(seconds(p, 'compare-rt-chart'), '1700..2200');
});

/** Marks a part on a chart's slider, from and to in seconds. */
function mark(p, id, from, to) {
    const { slider, px } = sliderOf(p, id);
    slider._onBrushStart({ offsetX: 0, offsetY: 0 });
    slider._updateBrushRect(0, 0);
    slider._displayables.brushRect.setShape({ x: px(from), y: 0, width: px(to - from), height: 18 });
    slider._onBrushEnd({});
}

test('a part marked from the end of the slider, where the chart began or ended already, is taken as it is too', () => {
    // Only one end moved then, and it was taken for that end's handle: the part began at 100 s, where the kept one did.
    let p = anHour(3600, 300, 100, 700);
    mark(p, 'throughput-chart', 0, 1010);
    assert.strictEqual(seconds(p, 'response-time-chart'), '0..1200', 'from the left end');
    assert.strictEqual(seconds(p, 'compare-rt-chart').split('..').map((s) => Math.round(+s / 10)).join(), '0,101');
    p = anHour(3600, 300, 2900, 3500);
    mark(p, 'throughput-chart', 2590, 3600);
    assert.strictEqual(seconds(p, 'response-time-chart').split('..')[0], '2400', 'up to the right end');
});

test('a part marked on the slider of a chart that had followed is taken as it is', () => {
    const p = anHour();
    mark(p, 'throughput-chart', 1000, 2000);
    assert.strictEqual(seconds(p, 'throughput-chart'), '1000..2000');
    assert.strictEqual(seconds(p, 'response-time-chart'), '900..2100', 'another chart');
    assert.strictEqual(seconds(p, 'compare-rt-chart'), '1000..2000');
});

test('a Compare chart turned past this run\'s end leaves the chart in hand as it was', () => {
    const p = anHour(7200, 600, 1810, 2300);
    p.chart('compare-rt-chart').dispatchAction({ type: 'dataZoom', startValue: 4000000, endValue: 5000000 });
    for (let i = 0; i < 3; i++) drag(p, 'response-time-chart', 1);
    assert.strictEqual(all(p, ['response-time-chart', 'compare-tp-chart']).join(), 'response-time-chart 1813..2303,compare-tp-chart 1813..2303');
});

test('F-193: a row\'s chart of a request seen in one window only is as long as the run', () => {
    const p = page();
    p.globalChartData.perSamplerSeries.Late.responseTime = p.globalChartData.timestamps.map((t, i) => (i === 100 ? 900 : null));
    p.chartGranularity = 30000;
    p.initDetailChart('responseTime', 'Late', 'row-response-time');
    const extent = p.chart('row-response-time').getModel().getComponent('xAxis', 0).axis.scale.getExtent();
    assert.deepStrictEqual(Array.from(extent), [START, second(300)], 'the axis is ' + Math.round((extent[1] - extent[0]) / 1000) + ' s long');
});

run(tests);
