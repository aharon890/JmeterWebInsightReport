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
    return { style: { pointerEvents: 'none' }, scrollTop: 0, scrollHeight: lines * 20, clientHeight: Math.min(lines * 20, 384),
        getAttribute: (k) => (k in attributes ? attributes[k] : null), setAttribute: (k, v) => { attributes[k] = String(v); },
        removeAttribute: (k) => { delete attributes[k]; } };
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
        return !(tip.confine === true && !tip.enterable && tip.className === 'wir-hover-box');
    });
    assert.strictEqual(page.chartInstances.length, 12);
    assert.strictEqual(loose.length, 0, loose.length + ' of 12 charts have a box that can leave the chart, or that takes the mouse from it');
    assert.ok(/\.wir-hover-box\s*\{[^}]*max-height:[^}]*overflow-y:\s*auto;/.test(read('css/report.css')),
        'report.css gives the box no height to scroll in');
    assert.strictEqual(page.chart('heatmap-chart').getOption().tooltip[0].position([0, 0], linesAt(1), box(3)), 'top', 'the heatmap\'s box stays above its cell');
});

test('F-742: a Server chart\'s box, which hangs on the page, is no higher than its chart lets the others be', () => {
    const css = read('css/report.css');
    const px = (rule) => Number((new RegExp('(?:^|\\n)' + rule.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '\\s*\\{[^}]*height:\\s*(\\d+)px').exec(css) || [])[1]);
    for (const chart of ['.wir-server-chart', '.wir-instance-chart']) {
        assert.ok(px('body > .wir-hover-box') <= px(chart) - 16, 'the box may be ' + px('body > .wir-hover-box') + ' px high, ' + chart + ' is ' + px(chart));
    }
});

test('F-742: a list that has to scroll says how, a short one says nothing, and both let the mouse through to the chart', () => {
    const tip = {};
    chartPage(runOf(0, 2, {})).keepHoverBoxInChart(tip);
    const short = box(6), long = box(42);
    assert.strictEqual(tip.position([0, 0], linesAt(1), short), undefined, 'ECharts places it beside the pointer');
    tip.position([0, 0], linesAt(1), long);
    const says = (b) => b.getAttribute('data-wir-scrolls') !== null;
    assert.deepStrictEqual([says(short), says(long)], [false, true]);
    assert.deepStrictEqual([short.style.pointerEvents, long.style.pointerEvents], ['none', 'none']);
    long.scrollHeight = long.clientHeight;   // the same element with a shorter list
    tip.position([0, 0], linesAt(2), long);
    assert.strictEqual(says(long), false);
    assert.ok(/\.wir-hover-box\[data-wir-scrolls\]::after\s*\{[^}]*content:\s*'Shift \+ wheel scrolls this list';/.test(read('css/report.css')),
        'report.css says nothing about Shift and the wheel');
});

test('F-742: Shift and the wheel scroll a long list; the wheel alone, a short list and a closed box leave it to the chart', () => {
    const page = chartPage(runOf(0, 2, {}));
    const listeners = [];
    const el = { addEventListener: (type, fn, options) => listeners.push({ type, fn, options }) };
    const chart = {};
    page.echarts.getInstanceByDom = (asked) => (asked === el ? chart : null);
    page.scrollBoxWithShift(el);
    page.scrollBoxWithShift(el);   // the chart drawn anew in the same element
    assert.deepStrictEqual(listeners.map((l) => [l.type, l.options.capture, l.options.passive]), [['wheel', true, false]]);
    const wheel = (event) => {
        let taken = 0;
        listeners[0].fn({ deltaX: 0, deltaY: 0, preventDefault: () => taken++, stopPropagation: () => taken++, ...event });
        return taken;
    };
    assert.strictEqual(wheel({ shiftKey: true, deltaY: 100 }), 0, 'no box yet');
    chart.__wirHoverBox = box(42);
    assert.strictEqual(wheel({ deltaY: 100 }), 0, 'the wheel alone zooms');
    assert.strictEqual(chart.__wirHoverBox.scrollTop, 0);
    assert.strictEqual(wheel({ shiftKey: true, deltaY: 100 }), 2);
    assert.strictEqual(wheel({ shiftKey: true, deltaX: 50 }), 2, 'a browser that turns the wheel sideways with Shift');
    assert.strictEqual(chart.__wirHoverBox.scrollTop, 150);
    chart.__wirHoverBox.style.visibility = 'hidden';
    assert.strictEqual(wheel({ shiftKey: true, deltaY: 100 }), 0, 'a closed box');
    chart.__wirHoverBox = box(6);
    assert.strictEqual(wheel({ shiftKey: true, deltaY: 100 }), 0, 'a short list');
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

/**
 * Where ECharts puts a box of this size on this chart, for a pointer at x, y: its own placing, over the page's own options. It
 * shows no box outside a browser, so the box is a stand-in that has a size and keeps the place it is given.
 */
function placeOf(chart, size, x, y) {
    const tip = chart.getModel().getComponent('tooltip');
    const view = chart._api.getViewOfComponentModel(tip);
    view._api = { getWidth: () => chart.getWidth(), getHeight: () => chart.getHeight() };
    let place = null;
    view._updatePosition(tip, null, x, y, { el: box(3), getSize: () => size, moveTo: (left, top) => { place = [left, top]; } }, linesAt(1));
    return { left: place[0], top: place[1], right: place[0] + size[0], bottom: place[1] + size[1] };
}
/** The places of the pointer, every 10 px over the chart, at which its box stands outside the chart. */
function outside(chart, size) {
    const out = [];
    assert.ok(chart.getWidth() > 0 && chart.getHeight() > 0, 'a chart with no size has no outside');
    for (let x = 0; x <= chart.getWidth(); x += 10) {
        for (const y of [50, 200, chart.getHeight() - 40]) {
            const at = placeOf(chart, size, x, y);
            assert.ok(isFinite(at.left) && isFinite(at.top), 'the box was put nowhere');
            if (at.left < 0 || at.top < 0 || at.right > chart.getWidth() || at.bottom > chart.getHeight()) out.push([x, y, at.left, at.top]);
        }
    }
    return out;
}

test('F-742, F-755: a box as high as its chart lets it, or with long names, stands inside the chart, wherever the mouse is', () => {
    const data = runOf(Date.UTC(2026, 11, 22), 60, { Login: () => 100 });
    const page = chartPage(data);
    page.initResponseTimeChart(data);
    const chart = page.chart('response-time-chart');
    const out = outside(chart, [260, 384]).concat(outside(chart, [700, 120]));
    assert.strictEqual(out.length, 0, out.length + ' places put it outside; the first, [x, y, left, top]: ' + JSON.stringify(out[0]));
});

test('F-755: a Server chart\'s box with long names starts inside the chart, so inside the window', () => {
    // 518 px is the box of names of 70 characters, and a row's chart is about 620 px wide in a window of 1024
    const start = Date.UTC(2026, 11, 22);
    const page = chartPage(runOf(start, 60, {}), { width: 620, height: 260 });
    const server = page.WIR.serverKpis;
    const row = server.kpisFromDocument({ components: [{ component: 'pods', source: 'metrics' }],
        asserts: [{ id: 'memory', component: 'pods', query: 'memory', reduce: 'max', fail: { gt: 90 } }] })[0];
    row.key = 'r1';
    Object.assign(server._state, { declaredKpis: [row], open: { r1: true }, metrics: {
        window: { start, end: start + 59000 }, sources: [{ id: 'metrics', type: 'prometheus', status: 'OK', stepMillis: 1000 }],
        series: [{ source: 'metrics', query: 'memory', resolvedQuery: 'memory', status: 'OK', coverage: 1, instances: [
            { labels: { pod: 'p'.repeat(70) }, points: Array.from({ length: 60 }, (_, i) => [start + i * 1000, 40]) }] }]
    } });
    page.fillKeepingFocus = () => { };   // the legend under the chart is not looked at
    server.refresh();   // draws the charts of the rows that are open
    const chart = page.chart('serverChart-r1');
    assert.strictEqual(chart.getOption().tooltip[0].appendTo, 'body', 'not the chart whose box hangs on the page');
    const out = outside(chart, [518, 120]);
    assert.strictEqual(out.length, 0, out.length + ' places put it outside; the first, [x, y, left, top]: ' + JSON.stringify(out[0]));
});

/** The Response Time and Throughput charts of 90 s, and what each is asked for from now on. */
function twoCharts() {
    const data = runOf(Date.UTC(2026, 11, 22), 90, { Login: (i) => 100 + i, Search: () => 200 });
    const page = chartPage(data);
    page.initResponseTimeChart(data);
    page.initThroughputChart(data);
    page.connectCharts();
    const asked = [];
    for (const id of ['response-time-chart', 'throughput-chart']) {
        for (const what of ['datazoom', 'hidetip', 'showtip']) {
            page.chart(id).on(what, (e) => asked.push({ id, what, x: e.x, y: e.y }));
        }
        // ECharts opens a box for a movement of the mouse, but not outside a browser: here it is the movement that is seen
        const mouse = page.chart(id).getZr().handler;
        mouse.dispatch = (what, e) => asked.push({ id, what, x: e.zrX, y: e.zrY });
    }
    return { page, asked, seen: (id, what) => asked.filter((a) => a.id === id && a.what === what) };
}
const settled = () => new Promise((done) => setTimeout(done, 30));

test('F-723: a zoom with the mouse at rest closes the old box on every chart, then asks once for the one under the mouse', async () => {
    const { page, asked, seen } = twoCharts();
    const chart = page.chart('response-time-chart');
    chart.getZr().trigger('mousemove', { offsetX: 400, offsetY: 150 });
    chart.dispatchAction({ type: 'dataZoom', start: 20, end: 60 });
    chart.dispatchAction({ type: 'dataZoom', start: 30, end: 50 });
    assert.ok(seen('response-time-chart', 'hidetip').length >= 2 && seen('throughput-chart', 'hidetip').length >= 2, 'a box was left to open again');
    await settled();
    assert.deepStrictEqual(seen('response-time-chart', 'mousemove').map((a) => [a.x, a.y]), [[400, 150]]);
    assert.strictEqual(asked[asked.length - 1].what, 'mousemove', 'asked before the other chart had followed');
    assert.strictEqual(seen('throughput-chart', 'mousemove').length, 0, 'the other chart was asked for the same pixel');
    assert.strictEqual(asked.filter((a) => a.what === 'showtip').length, 0, 'the action showTip closes the linked charts\' boxes');
});

test('F-723: while a button is held a drag is left alone, and the box is asked for when it is let go', async () => {
    const { page, seen } = twoCharts();
    const zr = page.chart('response-time-chart').getZr();
    const press = { offsetX: 400, offsetY: 150, event: { zrX: 400, zrY: 150 } };
    zr.trigger('mousemove', { offsetX: 400, offsetY: 150 });
    zr.trigger('mousedown', press);
    page.chart('response-time-chart').dispatchAction({ type: 'dataZoom', start: 20, end: 60 });
    await settled();
    assert.strictEqual(seen('response-time-chart', 'mousemove').length, 0, 'a movement made up in the middle of a drag');
    zr.trigger('mouseup', press);
    await settled();
    assert.deepStrictEqual(seen('response-time-chart', 'mousemove').map((a) => [a.x, a.y]), [[400, 150]]);
});

test('F-723: with the mouse on no chart a zoom opens no box', async () => {
    const { page, asked } = twoCharts();
    page.chart('response-time-chart').getZr().trigger('mousemove', { offsetX: 400, offsetY: 150 });
    page.chart('response-time-chart').getZr().trigger('globalout', {});
    page.resetTimeRange();
    page.chart('throughput-chart').dispatchAction({ type: 'dataZoom', start: 20, end: 60 });
    await settled();
    assert.deepStrictEqual(asked.filter((e) => e.what === 'showtip' || e.what === 'mousemove'), []);
});

run(tests);
