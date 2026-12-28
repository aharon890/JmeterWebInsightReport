/**
 * Save PNG and Save SVG save the chart of their card (F-328). The icon inside a chart saved every chart linked with it
 * in one picture: the Timeline's nine, and the Summary's with them once another tab had been opened.
 * docs/Tutorial/11-Export-Integration.md: "saves the chart of that card, and that chart alone".
 *
 * Node draws no PNG: the picture itself, its size and its colours are advanced-interactions.spec.ts and
 * asserts-charts.spec.ts.
 *
 * Run: node test-plans/js-unit/chart-save.test.js
 */
'use strict';

const assert = require('assert');
const { reportPage, runOf, run } = require('./chart-page');

const START = Date.UTC(2026, 0, 1, 10, 0, 0);
const SUMMARY = ['summary-response-time-chart'];
const TIMELINE = ['response-time-chart', 'throughput-chart', 'error-rate-chart', 'bytes-throughput-chart', 'connect-latency-chart',
    'response-codes-chart', 'percentile-bar-chart', 'scatter-chart', 'heatmap-chart'];
const OTHERS = ['error-timeline-chart', 'compare-rt-chart', 'compare-tp-chart'];

function openPage() {
    const data = runOf(START, 60, { Login: (i) => 100 + i, Search: (i) => (i % 2 ? 600 : null) });
    data.errorRecords = [{ timestamp: START + 5000, sampler: 'Search', code: '500' }];
    const page = reportPage(data);
    page.toasts = [];
    page.showToast = (text) => page.toasts.push(text);
    return page;
}
const button = (page, id, text) => page.document.getElementById(id).closest('.report-section')
    .querySelectorAll('button').find((b) => b.textContent === text);

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('every card that saved its chart has Save PNG and Save SVG before Fullscreen', () => {
    const page = openPage();
    for (const id of [...SUMMARY, ...TIMELINE, ...OTHERS]) {
        const texts = page.document.getElementById(id).closest('.report-section').querySelector('.chart-section-header')
            .querySelectorAll('.chart-header-actions button').map((b) => b.textContent);
        assert.deepStrictEqual(texts.slice(-3), ['Save PNG', 'Save SVG', 'Fullscreen'], id);
    }
});

test('Save PNG saves that chart alone, at twice its size, on the card\'s colour (F-328)', () => {
    const page = openPage(), data = page.globalChartData;
    page.initSummaryResponseTimeChart(data);
    page.initResponseTimeChart(data);
    page.initThroughputChart(data);
    page.initScatterChart(data);
    page.connectCharts();
    for (const id of [...SUMMARY, 'response-time-chart', 'throughput-chart', 'scatter-chart']) {
        const chart = page.chart(id), asked = [];
        chart.getDataURL = (how) => { asked.push(how); return 'data:' + id; };
        chart.getConnectedDataURL = () => assert.fail('all linked charts in one picture');
        page.document.downloads.length = 0;
        button(page, id, 'Save PNG').click();
        assert.deepStrictEqual(asked.map((a) => ({ ...a })), [{ type: 'png', pixelRatio: 2, backgroundColor: 'rgb(255, 255, 255)' }], id);
        assert.deepStrictEqual(page.document.downloads.map((d) => ({ ...d })), [{ name: 'echarts.png', href: 'data:' + id }]);
    }
});

test('Save SVG saves the chart of its card', () => {
    const page = openPage(), saved = [];
    page.initResponseTimeChart(page.globalChartData);
    page.initThroughputChart(page.globalChartData);
    page.exportChartAsSvg = (chart) => saved.push(chart);
    button(page, 'throughput-chart', 'Save SVG').click();
    assert.deepStrictEqual(saved.map((c) => c.getDom().id), ['throughput-chart']);
});

test('no chart has a second Save inside it', () => {
    const page = openPage(), data = page.globalChartData;
    ['initSummaryResponseTimeChart', 'initResponseTimeChart', 'initThroughputChart', 'initPercentileBarChart', 'initScatterChart', 'initHeatmapChart']
        .forEach((init) => page[init](data));
    for (const id of [...SUMMARY, 'response-time-chart', 'throughput-chart', 'percentile-bar-chart', 'scatter-chart', 'heatmap-chart']) {
        assert.ok(page.chart(id), id + ' was not drawn');
        assert.ok(!page.chart(id).getModel().getComponent('toolbox'), id);
    }
});

test('with no chart on the card, the button says that there is none', () => {
    const page = openPage();
    button(page, 'heatmap-chart', 'Save PNG').click();
    button(page, 'heatmap-chart', 'Save SVG').click();
    assert.deepStrictEqual(page.toasts, ['There is no chart to save', 'There is no chart to save']);
    assert.deepStrictEqual(page.document.downloads, []);
});

run(tests);
