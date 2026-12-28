/**
 * Which remembered choices travel to the next report a reader opens, and which stay with their own.
 *
 * The rule (the owner, 2026-12-24): a reader's own preferences travel (the theme, the palette, colour-blind mode, the line
 * thickness, which filter rows are shown); what one run's samplers or columns shape stays with that report (column order
 * and widths, custom colours, chart layout, filter presets). The transaction switch is a reading preference and travels,
 * as it did.
 *
 * Every report opened from disk shares one browser store, so a "report" here is report.js loaded over the same store
 * with a run id of its own, and each choice is made and read back through the page's own functions. The drag of a
 * chart or a column, which needs a page, is controls.spec.ts's (WIR-W21-014 and -015).
 */
'use strict';

const assert = require('assert');
const { loadReportScope } = require('./harness');

/** A browser's store: what every report opened in it shares. */
function browser(kept) {
    const items = new Map(Object.entries(kept || {}));
    return {
        items,
        getItem: (k) => (items.has(k) ? items.get(k) : null),
        setItem: (k, v) => { items.set(k, String(v)); },
        removeItem: (k) => { items.delete(k); }
    };
}

/** A report of `runId` opened in that browser, its settings read as the page reads them on opening. */
function open(store, runId) {
    const page = loadReportScope({ storage: store });
    page.globalChartData = runId ? { runId: runId, samplers: [] } : { samplers: [] };
    page.loadSettings();
    return page;
}

/** A chart container as saveChartLayoutFor reads it: its charts in the order shown, hidden or not. */
const charts = (...ids) => ({
    querySelectorAll: () => ids.map((id) => ({
        getAttribute: () => id.replace('-', ''),
        classList: { contains: () => id.startsWith('-') }
    }))
});

/** The bar's toggle `id` with one button of `value`, as the page wires it; returns the click on that button. */
function button(page, id, attribute, value, init) {
    let click = null;
    const btn = {
        getAttribute: (k) => (k === attribute ? String(value) : null),
        classList: { add() { }, remove() { }, toggle() { } },
        addEventListener: (type, fn) => { click = fn; }
    };
    page.document.getElementById = (asked) => (asked === id ? { querySelectorAll: () => [btn] } : null);
    page.initFilterBar = () => { };
    page.refreshAllCharts = () => { };
    page[init]();
    return click;
}
const pickPalette = (page, name) => button(page, 'paletteToggle', 'data-palette', name, 'initPaletteToggle')();
const pickThickness = (page, n) => button(page, 'lineThicknessToggle', 'data-thickness', n, 'initLineThicknessToggle')();
const pickColour = (page, sampler, colour) => {
    page.refreshAllCharts = () => { };
    page.applyCustomColor(sampler, colour, { style: {}, focus() { } }, { classList: { remove() { } } });
};

/** Each choice that stays with its report: how the page makes it, how it reads it back, and what it then reads. */
const STAYS = {
    'custom sampler colours': {
        make: (p) => pickColour(p, 'GET /a', '#ff00ff'),
        read: (p) => p.customColors, made: { 'GET /a': '#ff00ff' }
    },
    'filter presets': {
        make: (p) => p.setPresets({ mine: { currentMetric: 'p95' } }),
        read: (p) => p.getPresets(), made: { mine: { currentMetric: 'p95' } }
    },
    'the Timeline\'s chart layout': {
        make: (p) => p.saveChartLayoutFor(charts('tp', '-rt'), 'chartLayout'),
        read: (p) => p.WIR.reportMemory.read('chartLayout'), made: [{ id: 'tp', hidden: false }, { id: 'rt', hidden: true }]
    },
    'the charts a Samplers row opens': {
        make: (p) => p.saveDetailChartConfig(['throughput']),
        read: (p) => p.getDetailChartConfig(), made: ['throughput']
    },
    'the Samplers table\'s column order': {
        make: (p) => p.WIR.reportMemory.write('columnOrder', [1, 0, 2]),
        read: (p) => p.columnOrder, made: [1, 0, 2]
    }
};

/** Each choice that travels: the key an earlier version already kept it under, and the page's reading of it. */
const TRAVELS = {
    palette: { make: (p) => pickPalette(p, 'high-contrast'), read: (p) => p.currentPalette, made: 'high-contrast' },
    'line thickness': { make: (p) => pickThickness(p, 3), read: (p) => p.lineThickness, made: 3 },
    'the transaction switch': { make: (p) => p.localStorage.setItem('wir_showTransactionChildren', 'true'),
        read: (p) => p.showTransactionChildren, made: true }
};

const plain = (v) => (v === undefined || v === null ? null : JSON.parse(JSON.stringify(v)));
const tests = [];
const test = (name, fn) => tests.push({ name, fn });

for (const [name, c] of Object.entries(STAYS)) {
    test(name + ': kept in the report it was made in, not in the next one', () => {
        const store = browser();
        const a = open(store, 'aaaa');
        const unmade = plain(c.read(a));
        c.make(a);
        assert.deepStrictEqual(plain(c.read(open(store, 'aaaa'))), c.made, 'opened again, report A shows it');
        assert.deepStrictEqual(plain(c.read(open(store, 'bbbb'))), unmade, 'report B is as if it had never been made');
    });
}

for (const [name, c] of Object.entries(TRAVELS)) {
    test(name + ': a reader\'s own, so the next report has it too', () => {
        const store = browser();
        c.make(open(store, 'aaaa'));
        assert.deepStrictEqual(c.read(open(store, 'bbbb')), c.made);
    });
}

test('what an earlier version kept for all reports: its preferences are read, its samplers\' and columns\' choices are not, nor deleted', () => {
    const old = {
        wir_palette: 'high-contrast', wir_lineThickness: '3',
        wir_customColors: '{"GET /a":"#ff00ff"}', wir_filterPresets: '{"mine":{}}', wir_columnOrder: '[1,0,2]',
        wir_columnWidths: '{"samplerTable":{"1":300}}', wir_detailCharts: '["throughput"]',
        wir_chartLayout: '[{"id":"tp","hidden":false}]'
    };
    const store = browser(old);
    const page = open(store, 'aaaa');
    assert.strictEqual(page.currentPalette, 'high-contrast');
    assert.strictEqual(page.lineThickness, 3);
    assert.deepStrictEqual(plain(page.customColors), {});
    assert.deepStrictEqual(plain(page.getPresets()), {});
    assert.strictEqual(page.columnOrder, null);
    assert.deepStrictEqual(plain(page.readColWidthStore()), {});
    assert.ok(page.getDetailChartConfig().length > 1, 'the default charts');
    page.setPresets({ other: {} });
    pickColour(page, 'GET /a', '#00ff00');
    pickPalette(page, 'default');
    for (const k of ['wir_customColors', 'wir_filterPresets', 'wir_columnOrder', 'wir_columnWidths', 'wir_detailCharts', 'wir_chartLayout']) {
        assert.strictEqual(store.items.get(k), old[k], k + ': a report of the earlier version still reads it');
    }
});

/* Two reports open at once: A was opened first, so what it holds in its own page is older than what B has chosen since. */
for (const [choice, make] of [
    ['a sampler\'s colour', (p) => pickColour(p, 'GET /a', '#ff00ff')],
    ['a line thickness', (p) => pickThickness(p, 1)],
    ['a palette', (p) => pickPalette(p, 'okabe-ito')]
]) {
    test(choice + ' picked in one open report writes nothing the reader has since chosen in another', () => {
        const store = browser();
        const a = open(store, 'aaaa'), b = open(store, 'bbbb');
        pickPalette(b, 'high-contrast');
        pickThickness(b, 3);
        make(a);
        const next = open(store, 'cccc');
        assert.deepStrictEqual([next.currentPalette, next.lineThickness],
            [choice === 'a palette' ? 'okabe-ito' : 'high-contrast', choice === 'a line thickness' ? 1 : 3]);
    });
}

test('a preset\'s palette and line thickness, and what Default puts back, are chosen for every report', () => {
    const store = browser();
    const page = open(store, 'aaaa');
    page.document.getElementById = () => null;
    page.initFilterBar = page.refreshAllCharts = page.setSamplerHiddenColumns = () => { };
    page.setPresets({ mine: { currentPalette: 'high-contrast', lineThickness: 3 } });
    page.loadFilterPreset('mine');
    let next = open(store, 'bbbb');
    assert.deepStrictEqual([next.currentPalette, next.lineThickness], ['high-contrast', 3]);
    page.loadFilterPreset('');
    next = open(store, 'bbbb');
    assert.deepStrictEqual([next.currentPalette, next.lineThickness], ['default', 2]);
});

/* What a half-written or foreign value leaves under this report's key. Writing over it is the only way back. */
for (const [kept, view] of [['{"choices":{"cust', null], ['"text"', null], ['7', null], ['null', null], ['[1,2]', null],
    ['{"samplerTable":{"group":"x"},"choices":"text"}', { group: 'x' }],
    ['{"samplerTable":{"group":"x"},"choices":[1]}', { group: 'x' }],
    ['{"samplerTable":{"group":"x"},"choices":7}', { group: 'x' }]]) {
    test('a record that holds ' + kept + ' is written over by the next choice, and what is whole in it is kept', () => {
        const store = browser({ wir_view_aaaa: kept });
        pickColour(open(store, 'aaaa'), 'GET /a', '#ff00ff');
        const again = open(store, 'aaaa');
        assert.deepStrictEqual(plain(again.customColors), { 'GET /a': '#ff00ff' });
        assert.deepStrictEqual(plain(again.WIR.reportMemory.readView('samplerTable')), view);
        again.WIR.reportMemory.writeView('errorSummaryTable', { sort: null });
        assert.deepStrictEqual(plain(open(store, 'aaaa').WIR.reportMemory.readView('errorSummaryTable')), { sort: null });
    });
}

test('a table\'s own view and the report\'s choices share one record, and neither writes the other away', () => {
    const store = browser({ wir_view_aaaa: '{"samplerTable":{"sort":{"col":"7","dir":"desc"}}}' });
    const page = open(store, 'aaaa');
    page.setPresets({ mine: {} });
    const record = JSON.parse(store.items.get('wir_view_aaaa'));
    assert.deepStrictEqual(record.samplerTable, { sort: { col: '7', dir: 'desc' } });
    assert.deepStrictEqual(plain(page.getPresets()), { mine: {} });
    assert.deepStrictEqual(Array.from(store.items.keys()), ['wir_view_aaaa'], 'no second record');
});

test('a report with no run id keeps nothing; one whose store is refused keeps its choices while it is open, and not for the next', () => {
    const store = browser();
    const page = open(store, null);
    page.setPresets({ mine: {} });
    assert.deepStrictEqual(plain(page.getPresets()), {});
    assert.strictEqual(store.items.size, 0, 'nothing is kept that another report could read');
    const shut = { getItem() { throw new Error('denied'); }, setItem() { throw new Error('denied'); } };
    const denied = open(shut, 'aaaa');
    denied.setPresets({ mine: {} });
    pickColour(denied, 'GET /a', '#00ff00');
    assert.deepStrictEqual(plain(denied.getPresets()), { mine: {} }, 'storage-refused.test.js holds the rest');
    assert.deepStrictEqual(plain(open(shut, 'aaaa').getPresets()), {});
});

let failed = 0;
for (const t of tests) {
    try { t.fn(); console.log('  ok   ' + t.name); } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name + '\n       ' + String(e.message).split('\n').slice(0, 14).join('\n       '));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
