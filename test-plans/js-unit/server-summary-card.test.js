/**
 * The Summary tab's server card (spec 011, the owner, 2026-12-11: "i do not want component's verdict in WIR in
 * summary . leave this to detailed view"): the server side's word, one count line of every server assert in the
 * console's words and order (chartData.serverVerdict.countLine, Java's GateSummary.countsText), and "Needs looking
 * at". No component is named in the counts; the Server tab's component cards do that.
 */
'use strict';

const assert = require('assert');
const { loadReportPage, loadCatalogue } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

function card(setup) {
    const WIR = loadReportPage({
        runId: 'server-summary-card',
        samplers: [],
        overall: { totalSamples: 0 },
        serverCatalogue: loadCatalogue()
    });
    const st = WIR.serverKpis._state;
    Object.assign(st, { unavailable: null, evaluated: true, refused: false, gates: [], kpis: [], loadedKpis: [],
        verdict: null }, setup);
    return WIR.serverKpis._summaryCardHtml();
}

const KPIS = [
    { id: 'lag', component: 'kafka', query: 'lag', status: 'WARN', actual: 600, unit: 'msgs', reduce: { kind: 'max' },
        warn: { gt: 500 }, breached: { gt: 500 } },
    { id: 'cpu', component: 'kafka', query: 'cpu', status: 'PASS', actual: 10, unit: '%', reduce: { kind: 'max' },
        fail: { gt: 90 } },
    { id: 'gone', component: 'db', query: 'gone', status: 'NOT_JUDGED', notJudged: 'NO_MATCH',
        reason: 'the query matched no series' },
    { id: 'broken', component: 'db', query: 'broken', status: 'NOT_JUDGED', notJudged: 'SOURCE_FAILED',
        reason: 'the source failed: connection refused' }
];
const JUDGED = {
    gates: [{ id: 'kafka', label: 'Kafka', status: 'WARN' }, { id: 'db', label: 'DB', status: 'NOT_EVALUATED' }],
    kpis: KPIS,
    loadedKpis: KPIS,
    verdict: { status: 'WARN', countLine: '4 server asserts: 1 passed, 1 warned, 2 not judged', reserved: null }
};

test('the word, then the count line Java wrote, and no component chip', () => {
    const html = card(JUDGED);
    assert.ok(/wir-chip-lg">WARN<\/span>/.test(html), html);
    assert.ok(html.includes('<div class="wir-gate-sub">4 server asserts: 1 passed, 1 warned, 2 not judged</div>'), html);
    assert.ok(!html.includes('wir-gate-counts'), 'no count chip per component: ' + html);
    assert.ok(!html.includes('Kafka WARN') && !html.includes('DB NOT JUDGED'), html);
    assert.ok(!/the worst component/.test(html), html);
});

test('needs looking at: worst first, the ones that could not run before the ones with no data', () => {
    const html = card(JUDGED);
    const at = (id) => html.indexOf('· ' + id + '</strong>');
    assert.ok(at('lag') > 0 && at('broken') > at('lag') && at('gone') > at('broken'), html);
    assert.ok(!html.includes('· cpu</strong>'), 'a PASS needs no looking at');
    assert.ok(html.includes('>NOT JUDGED</span> <strong>DB · broken</strong>'), html);
    for (const retired of ['>ERROR<', '>NO DATA<', '>SKIPPED<']) {
        assert.ok(!html.includes(retired), retired + ' is a retired word: ' + html);
    }
});

test('needs looking at keeps 5.0.0\'s order among NOT JUDGED: could not run, then no data, then the floor', () => {
    // One word now covers what ERROR, NO DATA and SKIPPED split, so the word no longer orders these rows: the
    // reason does, as the three words did. A coverage floor declared first must not push out a source that died.
    const kpis = [
        { id: 'sparse', component: 'db', query: 'sparse', status: 'NOT_JUDGED', notJudged: 'LOW_COVERAGE',
            reason: 'coverage 4% (2 of 48) of the judged time' },
        { id: 'gone', component: 'db', query: 'gone', status: 'NOT_JUDGED', notJudged: 'NO_MATCH',
            reason: 'the query matched no series' },
        { id: 'broken', component: 'db', query: 'broken', status: 'NOT_JUDGED', notJudged: 'SOURCE_FAILED',
            reason: 'the source failed: connection refused' },
        KPIS[0]
    ];
    const html = card(Object.assign({}, JUDGED, { kpis: kpis, loadedKpis: kpis }));
    const at = (id) => html.indexOf('· ' + id + '</strong>');
    assert.ok(at('lag') > 0 && at('broken') > at('lag') && at('gone') > at('broken'), html);
    assert.strictEqual(at('sparse'), -1, 'three rows only, and the floor is the third kind: ' + html);
});

test('a verdict with no count line writes none, and claims no count', () => {
    const html = card(Object.assign({}, JUDGED, { verdict: { status: 'WARN', reserved: null } }));
    assert.ok(!html.includes('wir-gate-sub'), html);
});

test('interim and refused: NOT JUDGED, and the sentence says which', () => {
    const interim = card({ evaluated: false, loadedKpis: KPIS.slice(0, 2) });
    assert.ok(/wir-chip-lg">NOT JUDGED<\/span>/.test(interim), interim);
    assert.ok(interim.includes('2 server asserts declared — nothing collected yet, so none was judged'), interim);
    const refused = card({ evaluated: false, refused: true, loadedKpis: KPIS.slice(0, 1) });
    assert.ok(/wir-chip-lg">NOT JUDGED<\/span>/.test(refused), refused);
    assert.ok(refused.includes('1 server assert declared — the payload given to this report was refused'), refused);
});

test('no server assert declared: no card', () => {
    assert.strictEqual(card({ evaluated: false }), '');
});

// ---------------------------------------------------------------------------

let failed = 0;
for (const t of tests) {
    try {
        t.fn();
        console.log('  ok   ' + t.name);
    } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name);
        console.log('       ' + (e && e.message ? e.message.split('\n').slice(0, 3).join(' | ') : e));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
