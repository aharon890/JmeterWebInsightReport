/**
 * Stacked charts stack what happened in one window (F-210). ECharts stacks by a point's place in its series, so at a step
 * above 1 s, where each series held only its own windows, a response code stood on another window's bars: 7 of 48 bars of a
 * 6-minute run at its default 10 s.
 */
'use strict';

const assert = require('assert');
const { chartPage, runOf, run } = require('./chart-page');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const START = Date.UTC(2026, 11, 22);

/** What is drawn where it should not be: each bar or area point must start at the sum of those below it in its own window. */
function misplaced(chart) {
    const top = {};
    const wrong = [];
    let seen = 0;
    chart.getModel().getSeries().forEach((s) => {
        const data = s.getData();
        const over = data.getCalculationInfo('stackedOverDimension');
        data.each((i) => {
            const time = data.get('x', i), value = data.get('y', i);
            if (isNaN(value)) return;
            seen++;
            const base = isNaN(data.get(over, i)) ? 0 : data.get(over, i);
            if (Math.abs(base - (top[time] || 0)) > 1e-9) wrong.push(s.name + ' at ' + (time - START) / 1000 + ' s: from ' + base + ', not ' + (top[time] || 0));
            top[time] = (top[time] || 0) + value;
        });
    });
    return { seen, wrong };
}

/** Two minutes: 200 all the time, 404 in the second half minute only, 503 in the last 30 s, a pause from 50 to 70 s. */
function codes() {
    const data = runOf(START, 120, { Search: () => 100 });
    const keep = (i) => i < 50 || i >= 70;
    data.timestamps = data.timestamps.filter((_, i) => keep(i));
    const over = (from, to) => Array.from({ length: 120 }, (_, i) => (i >= from && i < to ? 1 : null)).filter((_, i) => keep(i));
    data.responseCodes = { 200: over(0, 120), 404: over(30, 60), 503: over(90, 120) };
    return data;
}

for (const step of [1000, 10000, 60000]) {
    test('F-210: at ' + step / 1000 + ' s every bar stands on the bars of its own window', () => {
        const page = chartPage(codes());
        page.appendTruncationNote = () => { };
        page.setTruncationNote = () => { };
        page.chartGranularity = step;
        page.initResponseCodesChart(page.globalChartData);
        const { seen, wrong } = misplaced(page.chart('response-codes-chart'));
        assert.ok(seen > 3, 'drawn ' + seen);
        assert.strictEqual(wrong.length, 0, wrong.length + ' of ' + seen + ' bars misplaced: ' + wrong[0]);
    });
}

test('F-210: the parts of a response time stand on the parts of their own window', () => {
    const data = runOf(START, 120, { Search: () => 100 });
    const part = (value, from) => data.timestamps.map((_, i) => (i >= from ? value : null));
    Object.assign(data.perSamplerSeries.Search, { connectTime: part(10, 60), latency: part(40, 0), responseTime: part(100, 0) });
    const page = chartPage(data);
    page.chartGranularity = 10000;
    page.initConnectLatencyChart(data);
    const { seen, wrong } = misplaced(page.chart('connect-latency-chart'));
    assert.strictEqual(seen, 6 + 12 + 12);
    assert.strictEqual(wrong.length, 0, wrong.length + ' of ' + seen + ' points misplaced: ' + wrong[0]);
});

test('a window without a code is not named in the hover box, and a line of a request still joins across its gap', () => {
    const page = chartPage(codes());
    page.setTruncationNote = () => { };
    page.chartGranularity = 10000;
    page.initResponseCodesChart(page.globalChartData);
    const text = page.chart('response-codes-chart').getOption().tooltip[0].formatter([
        { value: [START, 1], marker: '', seriesName: '200' }, { value: [START, null], marker: '', seriesName: '404' }]);
    assert.ok(/200: <b>1<\/b>/.test(text) && !/404/.test(text), text);
    const gap = page.zipTimeSeries([0, 10000, 20000], [5, null, 7], { mode: 'avg' });
    assert.deepStrictEqual(Array.from(gap, (p) => Array.from(p)), [[0, 5], [20000, 7]]);
});

run(tests);
