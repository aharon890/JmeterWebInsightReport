/**
 * A limit's drag handle and name stand on its line at every size the chart takes (F-746): in Fullscreen a 450 ms handle
 * stood at 589 of the bigger axis, and one click on it wrote that as the limit. The same with a tab shown after its charts
 * were drawn anew while hidden (F-753). And the Summary chart has them at all after a control of the filter bar (F-741).
 */
'use strict';

const assert = require('assert');
const { chartPage, runOf, run } = require('./chart-page');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const START = Date.UTC(2026, 11, 22);

/** The Response Time chart of a minute between 300 and 600 ms, with one rule on the whole run: warn 400, fail 450. */
function chartWithRule(rules) {
    const data = runOf(START, 60, { Login: (i) => 300 + (i % 4) * 100 });
    const page = chartPage(data);
    page.WIR.asserts._state.rules = rules || [{ id: 'run-mean', key: 'r1', enabled: true, metric: 'mean',
        target: { kind: 'overall', text: 'Whole run' }, warn: { op: 'gt', value: 400 }, fail: { op: 'gt', value: 450 } }];
    page.initResponseTimeChart(data);
    return { page, chart: page.chart('response-time-chart') };
}

const drawn = (chart) => ((chart.getOption().graphic || [])[0] || { elements: [] }).elements;
/** The value each handle stands at, and how far each name is from its line in pixels. */
function marks(page, chart) {
    const at = (value) => chart.convertToPixel({ gridIndex: 0 }, [0, value])[1];
    const label = (kind) => drawn(chart).find((g) => g.id === 'wir-chart-label-r1-' + kind);
    const y = (g) => (g.position ? g.position[1] : g.y);
    return {
        warn: Math.round(page.WIR.asserts._handleValue(chart, 'run-mean', 'responseTime', 'warn')),
        fail: Math.round(page.WIR.asserts._handleValue(chart, 'run-mean', 'responseTime', 'fail')),
        namesOnTheirLines: ['warn', 'fail'].every((kind, i) => Math.abs(y(label(kind)) - at([400, 450][i])) < 24)
    };
}
const RIGHT = { warn: 400, fail: 450, namesOnTheirLines: true };

test('precondition: the handles stand on their lines as the chart opens', () => {
    const { page, chart } = chartWithRule();
    assert.deepStrictEqual(marks(page, chart), RIGHT);
});

test('F-746: in Fullscreen and back again the handles and names stand on their lines', () => {
    const { page, chart } = chartWithRule();
    chart.resize({ width: 1600, height: 1000 });
    assert.deepStrictEqual(marks(page, chart), RIGHT, 'in Fullscreen');
    chart.resize({ width: 900, height: 400 });
    assert.deepStrictEqual(marks(page, chart), RIGHT, 'after Exit');
});

test('F-753: drawn while its tab was hidden, the handles are back at the right end once it is shown', () => {
    const { page, chart } = chartWithRule();
    chart.resize({ width: 100, height: 400 });
    page.WIR.asserts.attachChart(chart, 'response-time-chart', 'responseTime');
    chart.resize({ width: 900, height: 400 });
    const plot = chart.getModel().getComponent('grid', 0).coordinateSystem.getRect();
    const handles = drawn(chart).filter((g) => /^wir-handle-/.test(g.id));
    assert.strictEqual(handles.length, 2);
    handles.forEach((h) => {
        const x = h.position ? h.position[0] : h.x;
        assert.ok(x > plot.x + plot.width / 2, 'a handle at x=' + Math.round(x) + ' of a plot from ' + plot.x + ' to ' + (plot.x + plot.width));
    });
});

test('a new size draws a chart without rules once, not a second time for handles it does not have', () => {
    const { chart } = chartWithRule([]);
    let drawnAgain = 0;
    const setOption = chart.setOption;
    chart.setOption = function () { drawnAgain++; return setOption.apply(chart, arguments); };
    chart.resize({ width: 1600, height: 1000 });
    assert.strictEqual(drawnAgain, 0);
});

test('F-741: after a control of the filter bar the Summary chart has its limits\' names and handles, and takes a click for a new one', () => {
    const { page } = chartWithRule();
    page.WIR.serverKpis.refresh = () => { };
    page.pendingChartInits = [{ tab: 'timeline' }, { tab: 'errors' }];   // tabs not opened yet
    /* the card the chart is in, which gets the button "+ Assert from chart" */
    let button = null;
    const clicks = [];
    page.document.createElement = () => Object.assign(page.getElement('the button'), { addEventListener: (name, fn) => clicks.push(fn) });
    page.document.querySelectorAll = (what) => (what === '.wir-place-btn' && button ? [button] : []);
    page.getElement('summary-response-time-chart').closest = () => ({
        querySelector: (what) => (what === '.wir-place-btn' ? button : null), appendChild: (b) => { button = b; }
    });
    page.initSummaryResponseTimeChart(page.globalChartData);
    page.refreshRuleLines();   // as the page does once its rules are read
    const summary = () => page.chart('summary-response-time-chart');
    const first = summary();
    assert.deepStrictEqual(marks(page, first), RIGHT, 'as opened');
    page.refreshAllCharts();
    assert.notStrictEqual(summary(), first, 'the chart was not drawn anew');
    const seen = drawn(summary()).map((g) => g.id).sort();
    assert.ok(['wir-chart-label-r1-fail', 'wir-chart-label-r1-warn', 'wir-handle-r1-fail', 'wir-handle-r1-warn'].every((id) => seen.includes(id)),
        'names and handles after the control: ' + (seen.join(', ') || 'none'));
    assert.deepStrictEqual(marks(page, summary()), RIGHT);

    clicks[0]();
    assert.strictEqual(button.textContent, 'Click the chart\u2026');
    try { summary().getZr().trigger('click', { offsetX: 400, offsetY: 150 }); } catch (e) { /* the editor it opens next needs a browser */ }
    assert.strictEqual(button.textContent, '+ Assert from chart', 'the click on the chart was lost');
});

run(tests);
