/**
 * The page with its charts, without a browser: report.js over the ECharts the report ships, which lays a chart out in
 * Node too (its server-side SVG mode, as slanted-names.test.js uses it). For what the page decides about a chart - its
 * zoom, its axis labels, its place among the linked charts, what one chart hands the others - and for where a mark is
 * drawn. ECharts makes no hover box outside a browser, so a box's text is Playwright's; which instant a chart is
 * pointed at is read here (pointedAt).
 *
 * reportPage() is the same over the template's own HTML (small-dom.js): its cards, buttons and rows, and what a click
 * or a key does to them.
 */
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');
const { loadReportScope, REPORT_JS } = require('./harness');
const { makeDocument } = require('./small-dom');
const TEMPLATE = path.resolve(path.dirname(REPORT_JS), '../../templates/report.html');
const echarts = require(path.resolve(path.dirname(REPORT_JS), 'echarts.min.js'));

const open = [];
let pages = 0;

/** A page element that keeps what is written on it; every chart is `width` x `height` until it is resized. */
function element(id, width, height) {
    const classes = new Set();
    const attributes = {};
    return {
        id, style: {}, innerHTML: '', textContent: '', value: '', title: '', nodeType: 1, parentElement: null,
        clientWidth: width, clientHeight: height, offsetWidth: width, offsetHeight: height,
        classList: {
            add: (c) => classes.add(c), remove: (c) => classes.delete(c), contains: (c) => classes.has(c),
            toggle: (c, on) => (on === undefined ? !classes.has(c) : on) ? classes.add(c) : classes.delete(c)
        },
        setAttribute: (k, v) => { attributes[k] = String(v); }, getAttribute: (k) => (k in attributes ? attributes[k] : null),
        removeAttribute: (k) => { delete attributes[k]; }, addEventListener() { }, removeEventListener() { },
        querySelector: () => null, querySelectorAll: () => [], appendChild: (c) => c, removeChild: (c) => c,
        insertAdjacentHTML() { }, closest: () => null
    };
}

/**
 * A page over `chartData`, every request ticked: `page.chart(id)` is the chart drawn in the element of that id.
 * Elements exist by being asked for, so an initialiser of report.js draws as it does on the page.
 */
function chartPage(chartData, options) {
    const { width = 900, height = 400 } = options || {};
    const page = loadReportScope();
    const elements = new Map();
    page.document.getElementById = (id) => {
        if (!elements.has(id)) elements.set(id, element(id, width, height));
        return elements.get(id);
    };
    page.document.body = element('body', width, height);
    page.document.querySelector = () => null;
    page.document.querySelectorAll = () => [];
    return withCharts(page, chartData, width, height);
}

/**
 * The report's page over `chartData`: the template's HTML with report.js and its charts, every request ticked. What
 * Thymeleaf writes once a request, an error or a card is there once, with the template's own sample text. Nothing is
 * started by itself: a test calls the initialisers it is about, and `page.settled()` waits for what they put off.
 */
function reportPage(chartData, options) {
    const { width = 900, height = 400, storage } = options || {};
    const page = loadReportScope({ storage });
    const timers = new Set();
    page.setTimeout = (fn, ms, ...args) => { const id = setTimeout(() => { timers.delete(id); fn(...args); }, ms); timers.add(id); return id; };
    page.clearTimeout = (id) => { timers.delete(id); clearTimeout(id); };
    page.settled = async () => { while (timers.size) await new Promise((done) => setTimeout(done, 5)); };
    page.getComputedStyle = (e) => ({ ...e.style, backgroundColor: e.style.background || 'rgb(255, 255, 255)' });
    page.CSS = { escape: (s) => String(s).replace(/["\\]/g, '\\$&') };
    page.document = makeDocument({
        sizes: (e) => [width, parseInt(e.style.height, 10) || height],
        runInline: (element, code, event) => vm.runInContext('(function (event) {' + code + '\n})', page).call(element, event)
    });
    page.document.write(fs.readFileSync(TEMPLATE, 'utf8'));
    /* Another window to the front and this one again: what has the focus keeps it, and is told that it goes and comes. */
    page.leaveAndReturn = () => {
        const at = page.document.activeElement, tell = (type, bubbles) => { if (at !== page.document.body) at.dispatchEvent({ type, bubbles }); };
        tell('blur', false); tell('focusout', true); page.tellWindow('blur');
        page.tellWindow('focus'); tell('focus', false); tell('focusin', true);
    };
    return withCharts(page, chartData, width, height);
}

/** ECharts on this page, laying out in Node, over `chartData`. */
function withCharts(page, chartData, width, height) {
    const byElement = new Map();
    const heard = [];
    page.window.addEventListener = (type, listener) => { heard.push({ type, listener }); };
    page.window.removeEventListener = (type, listener) => { heard.splice(0, heard.length, ...heard.filter((h) => h.type !== type || h.listener !== listener)); };
    page.tellWindow = (type) => heard.slice().forEach((h) => { if (h.type === type) h.listener.call(page.window, { type }); });
    page.echarts = Object.assign(Object.create(echarts), {
        init(el) {
            const chart = echarts.init(null, null, { renderer: 'svg', ssr: true, width, height });
            chart.getDom = () => el;
            // as in a browser, where a resize with no size takes the element's; without one this mode has none
            const resize = chart.resize;
            chart.resize = function (size) { return resize.call(chart, size || { width: el.clientWidth, height: el.clientHeight }); };
            const dispose = chart.dispose;
            chart.dispose = function () { byElement.delete(el); return dispose.apply(chart, arguments); };
            byElement.set(el, chart);
            open.push(chart);
            return chart;
        },
        getInstanceByDom: (el) => byElement.get(el)
    });
    // ECharts links charts by the name of their group, and every page of a test shares the one ECharts
    pages++;
    page.chartGroup += '-' + pages;
    page.serverChartGroup += '-' + pages;
    page.globalChartData = chartData;
    (chartData.samplers || []).forEach((s) => { page.samplerVisibility[s.name] = true; });
    page.getElement = (id) => page.document.getElementById(id);
    page.chart = (id) => byElement.get(page.getElement(id));
    return page;
}

/** A run of `seconds` seconds from `start`; `samplers` gives each request's value in a second, null for no sample. */
function runOf(start, seconds, samplers) {
    const at = Array.from({ length: seconds }, (_, i) => i);
    const timestamps = at.map((i) => start + i * 1000);
    const perSamplerSeries = {};
    const cells = {};
    Object.keys(samplers).forEach((name) => {
        const values = at.map((i) => { const v = samplers[name](i); return v === undefined ? null : v; });
        const seen = values.map((v) => (v === null ? null : 1));
        perSamplerSeries[name] = {
            responseTime: values, p50: values, p90: values, p95: values, p99: values, max: values, samples: seen,
            throughput: seen, errorRate: values.map((v) => (v === null ? null : 100)), receivedBytes: values, sentBytes: values
        };
        cells[name] = values.map((v) => (v === null ? [0, 0] : v < 500 ? [1, 0] : [0, 1]));
    });
    return {
        reportTimeZone: 'UTC', timestamps, perSamplerSeries, activeThreads: at.map(() => 1), errorRates: at.map(() => 100),
        samplers: Object.keys(samplers).map((name, i) => ({ name, median: 10 + i, p90: 20, p95: 30, p99: 40, max: 50, sampleCount: seconds })),
        heatmapData: { bins: ['0-500', '500+'], timestamps, perSampler: cells }
    };
}

/** Where a chart is zoomed to, in its axis's own values, and its share of the axis. */
function zoomOf(chart) {
    const zoom = chart.getModel().getComponent('dataZoom', 0);
    return { values: zoom.getValueRange(), share: zoom.getPercentRange() };
}

/** The labels of a chart's x axis as drawn. */
function xLabels(chart) {
    return chart.getModel().getComponent('xAxis', 0).axis.getViewLabels().map((l) => l.formattedLabel);
}

/** The place on its x axis a chart is pointed at, as its axis pointer has it; null when it is pointed at nowhere. */
function pointedAt(chart) {
    const info = chart.getModel().getComponent('axisPointer').coordSysAxesInfo;
    const x = Object.values(info.axesInfo).find((a) => a.axis.dim === 'x');
    const pointer = x && x.axisPointerModel.option;
    return pointer && pointer.status === 'show' ? pointer.value : null;
}

/** Point at a chart as the mouse does, at a value of its x axis. */
function pointAt(chart, value) {
    const plot = chart.getModel().getComponent('grid', 0).coordinateSystem.getRect();
    chart.dispatchAction({ type: 'updateAxisPointer', x: chart.convertToPixel({ xAxisIndex: 0 }, value), y: plot.y + plot.height / 2 });
}

/** Run the tests, one after another, and end the process: an open chart keeps its animation clock going, and node with it. */
async function run(tests) {
    let failed = 0;
    for (const t of tests) {
        try {
            await t.fn();
            console.log('  ok   ' + t.name);
        } catch (e) {
            failed++;
            console.log('  FAIL ' + t.name + '\n       ' + String(e && e.message).split('\n')[0]);
        }
    }
    open.forEach((c) => { if (!c.isDisposed()) c.dispose(); });
    console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
    process.exit(failed ? 1 : 0);
}

module.exports = { chartPage, reportPage, runOf, zoomOf, xLabels, pointedAt, pointAt, run };
