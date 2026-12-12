/**
 * Spec 009: a server assert's whenNoData on the Server tab, driven through the page's own lifecycle
 * (harness.loadReportPage) with no browser.
 *
 * The judging is the parity vectors' (server-parity.test.js). This file holds what only the page does with it:
 * the board row of a verdict whenNoData gave (PASS or FAIL, no number, the sentence on the line under it), on a
 * row the page re-judges and on a capped row that keeps the build's verdict; the "not judged" box, which counts
 * none of them; and every Save, which writes the key back as the file wrote it (the editor has no control for it).
 */
'use strict';

const assert = require('assert');
const { loadReportPage, loadCatalogue } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const ASSERTS = [
    { id: 'quiet', component: 'db', query: 'rejected', reduce: { kind: 'max' }, fail: { gt: 0 }, whenNoData: 'pass' },
    { id: 'quiet-fail', component: 'db', query: 'rejected', reduce: { kind: 'max' }, fail: { gt: 0 }, whenNoData: 'fail',
        description: 'no rejected order' },
    { id: 'lag', component: 'db', query: 'lag', reduce: { kind: 'max' }, fail: { gt: 500 }, whenNoData: 'fail' },
    { id: 'plain', component: 'db', query: 'rejected', reduce: { kind: 'max' }, fail: { gt: 0 } }
];

const EMPTY_SAID = 'the query matched no series';

function points(value) {
    const out = [];
    for (let t = 0; t <= 600000; t += 15000) out.push([t, value]);
    return out;
}

/** A step-3 page over a Prometheus collection: lag has data, rejected matched nothing. */
function page(options) {
    const capped = !!(options && options.capped);
    const lag = {
        source: 'metrics', component: 'db', query: 'lag', resolvedQuery: 'lag', status: 'OK', coverage: 1,
        instances: [{ labels: { pod: 'a' }, points: points(300) }]
    };
    const rejected = {
        source: 'metrics', component: 'db', query: 'rejected', resolvedQuery: 'rejected', status: 'EMPTY', coverage: 0,
        instances: []
    };
    if (capped) rejected.instancesCapped = true;
    const document = { serverMetrics: { components: { db: { type: 'custom' } }, asserts: ASSERTS } };
    return loadReportPage({
        runId: 'when-no-data',
        annotationsDocument: JSON.parse(JSON.stringify(document)),
        samplers: [],
        overall: { totalSamples: 0 },
        serverCatalogue: loadCatalogue(),
        serverEvaluated: true,
        serverFindings: [],
        serverMetrics: {
            schema: 'wir-server-metrics/1', runId: 'when-no-data', collectionId: 'c0', collectedAt: '2026-12-11T00:00:00Z',
            window: { start: 0, end: 600000 },
            sources: [{ id: 'metrics', type: 'prometheus', status: 'PARTIAL', stepMillis: 15000, clockOffsetMs: 0 }],
            series: [lag, rejected]
        },
        /* What Java baked, as CiCdJsonSerializer.serverKpiEntries(…, true) writes it: the sentence on the page's copy. */
        serverKpis: [
            { id: 'quiet', status: 'PASS', actual: null, instances: 0, pointsJudged: null,
                decidedBy: 'no data, read as PASS (whenNoData: pass): ' + EMPTY_SAID },
            { id: 'quiet-fail', status: 'FAIL', actual: null, instances: 0, pointsJudged: null,
                decidedBy: 'no data, read as FAIL (whenNoData: fail): ' + EMPTY_SAID },
            { id: 'lag', status: 'PASS', actual: 300, instances: 1, pointsJudged: 41 },
            { id: 'plain', status: 'NOT_JUDGED', notJudged: 'NO_MATCH', reason: EMPTY_SAID, actual: null, instances: 0,
                pointsJudged: null }
        ]
    });
}

function row(WIR, id) {
    return WIR.serverKpis._board().find((r) => r.id === id);
}

function written(WIR, id) {
    return JSON.parse(WIR.document.text()).serverMetrics.asserts.find((a) => a.id === id);
}

[false, true].forEach((capped) => {
    const where = capped ? 'a capped row, the build\'s verdict' : 'a row the page re-judges';
    test(where + ': whenNoData pass reads PASS with no number, and the line under it says why', () => {
        const WIR = page({ capped });
        const r = row(WIR, 'quiet');
        assert.strictEqual(r.status, 'PASS');
        assert.strictEqual(r.display, 'PASS');
        assert.strictEqual(r.actual, null);
        assert.strictEqual(r.notJudged, null);
        assert.strictEqual(r.decidedBy, 'no data, read as PASS (whenNoData: pass): ' + EMPTY_SAID);
        const html = WIR.serverKpis._rowHtml(r.key);
        assert.ok(html.includes('No data, read as PASS (whenNoData: pass): ' + EMPTY_SAID), html);
        assert.ok(!html.includes('NaN'), html);
    });

    test(where + ': whenNoData fail reads FAIL with no number and no band', () => {
        const WIR = page({ capped });
        const r = row(WIR, 'quiet-fail');
        assert.strictEqual(r.status, 'FAIL');
        assert.strictEqual(r.actual, null);
        assert.strictEqual(r.breached, null);
        assert.ok(WIR.serverKpis._rowHtml(r.key).includes('No data, read as FAIL (whenNoData: fail): '));
    });

    test(where + ': the default still reads NO DATA, and nothing says whenNoData', () => {
        const WIR = page({ capped });
        const r = row(WIR, 'plain');
        assert.strictEqual(r.status, 'NOT_JUDGED');
        assert.strictEqual(r.notJudged, 'NO_MATCH');
        assert.strictEqual(r.decidedBy, null);
        assert.ok(!WIR.serverKpis._rowHtml(r.key).includes('whenNoData'));
    });
});

test('with data the key changes nothing: lag is judged on its number', () => {
    const WIR = page();
    const r = row(WIR, 'lag');
    assert.strictEqual(r.status, 'PASS');
    assert.strictEqual(r.actual, 300);
    assert.strictEqual(r.decidedBy, null);
});

test('the "not judged" box counts only the row that decided nothing', () => {
    const WIR = page();
    const html = WIR.serverKpis._problemsHtml();
    assert.ok(html.includes('<strong>1 server assert was not judged</strong>'), html);
});

test('a Save of another field writes whenNoData back as the file wrote it', () => {
    const WIR = page();
    const S = WIR.serverKpis;
    S.edit(S._keyOf('quiet-fail'));
    S.set('description', 'no order is rejected');
    S.applyEditor();
    const saved = written(WIR, 'quiet-fail');
    assert.strictEqual(saved.description, 'no order is rejected');
    assert.strictEqual(saved.whenNoData, 'fail', JSON.stringify(saved));
    assert.strictEqual(written(WIR, 'quiet').whenNoData, 'pass');
    assert.strictEqual(written(WIR, 'plain').whenNoData, undefined, 'a key nobody wrote');
});

test('a Duplicate keeps whenNoData, and the copy is judged by it', () => {
    const WIR = page();
    const S = WIR.serverKpis;
    S.duplicate(S._keyOf('quiet'));
    const copy = JSON.parse(WIR.document.text()).serverMetrics.asserts.find((a) => a.id === 'quiet-2');
    assert.ok(copy, WIR.document.text());
    assert.strictEqual(copy.whenNoData, 'pass');
    assert.strictEqual(row(WIR, 'quiet-2').status, 'PASS');
});

test('an untouched page writes the file it read: no change counted', () => {
    const WIR = page();
    assert.strictEqual(WIR.document.count(), 0);
    assert.strictEqual(written(WIR, 'quiet').whenNoData, 'pass');
});

let failed = 0;
for (const t of tests) {
    try {
        t.fn();
        console.log('  ok   ' + t.name);
    } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name);
        console.log('       ' + (e && e.message ? e.message.split('\n')[0] : e));
    }
}
console.log((tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed ? 1 : 0);
