/**
 * What linked charts hand each other is an instant (F-752, F-747).
 *
 * ECharts hands a hover on by place, the 40th point of the first line. Where the first request had no sample the other
 * charts stayed silent (30 of 40 seconds of a run whose first request ran every fourth second), at a coarser step the
 * box opened beside its line, and on the Errors tab a response code opened the box of an unrelated request.
 *
 * ECharts draws no hover box outside a browser. What is read here is what decides it: the instant each chart is pointed
 * at, and the place and the values it asks its box for.
 */
'use strict';

const assert = require('assert');
const { chartPage, runOf, pointedAt, pointAt, run } = require('./chart-page');

const START = Date.UTC(2026, 11, 22, 3, 40, 0);
const second = (i) => START + i * 1000;

/** The Timeline's lines over 90 s in which the first request runs every fourth second only, or when `browse` says. */
function timeline(granularity, browse) {
    const page = chartPage(runOf(START, 90, {
        Browse: browse || ((i) => (i % 4 === 0 ? 100 : null)), Checkout: () => 700, Login: () => 300, Search: () => 200
    }));
    page.chartGranularity = granularity || 1000;
    page.initResponseTimeChart(page.globalChartData);
    page.initThroughputChart(page.globalChartData);
    page.initErrorRateChart(page.globalChartData);
    page.initBytesThroughputChart(page.globalChartData);
    page.setTruncationNote = page.appendTruncationNote = () => { };
    page.globalChartData.responseCodes = { 200: page.globalChartData.timestamps.map(() => 3), 503: page.globalChartData.timestamps.map((t, i) => (i % 7 ? null : 1)) };
    page.initResponseCodesChart(page.globalChartData);
    page.initScatterChart(page.globalChartData);
    page.initHeatmapChart(page.globalChartData);
    page.connectCharts();
    return page;
}
const FOLLOW = ['throughput-chart', 'error-rate-chart', 'bytes-throughput-chart', 'response-codes-chart'];

/** The hover boxes a chart is asked to open from here on: where, and at which instant. */
function boxesOf(chart) {
    const boxes = [];
    chart.on('showtip', (e) => {
        const axis = e.dataByCoordSys && e.dataByCoordSys[0].dataByAxis[0];
        boxes.push({ x: e.x, at: axis ? axis.value : null, lines: axis ? axis.seriesDataIndices.length : 0 });
    });
    return boxes;
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('F-752: every chart follows at every second, the first request\'s silent ones too', () => {
    const page = timeline();
    const silent = [];
    for (let i = 20; i < 60; i++) {
        pointAt(page.chart('response-time-chart'), second(i));
        assert.strictEqual(pointedAt(page.chart('response-time-chart')), second(i), 'the chart pointed at');
        for (const id of FOLLOW) if (pointedAt(page.chart(id)) !== second(i)) silent.push(id + ' at ' + i + ' s');
    }
    assert.strictEqual(silent.length, 0, silent.length + ' of 160 did not follow, the first: ' + silent[0]);
});

test('F-752: at 10 s the box opens at its own chart\'s instant, not beside it', () => {
    // the first request runs from 30 s on, so its 50 s is the third point of its line and the sixth of the others'
    const page = timeline(10000, (i) => (i >= 30 ? 100 : null));
    const boxes = {};
    FOLLOW.forEach((id) => { boxes[id] = boxesOf(page.chart(id)); });
    for (const at of [20, 50]) {
        pointAt(page.chart('response-time-chart'), second(at));
        for (const id of FOLLOW) {
            const box = boxes[id][boxes[id].length - 1];
            assert.ok(box, id + ' opened no box');
            assert.strictEqual(box.at, second(at), id);
            const beside = Math.abs(Math.round(box.x - page.chart(id).convertToPixel({ xAxisIndex: 0 }, second(at))));
            assert.strictEqual(beside, 0, id + ': the box is ' + beside + ' px beside its line');
        }
    }
});

test('F-752: the Compare tab\'s two charts point at the same time since the start', () => {
    const data = runOf(START, 60, { Browse: (i) => (i % 5 === 0 ? 100 : null), Login: () => 300 });
    data.baseline = runOf(START - 3600000, 80, { Browse: (i) => (i % 3 === 0 ? 100 : null), Login: () => 200 });
    data.hasComparison = true;
    // a request is counted in the second it starts and timed in the one it ends
    data.perSamplerSeries.Browse.throughput = data.timestamps.map((t, i) => (i % 5 === 4 ? 1 : null));
    const page = chartPage(data);
    page.initCompareRTChart(data);
    page.initCompareTPChart(data);
    page.connectCharts();
    const boxes = boxesOf(page.chart('compare-tp-chart'));
    for (const elapsed of [7000, 30000, 72000]) {
        pointAt(page.chart('compare-rt-chart'), elapsed);
        assert.strictEqual(pointedAt(page.chart('compare-tp-chart')), elapsed);
        const beside = Math.abs(Math.round(boxes[boxes.length - 1].x - page.chart('compare-tp-chart').convertToPixel({ xAxisIndex: 0 }, elapsed)));
        assert.strictEqual(beside, 0, 'at ' + elapsed + ' ms the box is ' + beside + ' px beside its line');
    }
});

test('F-752: a Server row whose first instance has no reading for 20 s follows there too', () => {
    const page = timeline();
    const row = (id, from) => {
        const chart = page.createChart(page.getElement(id));
        chart.group = page.serverChartGroup;
        const line = (first) => ({ type: 'line', data: Array.from({ length: 90 }, (_, i) => [second(i), i]).filter((p, i) => i >= first) });
        chart.setOption({
            tooltip: { trigger: 'axis' }, yAxis: { type: 'value' }, series: [line(from), line(0)],
            xAxis: page.window.WIR.serverKpis._serverTimeAxis(chart, 90000, { min: START, max: second(89) })
        });
        return chart;
    };
    const cpu = row('serverChart-cpu', 0);
    const lag = row('serverChart-lag', 20);
    page.echarts.connect(page.serverChartGroup);
    const boxes = boxesOf(lag);
    for (const at of [5, 40]) {
        pointAt(cpu, second(at));
        const beside = Math.abs(Math.round(boxes[boxes.length - 1].x - lag.convertToPixel({ xAxisIndex: 0 }, second(at))));
        assert.strictEqual(beside, 0, 'at ' + at + ' s the box is ' + beside + ' px beside its line');
    }
});

test('the mouse off the plot takes the pointer of the others away too', () => {
    const page = timeline();
    pointAt(page.chart('response-time-chart'), second(24));
    assert.strictEqual(pointedAt(page.chart('throughput-chart')), second(24));
    page.chart('response-time-chart').dispatchAction({ type: 'updateAxisPointer', currTrigger: 'leave' });
    for (const id of ['response-time-chart'].concat(FOLLOW)) assert.strictEqual(pointedAt(page.chart(id)), null, id);
});

/* What FEATURES.md and Tutorial 03 say of a hover. */
test('a hover on a line opens a box on the line charts and the Response Codes, and none on a chart of single items', () => {
    const page = timeline();
    const data = page.globalChartData;
    data.errorRecords = [10, 40, 70].map((i) => ({ timestamp: second(i), code: '503', sampler: 'Search' }));
    page.getFilteredErrorRecords = () => data.errorRecords;
    page.initErrorTimelineChart(data);
    page.connectCharts();
    const items = ['heatmap-chart', 'scatter-chart', 'error-timeline-chart'];
    const boxes = {};
    FOLLOW.concat(items).forEach((id) => { boxes[id] = boxesOf(page.chart(id)); });
    pointAt(page.chart('response-time-chart'), second(40));
    const open = Object.keys(boxes).filter((id) => boxes[id].some((b) => b.lines > 0));
    assert.deepStrictEqual(open, FOLLOW);
    for (const id of items) {
        assert.strictEqual(page.chart(id).getOption().tooltip[0].trigger, 'item', id);
        FOLLOW.forEach((line) => { boxes[line].length = 0; });
        pointAt(page.chart(id), id === 'heatmap-chart' ? 30 : second(30));
        assert.deepStrictEqual(FOLLOW.filter((line) => boxes[line].length), [], 'a hover on ' + id + ' opened a box');
    }
});

test('F-747: an item pointed at opens no box in another chart', () => {
    const page = timeline();
    const seen = [];
    for (const id of ['scatter-chart', 'response-time-chart']) {
        page.chart(id).on('showtip', () => seen.push(id));
        page.chart(id).on('highlight', () => seen.push(id + ' lit'));
    }
    // what ECharts' hover box asks for when the mouse is on a cell
    page.chart('heatmap-chart').dispatchAction({ type: 'showTip', seriesIndex: 0, dataIndex: 50 });
    page.chart('heatmap-chart').dispatchAction({ type: 'highlight', seriesIndex: 0, dataIndex: 50 });
    assert.deepStrictEqual(seen, [], 'a heatmap cell opened ' + seen.join(', '));
});

test('F-747: a response code is linked with no request; a legend click on the Error Timeline still reaches the lines', () => {
    const page = timeline();
    const data = page.globalChartData;
    data.errorRecords = [0, 1, 2, 3].map((i) => ({ timestamp: second(i), code: i % 2 ? '404' : '503', sampler: i % 2 ? 'Checkout' : 'Search' }));
    page.getFilteredErrorRecords = () => data.errorRecords;
    page.setTruncationNote = page.appendTruncationNote = () => { };
    page.getErrorSamplerCounts = () => ({ map: { Checkout: 15, Search: 9 }, full: true });
    page.initErrorBySamplerChart(data);
    page.initErrorTimelineChart(data);
    const codes = page.createChart(page.getElement('error-by-type-chart'));
    codes.setOption({ series: [{ type: 'pie', data: [{ name: '404', value: 15 }, { name: '503', value: 9 }] }] });
    page.connectCharts();
    const seen = [];
    for (const id of ['error-by-sampler-chart', 'error-timeline-chart']) page.chart(id).on('showtip', () => seen.push(id));
    codes.dispatchAction({ type: 'showTip', seriesIndex: 0, dataIndex: 0 });
    assert.deepStrictEqual(seen, [], 'pointing at a code opened ' + seen.join(', '));

    page.chart('error-timeline-chart').dispatchAction({ type: 'legendToggleSelect', name: 'Search' });
    assert.strictEqual(page.chart('response-time-chart').getOption().legend[0].selected.Search, false);
});

run(tests);
