/**
 * The request names slanted under the bars of two charts, the Errors tab's By Sampler and the Timeline's Percentiles
 * Comparison: every name is drawn, and none starts left of the canvas.
 *
 * Both charts left 10 px beside the numbers of their axis, which is room for the numbers and none for the names: a name
 * slanted to the left of the first bar started up to 63 px outside, and "API-04 /payments" read "-04 /payments" (F-863).
 *
 * No browser: the page's own chart functions over the ECharts the report ships, which lays a chart out in Node too
 * (its server-side SVG mode). The widths of the letters are ECharts' estimates there; the page measures by the same ones.
 */
'use strict';

const assert = require('assert');
const path = require('path');
const { loadReportScope, REPORT_JS } = require('./harness');
const echarts = require(path.resolve(path.dirname(REPORT_JS), 'echarts.min.js'));

const charts = [];

/** The page with one chart of the given width: drawn by `draw(page)`, over ECharts with no document. */
function pageWith(width, height, draw) {
    const page = loadReportScope();
    const el = { style: {}, innerHTML: '', clientWidth: width };
    page.echarts = echarts;
    page.document.getElementById = () => el;
    let chart = null;
    page.createChart = () => {
        chart = echarts.init(null, null, { renderer: 'svg', ssr: true, width, height });
        charts.push(chart);
        return chart;
    };
    draw(page);
    return chart;
}

function bySampler(names, width) {
    return pageWith(width, 300, (page) => {
        page.appendTruncationNote = () => { };
        page.getErrorSamplerCounts = () => ({ map: Object.fromEntries(names.map((n, i) => [n, 5 + i])), full: true });
        page.initErrorBySamplerChart({ samplers: names.map((name) => ({ name })) });
    });
}

function percentiles(names, width) {
    return pageWith(width, 400, (page) => {
        page.getVisibleSamplerNames = () => names;
        page.isTotalVisible = () => false;
        page.getToolbox = () => ({});
        page.isDarkTheme = () => false;
        page.initPercentileBarChart({ samplers: names.map((name, i) => ({ name, median: 20 + i, p90: 40, p95: 50, p99: 80, max: 120 })) });
    });
}

/** The names under the bars as laid out: text, left edge and the middle of its height, left to right. */
function drawn(chart, names) {
    chart.renderToSVGString();
    const written = names.map((n) => (n.length > 25 ? n.substring(0, 22) + '...' : n));
    return chart.getZr().storage.getDisplayList(true)
        .filter((d) => d.type === 'tspan' && d.transform && Math.abs(d.transform[1]) > 0.1 && written.includes(d.style.text))
        .map((d) => {
            const box = d.getBoundingRect().clone();
            box.applyTransform(d.transform);
            return { text: d.style.text, left: box.x, right: box.x + box.width };
        })
        .sort((a, b) => a.right - b.right);
}

const plot = (chart) => chart.getModel().getComponent('grid').coordinateSystem.getRect();
const numbered = (n, tail) => Array.from({ length: n }, (_, i) => 'API-' + String(i + 1).padStart(2, '0') + ' ' + tail);
const LONG = ['PUT /api/v1/customers/adr', 'GET /api/v1/customers/adr', 'POST /api/v1/orders/items'].concat(numbered(7, '/payments/refund'));

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

for (const [chartName, draw, widths] of [['By Sampler', bySampler, [459, 571, 631]], ['Percentiles Comparison', percentiles, [942, 1166, 1286]]]) {
    test(chartName + ': every name is drawn whole, at every usual width', () => {
        for (const width of widths) {
            for (const names of [numbered(8, '/payments'), numbered(20, '/payments'), LONG,
                ['a name of more than twenty-five characters', 'b'], ['one']]) {
                const chart = draw(names, width);
                const rows = drawn(chart, names);
                const what = `${names.length} names, ${width} px: `;
                assert.strictEqual(rows.length, names.length, what + rows.length + ' drawn');
                const cut = rows.filter((r) => r.left < 0).map((r) => `${r.text} starts at ${r.left.toFixed(1)}`);
                assert.deepStrictEqual(cut, [], what + cut.join(', '));
            }
        }
    });

    test(chartName + ': the plot gives up what the first names need and no more', () => {
        const short = draw(['/a', '/b', '/c'], widths[1]);
        assert.strictEqual(short.getOption().grid[0].left, 10, 'short names need no room of their own');
        const names = numbered(20, '/payments');
        const tight = drawn(draw(names, widths[1]), names)[0].left;
        assert.ok(tight >= 0 && tight <= 8, 'the first name starts ' + tight.toFixed(1) + ' px from the edge');
    });

    test(chartName + ': the room follows the window', () => {
        const names = numbered(20, '/payments');
        const chart = draw(names, widths[2]);
        const wide = chart.getOption().grid[0].left;
        chart.resize({ width: widths[0], height: chart.getHeight() });
        const narrow = drawn(chart, names);
        assert.strictEqual(narrow.length, 20);
        assert.ok(narrow[0].left >= 0, 'cut after the window got smaller: ' + narrow[0].left.toFixed(1));
        chart.resize({ width: widths[2], height: chart.getHeight() });
        assert.strictEqual(chart.getOption().grid[0].left, wide, 'and back');
    });
}

test('more bars than there is room for names: names are left out, none is written over the next, and the plot stays', () => {
    const names = numbered(120, '/payments');
    const rows = drawn(bySampler(names, 571), names);
    assert.ok(rows.length >= 20 && rows.length < 60, rows.length + ' names drawn');
    assert.strictEqual(rows[0].text, names[0], 'the first name is one of them');
    rows.slice(1).forEach((r, i) => assert.ok(r.right - rows[i].right >= 15, `${rows[i].text} and ${r.text} are ${(r.right - rows[i].right).toFixed(1)} px apart`));
    // A phone's width: the names may be cut, the bars are not squeezed away for them.
    const phone = bySampler(LONG, 142);
    assert.ok(plot(phone).width >= 142 * 0.3, 'the plot is ' + plot(phone).width.toFixed(0) + ' px of 142');
});

test('Percentiles Comparison: zoomed in on later bars, their longer names are whole too', async () => {
    const names = numbered(12, '/a').concat(Array.from({ length: 12 }, (_, i) => 'POST /api/v1/orders/ite' + (10 + i)));
    const chart = percentiles(names, 1166);
    chart.dispatchAction({ type: 'dataZoom', startValue: 12, endValue: 23 });
    await new Promise((done) => setTimeout(done, 250));
    const rows = drawn(chart, names);
    assert.strictEqual(rows.length, 12);
    assert.ok(rows[0].left >= 0, `${rows[0].text} starts at ${rows[0].left.toFixed(1)}`);
    const zoom = chart.getOption().dataZoom[0];
    assert.deepStrictEqual([zoom.startValue, zoom.endValue], [12, 23], 'the zoom is where the reader left it');
});

(async () => {
    let failed = 0;
    for (const t of tests) {
        try {
            await t.fn();
            console.log('  ok   ' + t.name);
        } catch (e) {
            failed++;
            console.log('  FAIL ' + t.name + '\n       ' + String(e.message).split('\n')[0]);
        }
    }
    // An open chart keeps its animation clock going, and node with it.
    charts.forEach((c) => c.dispose());
    console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
    process.exit(failed ? 1 : 0);
})();
