/**
 * A chart's hover box: on its own chart's level (F-738), whole inside its chart (F-742), and right after a zoom with the
 * mouse at rest (F-723). ECharts draws no box outside a browser: what a reader sees is chart-hover-boxes.spec.ts's, and
 * here is what the page asks ECharts for.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { REPORT_JS } = require('./harness');
const { chartPage, runOf, run } = require('./chart-page');

const STATIC = path.resolve(path.dirname(REPORT_JS), '..');
const read = (file) => fs.readFileSync(path.join(STATIC, file), 'utf8');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('F-738: every element ECharts draws in is a level of its own, so no box leaves it', () => {
    const rule = /\[_echarts_instance_\]\s*\{\s*isolation:\s*isolate;/.test(read('css/report.css'));
    assert.ok(rule, 'report.css has no such rule: a box of level 9999999 lies over a Fullscreen card of 9999');
    assert.ok(read('js/echarts.min.js').includes('"_echarts_instance_"'), 'the shipped ECharts marks its elements with another name');
});

/** A hover box's element with a text of `lines` lines of 20 px in a chart that has room for 384 px. */
function box(lines) {
    const attributes = {};
    return { style: { pointerEvents: 'auto' }, scrollTop: 0, scrollHeight: lines * 20, clientHeight: Math.min(lines * 20, 384),
        getAttribute: (k) => (k in attributes ? attributes[k] : null), setAttribute: (k, v) => { attributes[k] = String(v); } };
}
const linesAt = (time) => [{ axisValue: time, seriesIndex: 0, dataIndex: 3 }];

test('F-742: every chart\'s box is kept inside its chart, the charts of a row and the ones with their own place included', () => {
    const data = runOf(Date.UTC(2026, 11, 22), 60, { Login: () => 100, Search: () => 200 });
    data.baseline = data;
    data.hasComparison = true;
    const page = chartPage(data);
    page.appendTruncationNote = () => { };
    page.initSummaryResponseTimeChart(data);
    ['ResponseTime', 'Throughput', 'ErrorRate', 'BytesThroughput', 'Scatter', 'PercentileBar', 'Heatmap', 'CompareRT', 'CompareTP']
        .forEach((name) => page['init' + name + 'Chart'](data));
    page.initDetailChart('responseTime', 'Login', 'row-1');
    page.initDetailChart('bytes', 'Login', 'row-2');
    const loose = page.chartInstances.filter((chart) => {
        const tip = chart.getOption().tooltip[0];
        return !(tip.confine === true && tip.enterable === true && tip.className === 'wir-hover-box');
    });
    assert.strictEqual(page.chartInstances.length, 12);
    assert.strictEqual(loose.length, 0, loose.length + ' of 12 charts have a box that can leave the chart');
    assert.ok(/\.wir-hover-box\s*\{[^}]*max-height:[^}]*overflow-y:\s*auto;[^}]*overscroll-behavior:\s*contain;/.test(read('css/report.css')),
        'report.css gives the box no height to scroll in');
    assert.strictEqual(page.chart('heatmap-chart').getOption().tooltip[0].position([0, 0], linesAt(1), box(3)), 'top', 'the heatmap\'s box stays above its cell');
});

test('F-742: a list that has to scroll takes the mouse, a short one lets it through to the chart', () => {
    const tip = {};
    chartPage(runOf(0, 2, {})).keepHoverBoxInChart(tip);
    const short = box(6), long = box(42);
    assert.strictEqual(tip.position([0, 0], linesAt(1), short), undefined, 'ECharts places it beside the pointer');
    tip.position([0, 0], linesAt(1), long);
    assert.deepStrictEqual([short.style.pointerEvents, long.style.pointerEvents], ['none', 'auto']);
});

test('F-742: a list scrolled down starts at its top again at another time, and stays where it is at the same one', () => {
    const tip = {};
    chartPage(runOf(0, 2, {})).keepHoverBoxInChart(tip);
    const long = box(42);
    tip.position([0, 0], linesAt(1000), long);
    long.scrollTop = 300;
    tip.position([5, 0], linesAt(1000), long);
    assert.strictEqual(long.scrollTop, 300);
    tip.position([9, 0], linesAt(2000), long);
    assert.strictEqual(long.scrollTop, 0);
});

run(tests);
