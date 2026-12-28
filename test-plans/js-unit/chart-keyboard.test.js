/**
 * The charts with the keyboard and for a screen reader (F-297): each is one stop of the Tab key with a name and its keys
 * told; Left and Right go over its values, + and - zoom it, Up and Down go over its legend. The keys do what the mouse
 * does through the same actions, so the zoom kept, the Time Range and the linked charts follow (charts-keep-the-zoom,
 * charts-linked-by-time). docs/Tutorial/03-Timeline-Tab.md: "With the keyboard". Its name says what it shows (F-292).
 *
 * ECharts opens no hover box outside a browser: read here is where it is asked for. What it says on the page is
 * keyboard.spec.ts.
 *
 * Run: node test-plans/js-unit/chart-keyboard.test.js
 */
'use strict';

const assert = require('assert');
const { reportPage, runOf, zoomOf, run } = require('./chart-page');

const START = Date.UTC(2026, 0, 1, 10, 0, 0);
const OVER_TIME = { 'summary-response-time-chart': 'initSummaryResponseTimeChart', 'response-time-chart': 'initResponseTimeChart', 'throughput-chart': 'initThroughputChart',
    'error-rate-chart': 'initErrorRateChart', 'bytes-throughput-chart': 'initBytesThroughputChart', 'scatter-chart': 'initScatterChart', 'heatmap-chart': 'initHeatmapChart' };
const LINES = 'Left and right: the values. Up and down: a line, Enter hides or shows it. + and -: zoom, Shift+left and right move it, 0: the whole run. Escape: close.';
const VALUES = 'Left and right: the values. Escape: close.';

/** A page with every chart of a minute in which Login ran every second and Search every other one. */
function openPage(more) {
    const data = runOf(START, 60, { Login: (i) => 100 + i, Search: (i) => (i % 2 ? 600 : null), ...more });
    data.responseTimeDistribution = { binLabels: ['0-100', '100-200', '200-300'], perSampler: { Login: [0, 60, 0] } };
    data.meanResponseTimes = data.perSamplerSeries.Login.responseTime;
    data.errorRecords = [{ timestamp: START + 5000, sampler: 'Search', code: '500' }, { timestamp: START + 9000, sampler: 'Login', code: '404' }];
    const page = reportPage(data);
    page.showToast = () => { };
    Object.values(OVER_TIME).concat('initPercentileBarChart', 'initErrorBreakdownCharts').forEach((init) => page[init](data));
    page.connectCharts();
    if (page.nameChartButtons) page.nameChartButtons();   // as the page does when it opens
    page.said = () => page.document.getElementById('chartSays').textContent;
    return page;
}

/** The chart's element with the keyboard on it, and where its hover box was asked for: a place on its axis, or a mark. */
function on(page, id) {
    const chart = page.chart(id), el = page.document.getElementById(id), asked = [];
    chart.on('showtip', (e) => asked.push(e.x == null ? [e.seriesIndex, e.dataIndex] : Math.round(chart.convertFromPixel({ xAxisIndex: 0 }, e.x))));
    el.focus();
    return { el, chart, asked, press: (...keys) => { keys.forEach((k) => assert.strictEqual(el.press(k), false, k + ' is still the browser\'s')); return asked[asked.length - 1]; } };
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('every chart is a stop of the Tab key with its card\'s name, and its keys are told and shown', () => {
    const page = openPage();
    const names = { 'summary-response-time-chart': 'Response Time Over Time', 'response-time-chart': 'Response Time Over Time', 'throughput-chart': 'Throughput Over Time',
        'scatter-chart': 'Response Time Scatter Plot', 'percentile-bar-chart': 'Response Time Percentiles Comparison', 'heatmap-chart': 'Response Time Heatmap',
        'error-by-type-chart': 'Error Breakdown, By Response Code', 'error-by-sampler-chart': 'Error Breakdown, By Sampler', 'error-timeline-chart': 'Error Timeline' };
    for (const [id, name] of Object.entries(names)) {
        const el = page.document.getElementById(id);
        assert.deepStrictEqual([el.tabIndex, el.getAttribute('role'), el.getAttribute('aria-roledescription')], [0, 'application', 'chart'], id);
        assert.strictEqual(el.getAttribute('aria-label').slice(0, name.length + 2), name + ', ', id);
        assert.strictEqual(page.document.getElementById(el.getAttribute('aria-describedby')).textContent, el.getAttribute('data-keys'), id);
    }
    const keys = (id) => page.document.getElementById(id).getAttribute('data-keys');
    assert.strictEqual(keys('throughput-chart'), LINES);
    assert.strictEqual(keys('error-by-type-chart'), VALUES);
    assert.strictEqual(keys('percentile-bar-chart'), LINES.replace('a line', 'an entry of the legend').replace('the whole run', 'all of it'));
    assert.strictEqual(keys('heatmap-chart'), LINES.replace(' Up and down: a line, Enter hides or shows it.', ''));
});

test('a chart\'s name says what it is, its range and its lines, and changes with them (F-292)', () => {
    const page = openPage({ Cart: () => 5, Pay: () => 6, 'Log out': () => 7 }), name = (id) => page.document.getElementById(id).getAttribute('aria-label');
    const lines = '6 lines: Login, Search, Cart, Pay, Log out and 1 more';
    assert.strictEqual(name('response-time-chart'), 'Response Time Over Time, line chart, 10:00:00 to 10:00:59, ' + lines);
    assert.strictEqual(name('scatter-chart'), 'Response Time Scatter Plot, 10:00:00 to 10:00:59, 5 series: Login, Search, Cart, Pay, Log out', 'its title says what it is');
    assert.strictEqual(name('heatmap-chart'), 'Response Time Heatmap, 10:00:00 to 10:00:59');
    assert.strictEqual(name('percentile-bar-chart'), 'Response Time Percentiles Comparison, bar chart, Login to Log out, 5 series: P50, P90, P95, P99, Max');
    assert.match(name('error-by-type-chart'), /^Error Breakdown, By Response Code, pie chart, 2 slices: 404.*, 500/);
    assert.strictEqual(name('error-by-sampler-chart'), 'Error Breakdown, By Sampler, bar chart, Search to Login');

    const { el, press } = on(page, 'throughput-chart'), before = name('throughput-chart');
    press('+', 'ArrowDown', 'Enter');
    assert.strictEqual(name('response-time-chart'), 'Response Time Over Time, line chart, 10:00:08 to 10:00:50, 5 of 6 lines: Search, Cart, Pay, Log out, Max Active Threads');
    assert.strictEqual(name('throughput-chart'), before, 'a name that changes under the reader would be read out over the answer to the key');
    page.document.querySelector('.tab-btn').focus();
    assert.match(name('throughput-chart'), /10:00:08 to 10:00:50, 4 of 5 lines: Search/);
    page.toggleTimeMode();
    assert.match(name('response-time-chart'), /line chart, 0:08 to 0:50, /);
    assert.strictEqual(el.getAttribute('title'), null, 'no second description');
});

test('a row\'s chart is called by its request and what it shows', async () => {
    const page = openPage(), row = page.document.querySelector('#samplerTable tbody tr');
    row.setAttribute('data-sampler', 'Login');
    page.toggleSamplerDetail(row);
    await page.settled();
    const charts = page.document.querySelectorAll('.detail-chart-container');
    assert.deepStrictEqual(charts.map((el) => el.getAttribute('aria-label')), ['Login, Response Time Distribution, bar chart, 0-100 to 200-300',
        'Login, Response Time Over Time, line chart, 10:00:00 to 10:00:59', 'Login, Bytes (Received / Sent), line chart, 10:00:00 to 10:00:59, 2 lines: Received, Sent']);
    assert.deepStrictEqual(charts.map((el) => el.getAttribute('data-keys')),
        [VALUES, LINES.replace(' Up and down: a line, Enter hides or shows it.', ''), LINES]);
});

test('Left, Right, Home and End go over every value: a time of the lines, a bar', () => {
    const page = openPage();
    for (const [id, places] of [['summary-response-time-chart', 60], ['bytes-throughput-chart', 60], ['percentile-bar-chart', 2], ['error-by-sampler-chart', 2]]) {
        const { asked, press } = on(page, id), at = (i) => (places === 60 ? START + i * 1000 : i);
        const near = (got, i) => assert.ok(Math.abs(got - at(i)) < 500, id + ': ' + got + ' is not value ' + i);
        for (let i = 0; i < places; i++) near(press('ArrowRight'), i);
        near(press('ArrowRight'), places - 1);
        near(press('ArrowLeft'), places - 2);
        near(press('Home'), 0);
        near(press('ArrowLeft'), 0);
        near(press('End'), places - 1);
        assert.strictEqual(asked.length, places + 5, id);
    }
});

test('on a chart whose box is about one mark the keys go from mark to mark, in the order of time', () => {
    const page = openPage();
    const scatter = on(page, 'scatter-chart');
    ['ArrowRight', 'ArrowRight', 'ArrowRight', 'ArrowRight', 'End', 'ArrowLeft', 'Home'].forEach((k) => scatter.press(k));
    assert.deepStrictEqual(scatter.asked, [[0, 0], [0, 1], [1, 1], [0, 2], [1, 59], [0, 59], [0, 0]], 'Search has no value in the first and third second');
    const errors = on(page, 'error-timeline-chart');
    ['ArrowRight', 'ArrowRight', 'ArrowRight'].forEach((k) => errors.press(k));
    assert.deepStrictEqual(errors.asked, [[0, 0], [1, 0], [1, 0]]);
    const pie = on(page, 'error-by-type-chart');
    ['ArrowLeft', 'ArrowLeft', 'ArrowLeft'].forEach((k) => pie.press(k));
    assert.deepStrictEqual(pie.asked, [[0, 1], [0, 0], [0, 0]]);
});

test('+ and - zoom around the value, Shift moves the part shown, 0 shows the whole run; the Time Range and the linked charts follow', () => {
    const page = openPage(), { el, chart, press } = on(page, 'response-time-chart');
    const linked = Object.keys(OVER_TIME).filter((id) => id !== 'heatmap-chart');
    for (let i = 0; i <= 20; i++) press('ArrowRight');
    press('+', '+', '+');
    let { values, share } = zoomOf(chart);
    assert.ok(Math.abs(share[1] - share[0] - 34.3) < 0.01, 'zoomed to ' + share);
    assert.ok(Math.abs((START + 20000 - values[0]) / (values[1] - values[0]) - 20 / 59) < 0.01, 'the value stays where it is on the chart');
    assert.strictEqual(page.said(), '10:00:13 to 10:00:33');
    linked.forEach((id) => zoomOf(page.chart(id)).values.forEach((v, i) => assert.ok(Math.abs(v - values[i]) < 1, id)));
    assert.ok(Math.abs(page.timeWindow.start - values[0]) < 1, 'the part kept');
    assert.match(page.document.getElementById('timeRangeStart').value, /10:00:13$/);

    assert.strictEqual(el.press('ArrowRight', { shiftKey: true }), false);
    assert.ok(Math.abs(zoomOf(chart).share[0] - share[0] - 34.3 / 4) < 0.01);
    for (let i = 0; i < 20; i++) el.press('ArrowLeft', { shiftKey: true });
    assert.strictEqual(zoomOf(chart).share[0], 0);
    for (let i = 0; i < 40; i++) press('+');
    const seen = chart.getModel().getSeries()[0].getData().count();
    assert.ok(seen >= 2 && seen <= 4, seen + ' points left');
    press('0');
    assert.deepStrictEqual(Array.from(zoomOf(chart).share), [0, 100]);
    assert.strictEqual(page.timeWindow, null);
    assert.strictEqual(page.said(), '10:00:00 to 10:00:59');
});

test('0 shows the whole run also on a chart whose steps are so long that it shows its whole axis already', () => {
    const data = runOf(START, 600, { Login: (i) => 100 + i % 50 }), page = reportPage(data), share = (id) => zoomOf(page.chart(id)).share.map((x) => Math.round(x));
    page.showToast = () => { };
    page.chartGranularity = 300000;
    page.initResponseTimeChart(data);
    page.initHeatmapChart(data);
    page.connectCharts();
    page.chart('heatmap-chart').dispatchAction({ type: 'dataZoom', batch: [{ dataZoomIndex: 0, startValue: 240, endValue: 420 }] });
    assert.deepStrictEqual([share('response-time-chart'), share('heatmap-chart'), (page.timeWindow.end - page.timeWindow.start) / 1000], [[0, 100], [40, 70], 180]);
    on(page, 'response-time-chart').press('0');
    assert.deepStrictEqual([share('heatmap-chart'), page.timeWindow], [[0, 100], null]);
    assert.strictEqual(page.document.getElementById('chartSays').textContent, '10:00:00 to 10:09:59');
});

test('the zoom keys work where a chart shows none of its values', () => {
    for (const [what, id, hide] of [['no request failed in the part shown', 'error-timeline-chart'], ['every line is hidden', 'scatter-chart', true]]) {
        const page = openPage(), share = () => zoomOf(page.chart(id)).share.map((x) => Math.round(x));
        page.chart('response-time-chart').dispatchAction({ type: 'dataZoom', batch: [{ dataZoomIndex: 0, startValue: START + 30000, endValue: START + 50000 }] });
        const { el, press } = on(page, id);
        if (hide) press('ArrowDown', 'Enter', 'ArrowDown', 'Enter');
        assert.deepStrictEqual(share(), [51, 85], what);
        press('+');
        assert.deepStrictEqual([share(), page.said()], [[51, 85], '10:00:30 to 10:00:50'], '+ would show no value either');
        assert.strictEqual(el.press('ArrowLeft', { shiftKey: true }), false);
        assert.deepStrictEqual(share(), [42, 76], what);
        press('-');
        assert.deepStrictEqual(share(), [35, 84], what);
        press('0');
        assert.deepStrictEqual([share(), page.timeWindow], [[0, 100], null], what);
    }
});

test('+ without a value chosen goes to the nearest one, not to a part that shows none', () => {
    const page = openPage(), data = page.globalChartData;
    data.errorRecords = [1, 2, 3, 4, 5, 6].map((i) => ({ timestamp: START + i * 1000, sampler: 'Login', code: '500' }));
    page.initErrorBreakdownCharts(data);
    const { chart, press } = on(page, 'error-timeline-chart'), inView = () => chart.getModel().getSeries()[0].getData().count();
    for (let i = 0; i < 12; i++) { press('+'); assert.ok(inView() >= 2, inView() + ' errors in view after ' + (i + 1) + ' times +'); }
    assert.ok(zoomOf(chart).share[0] > 0 && zoomOf(chart).share[1] < 60, 'zoomed to ' + zoomOf(chart).share);
});

test('the percentiles are zoomed by request, and no other chart with them', () => {
    const page = openPage({ Cart: () => 5, Pay: () => 6, 'Log out': () => 7 }), { press } = on(page, 'percentile-bar-chart');
    press('ArrowRight', '+');
    assert.strictEqual(page.said(), 'Login to Pay');
    assert.strictEqual(page.timeWindow, null);
    press('0');
    assert.strictEqual(page.said(), 'Login to Log out');
});

test('Up and Down go over the legend, Enter and Space hide that line and show it again, on the linked charts too', () => {
    const page = openPage(), { el, chart, press } = on(page, 'summary-response-time-chart');
    const hidden = (id) => { const l = page.chart(id).getModel().getComponent('legend', 0); return l.getData().map((e) => e.get('name')).filter((n) => !l.isSelected(n)); };
    assert.strictEqual(el.press('Enter'), true, 'no line named yet: Enter is the browser\'s');
    press('ArrowDown', 'ArrowDown');
    assert.strictEqual(page.said(), 'Search: shown, Enter hides it');
    assert.strictEqual(el.getAttribute('data-keys'), page.said());
    press('Enter');
    assert.deepStrictEqual([hidden('summary-response-time-chart'), hidden('throughput-chart')].map((h) => Array.from(h)), [['Search'], ['Search']]);
    assert.strictEqual(page.said(), 'Search: hidden, Enter shows it');
    press(' ', 'ArrowDown', 'ArrowDown');
    const last = chart.getModel().getComponent('legend', 0).getData().map((e) => e.get('name')).pop();
    assert.deepStrictEqual([Array.from(hidden('summary-response-time-chart')), page.said()], [[], last + ': shown, Enter hides it']);
    page.document.getElementById('heatmap-chart').focus();
    assert.strictEqual(page.document.getElementById('heatmap-chart').press('ArrowDown'), true, 'a chart with no legend lets Down scroll the page');
});

test('on the Server tab the keys and the legend\'s buttons hide the same lines, and a chart drawn anew keeps them', () => {
    const page = openPage(), server = page.WIR.serverKpis, pods = ['a', 'b'].map((pod, n) => ({ labels: { pod }, points: Array.from({ length: 60 }, (_, i) => [START + i * 1000, 40 + n]) }));
    const rows = server.kpisFromDocument({ components: [{ component: 'pods', source: 'metrics' }], asserts: [{ id: 'memory', component: 'pods', query: 'memory', reduce: 'max', fail: { gt: 90 } }] });
    rows[0].key = 'r1';
    Object.assign(server._state, { declaredKpis: rows, open: { r1: true }, metrics: { window: { start: START, end: START + 59000 },
        sources: [{ id: 'metrics', type: 'prometheus', status: 'OK', stepMillis: 1000 }],
        series: [{ source: 'metrics', query: 'memory', resolvedQuery: 'memory', status: 'OK', coverage: 1, instances: pods }] } });
    page.document.body.insertAdjacentHTML('beforeend', '<div class="card"><div class="wir-server-chart" id="serverChart-r1" data-chart-title="memory"></div><div id="serverLegend-r1"></div></div>');
    page.fillKeepingFocus = (box, html) => { box.innerHTML = html; };
    server.refresh();
    const buttons = () => page.document.querySelectorAll('#serverLegend-r1 .wir-legend-name'), key = (...keys) => { on(page, 'serverChart-r1').press(...keys); page.document.querySelector('.tab-btn').focus(); };
    const shown = () => { const legend = page.chart('serverChart-r1').getModel().getComponent('legend', 0); return [['pod=a', 'pod=b'].map((n) => legend.isSelected(n)), buttons().map((b) => b.getAttribute('aria-pressed') === 'true')].map(String); };
    const both = (a, b) => [String([a, b]), String([a, b])];
    key('ArrowDown', 'Enter');
    assert.deepStrictEqual(shown(), both(false, true), 'hidden by key');
    server.refresh();
    assert.deepStrictEqual(shown(), both(false, true), 'and still after a change of colour');
    buttons()[0].click();
    assert.deepStrictEqual(shown(), both(true, true), 'one press on its button shows it');
    buttons()[0].click();
    key('ArrowDown', 'Enter');
    server.refresh();
    assert.deepStrictEqual(shown(), both(true, true), 'hidden by its button, shown by key');
});

test('bars that lie on their side are gone over from the top down, as the Server tab\'s Per instance', () => {
    const page = openPage(), el = page.document.getElementById('compare-rt-chart');
    el.setAttribute('data-chart-title', 'CPU, Per instance');
    const chart = page.createChart(el), asked = [];
    chart.setOption({ tooltip: { trigger: 'axis' }, xAxis: { type: 'value' }, yAxis: { type: 'category', data: ['a', 'b', 'c'], inverse: true },
        series: [{ type: 'bar', data: [7, null, 5] }] });
    chart.on('showtip', (e) => asked.push(chart.convertFromPixel({ yAxisIndex: 0 }, e.y)));
    el.focus();
    ['ArrowRight', 'ArrowRight', 'ArrowRight', 'ArrowLeft'].forEach((k) => el.press(k));
    assert.deepStrictEqual(asked, [0, 2, 2, 0], 'b has no value');
    assert.strictEqual(el.getAttribute('aria-label'), 'CPU, Per instance, bar chart, a to c');
});

test('a hidden line\'s values are no longer gone over', () => {
    const page = openPage(), { asked, press } = on(page, 'scatter-chart');
    press('ArrowDown', 'Enter', 'ArrowRight', 'ArrowRight');
    assert.deepStrictEqual(asked, [[1, 1], [1, 3]], 'Login is hidden');
});

test('Enter is the browser\'s once the chart names no line any more', () => {
    const page = openPage(), { el, press } = on(page, 'summary-response-time-chart');
    const leave = () => { page.document.querySelector('.tab-btn').focus(); el.focus(); };
    for (const [what, how] of [['the keyboard left and came back', leave], ['Right', () => press('ArrowRight')], ['+', () => press('+')], ['Escape', () => press('Escape')]]) {
        press('ArrowDown');
        how();
        assert.doesNotMatch(el.getAttribute('data-keys') || '', /Enter hides it/, what);
        assert.deepStrictEqual([el.press('Enter'), el.press(' ')], [true, true], 'after ' + what);
    }
});

test('what the hover box says is read out, its texts one by one', () => {
    const page = openPage(), { el, chart, press } = on(page, 'summary-response-time-chart'), box = page.document.createElement('div');
    /* as timeChartTooltip writes it; a box that was closed is hidden for its first moments, and its innerText empty */
    box.innerHTML = '10:00:04 <span style="color:#94a3b8;">(0:04)</span><br/><span style="background-color:#333"></span> Login: <b>104 ms</b><br/>';
    chart.__wirHoverBox = box;
    press('ArrowRight');
    assert.strictEqual(page.said(), '10:00:04 (0:04), Login: 104 ms');
    assert.strictEqual(el.getAttribute('data-keys'), null, 'the help lies over no value');
    press('Escape');
    assert.deepStrictEqual([page.said(), el.getAttribute('data-keys')], ['', LINES]);
});

test('a box longer than its chart is read out in whole lines, and Page Up and Page Down scroll it', () => {
    const page = openPage(), { el, chart, press } = on(page, 'summary-response-time-chart'), box = page.document.createElement('div');
    const name = (i) => 'API-' + String(i).padStart(2, '0') + ' /payments/list', lines = Array.from({ length: 50 }, (_, i) => name(i) + ': 104 ms');
    assert.strictEqual(el.press('PageDown'), true, 'no box is open: the page scrolls');
    box.innerHTML = '10:00:04 <span>(0:04)</span><br/>' + lines.map((l) => '<span></span> ' + l.replace('104 ms', '<b>104 ms</b>')).join('<br/>') + '<br/>';
    chart.__wirHoverBox = box;
    press('ArrowRight');
    const [, read, left] = /^10:00:04 \(0:04\), (.*) and (\d+) more$/.exec(page.said());
    assert.deepStrictEqual(read.split(', '), lines.slice(0, 50 - left));
    assert.ok(page.said().length > 900 && page.said().length <= 1000, page.said().length + ' characters');

    assert.strictEqual(el.press('PageDown'), true, 'a box that is seen whole leaves the key to the page');
    Object.defineProperties(box, { clientHeight: { value: 300 }, scrollHeight: { value: 900 } });
    box.scrollTop = 0;
    press('PageDown', 'PageDown');
    assert.strictEqual(box.scrollTop, 540);
    press('PageUp');
    assert.strictEqual(box.scrollTop, 270);
    press('Escape');
    assert.strictEqual(el.press('PageDown'), true);
});

test('the keys of a chart that was clicked, and those with Ctrl, stay the browser\'s', () => {
    const page = openPage(), el = page.document.getElementById('summary-response-time-chart');
    el.dispatchEvent({ type: 'pointerdown' });
    el.focus();
    for (const key of ['ArrowDown', 'End', '+', 'Escape']) assert.strictEqual(el.press(key), true, key + ' after a click');
    page.leaveAndReturn();
    assert.strictEqual(el.press('ArrowDown'), true, 'and after another window in between');
    page.document.querySelector('.tab-btn').focus();
    page.document.querySelector('.tab-btn').press('Tab');
    el.focus();
    for (const key of ['ArrowRight', '+', '0']) assert.strictEqual(el.press(key, { ctrlKey: true }), true, 'Ctrl ' + key);
    assert.strictEqual(el.press('Tab'), true);
    assert.strictEqual(el.press('ArrowRight'), false);
});

test('a chart drawn anew keeps its keys, and one whose place takes a text gives them back', () => {
    const page = openPage(), data = page.globalChartData, { el, press } = on(page, 'throughput-chart');
    page.pendingChartInits = [{ tab: 'errors' }];
    page.document.querySelector('.tab-btn').focus();
    page.refreshAllCharts();
    assert.match(el.getAttribute('aria-label'), /^Throughput Over Time, /);
    el.focus();
    press('ArrowRight');
    data.samplers.forEach((s) => { page.samplerVisibility[s.name] = false; });
    page.document.querySelector('.tab-btn').focus();
    page.refreshAllCharts();
    assert.match(el.textContent, /^No samplers selected/);
    assert.deepStrictEqual(['tabindex', 'role', 'aria-label', 'data-keys'].filter((a) => el.hasAttribute(a)), []);
});

test('a card\'s buttons say which chart they are for, and Exit Fullscreen too', () => {
    const page = openPage(), name = (b) => b.getAttribute('aria-label');
    const buttons = page.document.getElementById('throughput-chart').closest('.report-section').querySelectorAll('.chart-header-actions button');
    assert.deepStrictEqual(Array.from(buttons).map(name), ['Hide', 'Save PNG', 'Save SVG', 'Fullscreen'].map((t) => t + ': Throughput Over Time'));
    buttons[3].click();
    assert.strictEqual(name(buttons[3]), 'Exit Fullscreen: Throughput Over Time');
    buttons[3].click();
    assert.strictEqual(name(buttons[3]), 'Fullscreen: Throughput Over Time');
});

run(tests);
