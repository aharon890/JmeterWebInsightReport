/**
 * A point with no neighbour is a dot on every chart that draws lines (F-195). At 1 s, what a run under 5 minutes opens at, a
 * request seen less often than every second had neither line nor dot on the Summary and Timeline charts: an empty chart
 * over an axis scaled to it. So had a request seen once on the Compare tab, whose lines join. JMeter's charts draw such a point as a dot.
 */
'use strict';

const assert = require('assert');
const { chartPage, runOf, run } = require('./chart-page');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const START = Date.UTC(2026, 11, 22);
/** Search is seen every second; Checkout every third one, so each of its 20 points stands alone. */
const smoke = (seconds) => runOf(START, seconds, { Search: () => 200, Checkout: (i) => (i % 3 === 0 ? 700 : null) });

/** How many points of each of a chart's series are drawn as a mark of their own. */
function dots(chart) {
    const out = {};
    chart.getModel().getSeries().forEach((s) => {
        const data = s.getData();
        let n = 0;
        data.each((i) => {
            const mark = data.getItemGraphicEl(i);
            if (mark && mark.childAt(0) && data.getItemVisual(i, 'symbol') === 'circle') n++;
        });
        out[s.name] = n;
    });
    return out;
}

test('F-195: a request seen every third second is 20 dots a minute on every line chart, and a joined line has none', () => {
    const data = smoke(60);
    const page = chartPage(data);
    page.appendTruncationNote = () => { };
    const wrong = [];
    for (const [init, id] of [['initSummaryResponseTimeChart', 'summary-response-time-chart'], ['initResponseTimeChart', 'response-time-chart'],
        ['initThroughputChart', 'throughput-chart'], ['initErrorRateChart', 'error-rate-chart']]) {
        page[init](data);
        const seen = dots(page.chart(id));
        if (seen.Checkout !== 20 || seen.Search !== 0) wrong.push(id + ' ' + JSON.stringify(seen));
    }
    page.initBytesThroughputChart(data);
    const bytes = dots(page.chart('bytes-throughput-chart'));
    Object.keys(bytes).filter((n) => /Checkout/.test(n)).forEach((n) => { if (bytes[n] !== 20) wrong.push('bytes ' + JSON.stringify(bytes)); });
    page.initDetailChart('bytes', 'Checkout', 'row');
    const row = dots(page.chart('row'));
    if (!Object.values(row).length || Object.values(row).some((n) => n !== 20)) wrong.push('a row\'s Bytes ' + JSON.stringify(row));
    assert.deepStrictEqual(wrong, []);
});

test('F-195: a request seen once is a dot on the Compare tab, in both runs', () => {
    const once = () => runOf(START, 60, { Search: () => 200, Checkout: (i) => (i === 30 ? 700 : null) });
    const data = once();
    data.baseline = once();
    data.hasComparison = true;
    const page = chartPage(data);
    page.initCompareRTChart(data);
    const chart = page.chartInstances[0];
    const seen = dots(chart);
    assert.deepStrictEqual([seen['Checkout (Current)'], seen['Checkout (Baseline)'], seen['Search (Current)']], [1, 1, 0]);
});

test('F-195: a dot keeps its value for whoever reads the chart, and the axis still reaches it', () => {
    const data = smoke(60);
    const page = chartPage(data);
    page.initResponseTimeChart(data);
    const series = page.chart('response-time-chart').getOption().series;
    assert.strictEqual(page.getMaxFromSeries(series), 700);
});

test('a run with more lone points than a chart redraws quickly has no dots, so a long run is no slower', () => {
    const page = chartPage(smoke(60));
    const points = (n) => Array.from({ length: n }, (_, i) => [i, i % 2 ? null : 5]);
    const line = (n) => ({ type: 'line', symbol: 'none', data: points(n) });
    const marked = (o) => o.series.map((s) => s.data.filter((p) => p.symbol).length);
    assert.deepStrictEqual(marked(page.withLonePoints({ series: [line(10000), line(10000)] })), [5000, 5000]);
    assert.deepStrictEqual(marked(page.withLonePoints({ series: [line(10000), line(10002)] })), [0, 0]);
});

run(tests);
