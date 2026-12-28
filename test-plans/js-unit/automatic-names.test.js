/**
 * Rules written without a name never share one (Decision 20): automatic-names.json through the page's own
 * parsers. AutomaticNamesTest.java reads the same file through the mappers a run uses, so the page and the
 * next run call every rule alike.
 *
 * And what only the page does with such a name: it moves when the rules before it do, it is never written
 * into the file, and a copy and a seeded rule get one that is free.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { loadReportJs, loadReportPage, loadCatalogue } = require('./harness');

const CASES = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', 'jmeter-report-core', 'src', 'test',
    'resources', 'assertion', 'automatic-names.json'), 'utf8'));
const W0 = loadReportJs();

const tests = [];
const test = (name, fn) => tests.push({ name, fn });
const plain = (v) => JSON.parse(JSON.stringify(v === undefined ? null : v));

for (const [part, namesOf] of [
    ['rules', (c) => W0.automaticNames(c.rules)],
    ['client', (c) => W0.asserts._rulesFromJson(c.assertions).map((r) => r.id)],
    ['server', (c) => W0.serverKpis.kpisFromDocument(c.serverMetrics).map((k) => k.id)]
]) {
    assert.ok(CASES[part].length > 0, 'no cases under ' + part);
    for (const c of CASES[part]) {
        test(part + ': ' + c.name, () => assert.deepStrictEqual(plain(namesOf(c)), c.names));
    }
}

test('server: no automatic name is called a repeated one', () => {
    for (const c of CASES.server) {
        const found = W0.serverKpis.duplicateIdFindings(W0.serverKpis.kpisFromDocument(c.serverMetrics));
        assert.deepStrictEqual(plain(found), [], c.name);
    }
});

/* ---- on the page ----------------------------------------------------------------------------------- */

const GET = { target: { sampler: 'GET /api/v1/orders' }, metric: 'p95', fail: { gt: 1 } };
const POST = { target: { sampler: 'POST /api/v1/orders' }, metric: 'p95', fail: { gt: 100 }, team: 'orders' };
const LAG = { component: 'c', query: 'lag', reduce: { kind: 'max' }, fail: { gt: 1 } };
const LAG_AVG = { component: 'c', query: 'lag', reduce: { kind: 'avg' }, fail: { gt: 100 } };

/** The page as a build writes it: Java's rules carry the name Java gave them, and not how it was made. */
function page(assertions, serverMetrics) {
    const chartData = {
        runId: 'automatic-names',
        annotationsDocument: plain({ assertions, serverMetrics }),
        samplers: ['GET /api/v1/orders', 'POST /api/v1/orders'].map((name) => ({ name, count: 10, p95: 5, mean: 3 })),
        overall: { totalSamples: 20 },
        serverCatalogue: loadCatalogue(),
        serverKpis: (serverMetrics ? serverMetrics.asserts : []).map(() => ({ status: 'PASS' })),
        serverFindings: []
    };
    const A = W0.asserts;
    chartData.assertions = plain(A.evaluate(A._rulesFromJson(assertions), chartData).rules);
    chartData.assertions.forEach((r) => { delete r.automatic; });
    return loadReportPage(chartData);
}

const names = (WIR) => plain(WIR.asserts._state.rules.map((r) => r.id));
const kpiNames = (WIR) => plain(WIR.serverKpis._board().map((r) => r.id));
const written = (WIR) => JSON.parse(WIR.document.text());

test('the page opens with the names the build gave, and nothing is unsaved', () => {
    const WIR = page([GET, POST]);
    assert.deepStrictEqual(names(WIR), ['api-v1-orders-p95', 'post-api-v1-orders-p95']);
    assert.strictEqual(WIR.document.count(), 0);
    assert.deepStrictEqual(written(WIR).assertions, [GET, POST], 'an automatic name was written into the file');
});

test('client: the first rule deleted, the next one gets the short name, as the next run gives it', () => {
    const WIR = page([GET, POST]);
    WIR.asserts.deleteRule(WIR.asserts._keyOf('api-v1-orders-p95'));
    assert.deepStrictEqual(names(WIR), ['api-v1-orders-p95']);
    assert.deepStrictEqual(written(WIR).assertions, [POST]);
});

test('client: a rule switched off keeps having no name in the file', () => {
    const WIR = page([GET, POST]);
    WIR.asserts.toggleEnabled(WIR.asserts._keyOf('post-api-v1-orders-p95'));
    assert.deepStrictEqual(names(WIR), ['api-v1-orders-p95', 'post-api-v1-orders-p95']);
    assert.deepStrictEqual(written(WIR).assertions, [GET, Object.assign({}, POST, { enabled: false })]);
});

test('client: a copy of a rule without a name is written with the name its row shows', () => {
    // The copy kept "no name in the file": shown as ...-copy, the next run called it what the first is called.
    const WIR = page([GET, POST]);
    WIR.asserts.duplicateRule(WIR.asserts._keyOf('api-v1-orders-p95'));
    const all = names(WIR);
    assert.deepStrictEqual(all, ['api-v1-orders-p95', 'post-api-v1-orders-p95', 'api-v1-orders-p95-copy']);
    assert.deepStrictEqual(written(WIR).assertions.map((r) => r.id), [undefined, undefined, 'api-v1-orders-p95-copy']);
});

test('client: a rule that cannot be read is called by its place, which is never written into the file', () => {
    const broken = { target: { nothing: 1 }, metric: 'p95', fail: { gt: 1 } };
    const WIR = page([GET, POST, broken]);
    assert.deepStrictEqual(names(WIR), ['api-v1-orders-p95', 'post-api-v1-orders-p95', 'assertions[2]']);
    WIR.asserts.deleteRule(WIR.asserts._keyOf('api-v1-orders-p95'));
    assert.deepStrictEqual(names(WIR), ['api-v1-orders-p95', 'assertions[1]'], 'its place moved');
    assert.deepStrictEqual(written(WIR).assertions, [POST, broken]);
});

test('client: nor through Fix or Duplicate: the place is no name to go on with', () => {
    const broken = { target: { nothing: 1 }, metric: 'p95', fail: { gt: 1 } };
    let WIR = page([GET, broken]);
    WIR.asserts.edit(WIR.asserts._keyOf('assertions[1]'));
    WIR.asserts.setSampler('POST /api/v1/orders');
    WIR.asserts.saveEditor();
    assert.deepStrictEqual(written(WIR).assertions.map((r) => r.id), [undefined, 'post-api-v1-orders-p95'],
        'the form offers no name, so the rule gets a free one');
    WIR = page([GET, broken]);
    WIR.asserts.duplicateRule(WIR.asserts._keyOf('assertions[1]'));
    assert.deepStrictEqual(names(WIR), ['api-v1-orders-p95', 'assertions[1]', 'invalid-target-p95-copy']);
});

test('client: an id with a hard space at its end is no change when the form saves it untouched', () => {
    const WIR = page([Object.assign({ id: 'checkout\u00a0' }, GET), Object.assign({ id: 'checkout' }, POST)]);
    WIR.asserts.edit(WIR.asserts._keyOf('checkout\u00a0'));
    assert.strictEqual(WIR.asserts._editorProblem(), null);
    WIR.asserts.saveEditor();
    assert.strictEqual(WIR.document.count(), 0);
});

test('client: an Id of a hard space alone is an empty one, as a name nobody can see', () => {
    const WIR = page([GET]);
    WIR.asserts.edit(WIR.asserts._keyOf('api-v1-orders-p95'));
    WIR.asserts.setField('id', ' \u00a0 ');
    WIR.asserts.saveEditor();
    assert.deepStrictEqual(names(WIR), ['api-v1-orders-p95']);
});

test('client: a document with a written name in it: the automatic one makes way', () => {
    const WIR = page([GET, POST]);
    const doc = written(WIR);
    doc.assertions.push({ id: 'api-v1-orders-p95', target: { scope: 'overall' }, metric: 'mean', fail: { gt: 9 } });
    assert.strictEqual(WIR.document.replace(doc, null), null);
    assert.deepStrictEqual(names(WIR), ['get-api-v1-orders-p95', 'post-api-v1-orders-p95', 'api-v1-orders-p95']);
    assert.deepStrictEqual(written(WIR), doc);
});

test('client: unsaved changes that an older version kept, with one name on two rules, get two names', () => {
    let WIR = page([GET, POST]);
    WIR.asserts.toggleEnabled(WIR.asserts._keyOf('api-v1-orders-p95'));
    const captured = JSON.parse(WIR.document.capture());
    captured.record.slices.asserts.rules.forEach((r) => { r.id = 'api-v1-orders-p95'; delete r.automatic; });
    WIR = page([GET, POST]);
    WIR.document.reinstate(JSON.stringify(captured));
    assert.deepStrictEqual(names(WIR), ['api-v1-orders-p95', 'post-api-v1-orders-p95']);
    assert.strictEqual(WIR.document.count(), 1, 'one rule was switched off');
    assert.deepStrictEqual(written(WIR).assertions, [Object.assign({}, GET, { enabled: false }), POST]);
});

test('client: unsaved changes kept while the file changed are paired with the new file, not with its row numbers', () => {
    const limit = (id, gt) => ({ id, target: { sampler: 'GET /api/v1/orders' }, metric: 'p95', fail: { gt } });
    const marks = (WIR) => WIR.asserts._state.rules.map((r) => [r.id, r.draftState || null]);
    let WIR = page([limit('login', 100), limit('pay', 100)]);
    WIR.asserts.edit(WIR.asserts._keyOf('pay'));
    WIR.asserts.setBand('fail', 'value', '300');
    WIR.asserts.saveEditor();
    WIR.asserts.duplicateRule(WIR.asserts._keyOf('login'));
    const kept = WIR.document.capture();
    assert.deepStrictEqual(plain(marks(WIR)), [['login', null], ['pay', 'edited'], ['login-copy', 'new']], 'precondition');

    WIR = page([limit('first', 50), limit('login', 100), limit('pay', 100)]);
    WIR.document.reinstate(kept);
    const rowsOfTheFile = Array.from(WIR.asserts._state.loadedRules, (r) => r.key);
    assert.deepStrictEqual([WIR.asserts._keyOf('login'), WIR.asserts._keyOf('pay')], rowsOfTheFile.slice(1), 'a row of the older file');
    assert.ok(rowsOfTheFile.indexOf(WIR.asserts._keyOf('login-copy')) < 0, 'the new rule took a row of the file');
    assert.deepStrictEqual(plain(marks(WIR)), [['login', null], ['pay', 'edited'], ['login-copy', 'new']]);
    assert.strictEqual(WIR.document.count(), 3, '"first" is not among them, "pay" retuned, "login-copy" new');

    // The file has the retuned rule by now: nothing is unsaved about it.
    WIR = page([limit('login', 100), limit('pay', 300)]);
    WIR.document.reinstate(kept);
    assert.deepStrictEqual(plain(marks(WIR)), [['login', null], ['pay', null], ['login-copy', 'new']]);
    assert.strictEqual(WIR.document.count(), 1);
});

test('server: the first assert deleted, the next one keeps its row and gets the short name', () => {
    const WIR = page([], { components: { c: { type: 'custom' } }, asserts: [LAG, LAG_AVG] });
    assert.deepStrictEqual(kpiNames(WIR), ['c-lag', 'c-lag-2']);
    const second = WIR.serverKpis._keyOf('c-lag-2');
    WIR.serverKpis.remove(WIR.serverKpis._keyOf('c-lag'));
    assert.deepStrictEqual(kpiNames(WIR), ['c-lag']);
    assert.strictEqual(WIR.serverKpis._keyOf('c-lag'), second);
    assert.deepStrictEqual(written(WIR).serverMetrics.asserts, [LAG_AVG], 'an automatic name was written into the file');
});

test('server: a name written twice is an ERROR, and gone when one is renamed', () => {
    const twice = [Object.assign({ id: 'lag' }, LAG), Object.assign({ id: ' lag ' }, LAG_AVG)];
    const block = { components: { c: { type: 'custom' } }, asserts: twice };
    const found = plain(W0.serverKpis.duplicateIdFindings(W0.serverKpis.kpisFromDocument(block)));
    assert.deepStrictEqual(found.map((f) => [f.severity, f.ruleId]), [['error', 'lag']]);
    assert.match(found[0].message, /^2 server asserts have the id 'lag', so /);
    twice[1].id = 'lag-average';
    assert.deepStrictEqual(plain(W0.serverKpis.duplicateIdFindings(W0.serverKpis.kpisFromDocument(block))), []);
});

let failed = 0;
for (const t of tests) {
    try {
        t.fn();
        console.log('  ok   ' + t.name);
    } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name);
        console.log('       ' + (e && e.message ? e.message.split('\n').slice(0, 14).join('\n       ') : e));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
