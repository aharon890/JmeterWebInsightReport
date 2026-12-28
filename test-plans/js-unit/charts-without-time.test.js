/**
 * A chart whose x axis is no time is treated as none: a zoom of the time charts leaves it as it is, its own zoom leaves
 * them (F-368), and the clock / elapsed toggle writes no time on its labels (F-191).
 *
 * Every client chart sat in one linked group, so a zoom to the first third of the run showed the first third of the
 * Percentiles Comparison's requests; and the toggle gave every one of them the Timeline's label formatter, so request
 * names read "NaN:NaN" and the Error Breakdown's ring threw.
 */
'use strict';

const assert = require('assert');
const { chartPage, runOf, zoomOf, xLabels, run } = require('./chart-page');

const START = Date.UTC(2026, 11, 21, 10, 0, 0);
const NAMES = ['Browse', 'Checkout', 'Login', 'Pay', 'Search', 'Ship'];

/** The Timeline tab of a run of 90 s. */
function timeline() {
    const samplers = {};
    NAMES.forEach((name, i) => { samplers[name] = () => 100 * (i + 1); });
    const page = chartPage(runOf(START, 90, samplers));
    page.initResponseTimeChart(page.globalChartData);
    page.initThroughputChart(page.globalChartData);
    page.initPercentileBarChart(page.globalChartData);
    page.initHeatmapChart(page.globalChartData);
    page.connectCharts();
    return page;
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('F-368: a zoom of a time chart leaves the Percentiles Comparison at all its requests', () => {
    const page = timeline();
    page.chart('response-time-chart').dispatchAction({ type: 'dataZoom', start: 0, end: 33 });
    const shown = zoomOf(page.chart('percentile-bar-chart')).values;
    assert.deepStrictEqual(shown, [0, NAMES.length - 1], 'it shows requests ' + shown.join(' to ') + ' of 0 to 5');
    assert.deepStrictEqual(zoomOf(page.chart('throughput-chart')).share.map(Math.round), [0, 33], 'and the time charts follow');
});

test('F-368: the Percentiles Comparison\'s own slider moves that chart alone', () => {
    const page = timeline();
    page.chart('percentile-bar-chart').dispatchAction({ type: 'dataZoom', start: 60, end: 100 });
    assert.deepStrictEqual(zoomOf(page.chart('percentile-bar-chart')).values, [3, 5]);
    for (const id of ['response-time-chart', 'throughput-chart', 'heatmap-chart']) {
        assert.deepStrictEqual(zoomOf(page.chart(id)).share, [0, 100], id + ' moved');
    }
});

test('F-191: after a click on Elapsed the request names stay, and each time axis reads as WIR draws it in that mode', () => {
    const page = timeline();
    const names = xLabels(page.chart('percentile-bar-chart'));
    assert.deepStrictEqual(Array.from(names), NAMES);
    page.toggleTimeMode();
    const after = Array.from(xLabels(page.chart('percentile-bar-chart')));
    assert.deepStrictEqual(after, NAMES, 'the request names read ' + after.join(' '));
    for (const id of ['response-time-chart', 'heatmap-chart']) {
        const toggled = Array.from(xLabels(page.chart(id)));
        assert.ok(toggled.length > 3 && toggled.every((l) => /^\d+:\d\d$/.test(l)), id + ' after the click: ' + toggled.join(' '));
        const again = timeline();
        again.timeDisplayMode = 'timer';
        again.initHeatmapChart(again.globalChartData);
        again.initResponseTimeChart(again.globalChartData);
        assert.deepStrictEqual(toggled, Array.from(xLabels(again.chart(id))), id + ': as drawn anew in that mode');
    }
    page.toggleTimeMode();
    const clock = Array.from(xLabels(page.chart('heatmap-chart')));
    assert.ok(clock.every((l) => /^10:0\d:\d\d$/.test(l)), 'and back: ' + clock.join(' '));
});

test('F-191: a chart with no axis at all is left alone by the toggle', () => {
    const page = timeline();
    const ring = page.createChart(page.getElement('error-by-type-chart'));
    ring.setOption({ series: [{ type: 'pie', data: [{ name: '404', value: 3 }, { name: '503', value: 1 }] }] });
    page.toggleTimeMode();
    assert.ok(!(ring.getOption().xAxis || []).length, 'the ring was given a time axis');
    ring.resize();
});

run(tests);
