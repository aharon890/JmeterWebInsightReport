/**
 * A browser that refuses its store: site data blocked, a private window with no room, an embedded viewer without one.
 *
 * The page is then complete, and every choice made on it holds until it is closed; it is only not remembered. Opening the
 * page read the theme from the store outside any guard, before the first chart: the refusal stopped the script there and
 * no chart was drawn. The two theme switches wrote outside one too, and stopped halfway. What the page keeps for its own
 * run (presets, colours, column order) it read back from the store it had just been refused.
 *
 * No DOM: the page is report.js over a store that refuses, each choice made and read back through the page's own
 * functions, as choices-travel.test.js does over one that keeps.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { loadReportJs, loadReportPage, loadReportScope, REPORT_JS } = require('./harness');

const refuse = () => { throw new Error('SecurityError: the store is refused'); };

/** The ways a browser refuses: how the global `localStorage` behaves. */
const REFUSALS = {
    'reading the store throws': (page) => Object.defineProperty(page, 'localStorage', { get: refuse }),
    'the store is null': (page) => { page.localStorage = null; },
    'the store keeps nothing: each call throws': (page) => {
        page.localStorage = { getItem: refuse, setItem: refuse, removeItem: refuse };
    },
    'the store reads and has no room': (page) => {
        page.localStorage = { getItem: () => null, setItem: refuse, removeItem: refuse };
    }
};

function classes() {
    const on = new Set();
    return {
        add: (c) => { on.add(c); }, remove: (c) => { on.delete(c); }, contains: (c) => on.has(c),
        toggle: (c, want) => { const set = want === undefined ? !on.has(c) : !!want; if (set) on.add(c); else on.delete(c); return set; }
    };
}

/** A page of run `aaaa` in a browser that refuses in the way given; `redrawn` counts the charts' redraws. */
function open(refusal) {
    const page = loadReportScope();
    refusal(page);
    page.globalChartData = { runId: 'aaaa', samplers: [] };
    const elements = {};
    page.document.body = { classList: classes() };
    page.document.getElementById = (id) => elements[id] || null;
    ['darkModeIcon', 'cbModeToggle', 'filterRow1', 'filterRow2'].forEach((id) => { elements[id] = { classList: classes() }; });
    page.elements = elements;
    page.redrawn = 0;
    page.refreshAllCharts = () => { page.redrawn++; };
    page.initFilterBar = () => { };
    return page;
}

const plain = (v) => (v === undefined || v === null ? null : JSON.parse(JSON.stringify(v)));
const tests = [];
const test = (name, fn) => tests.push({ name, fn });

for (const [how, refusal] of Object.entries(REFUSALS)) {
    test(how + ': the page opens with its defaults', () => {
        const page = open(refusal);
        page.loadSettings();
        page.applyThemeFromStorage();
        page.restoreFilterRowState();
        assert.strictEqual(page.document.body.classList.contains('dark-mode'), false);
        assert.strictEqual(page.document.body.classList.contains('cb-mode'), false);
    });

    test(how + ': both theme switches take, and the charts are drawn again', () => {
        const page = open(refusal);
        page.toggleDarkMode();
        assert.strictEqual(page.document.body.classList.contains('dark-mode'), true);
        assert.strictEqual(page.elements.darkModeIcon.textContent, '☀');
        assert.strictEqual(page.redrawn, 1, 'the charts follow the theme');
        page.toggleColorblindMode();
        assert.strictEqual(page.elements.cbModeToggle.title, 'Colorblind mode (on)');
        assert.strictEqual(page.redrawn, 2);
        page.toggleDarkMode();
        assert.strictEqual(page.document.body.classList.contains('dark-mode'), false, 'and back');
    });

    test(how + ': a choice for this report holds while the page is open', () => {
        const page = open(refusal);
        const presets = page.getPresets();
        presets.mine = { currentMetric: 'p95' };
        page.setPresets(presets);
        assert.deepStrictEqual(plain(page.getPresets()), { mine: { currentMetric: 'p95' } }, 'the preset saved is in the list');
        page.saveDetailChartConfig(['throughput']);
        assert.deepStrictEqual(plain(page.getDetailChartConfig()), ['throughput'], 'the charts a row opens');
        page.WIR.reportMemory.write('columnOrder', [1, 0, 2]);
        assert.deepStrictEqual(plain(page.WIR.reportMemory.read('columnOrder')), [1, 0, 2], 'the next drag starts from this order');
        page.WIR.reportMemory.writeView('samplerTable', { sort: { col: 'p95', dir: 'desc' } });
        assert.deepStrictEqual(plain(page.WIR.reportMemory.readView('samplerTable')), { sort: { col: 'p95', dir: 'desc' } });
        assert.deepStrictEqual(plain(page.getPresets()), { mine: { currentMetric: 'p95' } }, 'beside each other');
        page.toggleFilterRowNum(2, false);
        assert.strictEqual(page.elements.filterRow2.classList.contains('hidden-row'), true);
    });

    test(how + ': an assert edited on the page stays edited, can be saved, and an Undo brings the old one back', () => {
        const WIR = loadReportPage(judgedRun(), undefined, { browser: refusal });
        const enabled = () => WIR.asserts._state.rules.map((r) => r.enabled !== false).join();
        const inTheFile = () => JSON.parse(WIR.document.text()).assertions.map((a) => a.enabled !== false).join();
        assert.strictEqual(enabled(), 'true,true', 'the page opens with the run\'s asserts');
        const before = WIR.document.capture();
        WIR.asserts.toggleEnabled(WIR.asserts._keyOf('slow'));
        assert.strictEqual(enabled(), 'false,true');
        assert.strictEqual(WIR.asserts._draftCount(), 1, 'one unsaved change');
        assert.strictEqual(inTheFile(), 'false,true', 'the file a Download writes has it');
        WIR.document.reinstate(before);
        assert.strictEqual(enabled(), 'true,true');
        assert.strictEqual(WIR.asserts._draftCount(), 0);
    });
}

/** The chart data of a run with two asserts, judged. */
function judgedRun() {
    const rules = [
        { id: 'slow', target: { sampler: 'A' }, metric: 'p95', fail: { gt: 100 } },
        { id: 'mean', target: { sampler: 'A' }, metric: 'mean', fail: { gt: 100 } }
    ];
    const data = { runId: 'aaaa', annotationsDocument: { assertions: rules }, samplers: [{ name: 'A', count: 10, p95: 5, mean: 3 }] };
    const A = loadReportJs().asserts;
    const judged = plain(A.evaluate(rules.map((r, i) => A._ruleFromJson(r, i)), data));
    return Object.assign(data, { assertions: judged.rules, gate: judged.gate });
}

/**
 * Every place in the text that names the browser's store outside a comment and with no `try` around it, by line.
 * The bare name is enough to throw where a browser refuses, so a test for null before a use guards nothing.
 */
function unguarded(text) {
    const found = { all: 0, bare: [] };
    for (const m of text.matchAll(/\b(?:localStorage|sessionStorage)\b/g)) {
        const line = text.slice(text.lastIndexOf('\n', m.index) + 1, m.index);
        if (text.lastIndexOf('/*', m.index) > text.lastIndexOf('*/', m.index) || line.includes('//')) continue;
        found.all++;
        let guarded = false;
        for (let at = m.index, closed = 0; at > 0 && !guarded; at--) {
            if (text[at] === '}') closed++;
            else if (text[at] === '{' && closed > 0) closed--;
            else if (text[at] === '{') {
                const head = text.slice(Math.max(0, at - 200), at);
                guarded = /\btry\s*$/.test(head);
                if (/\bfunction\b[^{}]*$/.test(head)) break;   // a guard around where it is defined is none where it is called
            }
        }
        if (!guarded) found.bare.push(text.slice(0, m.index).split('\n').length + ': ' + (line + m[0]).trim());
    }
    return found;
}

test('no line of the page names the store outside a guard', () => {
    const page = unguarded(fs.readFileSync(REPORT_JS, 'utf8'));
    assert.ok(page.all >= 7, 'the search went blind: ' + page.all + ' uses found');
    assert.deepStrictEqual(page.bare, []);
    const template = path.resolve(path.dirname(REPORT_JS), '../../templates/report.html');
    assert.deepStrictEqual(unguarded(fs.readFileSync(template, 'utf8')).bare, []);
    // What the search is for: the theme's read as it was, a test for null, a call out of a guard.
    assert.strictEqual(unguarded("function a() {\n    if (localStorage.getItem('k') === 'true') { b(); }\n}").bare.length, 1);
    assert.strictEqual(unguarded('function a() { if (window.localStorage) { try { b(); } catch (e) { } } }').bare.length, 1);
    assert.strictEqual(unguarded('try { c.on(function () { sessionStorage.clear(); }); } catch (e) { }').bare.length, 1);
    assert.strictEqual(unguarded('function a() { try { if (b) { localStorage.clear(); } } catch (e) { } }').bare.length, 0);
});

test('a store that has room again is written, and read, as before', () => {
    const page = open(REFUSALS['the store reads and has no room']);
    page.setPresets({ mine: {} });
    const items = new Map();
    page.localStorage = { getItem: (k) => (items.has(k) ? items.get(k) : null), setItem: (k, v) => { items.set(k, String(v)); } };
    page.saveDetailChartConfig(['throughput']);
    assert.deepStrictEqual(JSON.parse(items.get('wir_view_aaaa')), { choices: { filterPresets: { mine: {} }, detailCharts: ['throughput'] } });
    items.set('wir_view_aaaa', JSON.stringify({ choices: { filterPresets: { other: {} } } }));
    assert.deepStrictEqual(plain(page.getPresets()), { other: {} }, 'the store answers again');
});

let failed = 0;
for (const t of tests) {
    try {
        t.fn();
        console.log('  ok   ' + t.name);
    } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name + '\n       ' + String(e.message).split('\n')[0]);
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed ? 1 : 0);
