/**
 * The part of the run a reader zoomed to is kept in one place, and every chart over the run is made with it (F-390, F-398).
 *
 * Each chart kept its own zoom, so a chart made after one opened at the whole run beside a Time Range that named the part:
 * a Samplers row, a tab opened for the first time, and every chart at once after nearly any change in the filter bar. A
 * zoom on such a chart then threw the reader's part away on all of them.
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

test('F-193: a row\'s chart of a request seen in one window only is as long as the run', () => {
    const p = page();
    p.globalChartData.perSamplerSeries.Late.responseTime = p.globalChartData.timestamps.map((t, i) => (i === 100 ? 900 : null));
    p.chartGranularity = 30000;
    p.initDetailChart('responseTime', 'Late', 'row-response-time');
    const extent = p.chart('row-response-time').getModel().getComponent('xAxis', 0).axis.scale.getExtent();
    assert.deepStrictEqual(Array.from(extent), [START, second(300)], 'the axis is ' + Math.round((extent[1] - extent[0]) / 1000) + ' s long');
});

run(tests);
