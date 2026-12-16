/**
 * The Server board's "(no component)" card, the asserts that name no declared component (the re-test of 16 Dec 2026,
 * F-037): it carries a badge with the run's word for it, as every other card does, and as the CI/CD JSON's
 * "(no gate)" entry, the header chip and the console give it. Its badge is the build's reserved entry
 * (chartData.serverVerdict.reserved), not a button: the board's component filter has no component to narrow to.
 */
'use strict';

const assert = require('assert');
const { loadReportPage, loadCatalogue } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const RESERVED = { id: '(no gate)', label: '(no component)', status: 'NOT_EVALUATED', declared: 1, evaluated: 1,
    passed: 0, warned: 0, failed: 0, notJudged: { total: 1, invalidRule: 1 } };

function orphanCard(setup) {
    const WIR = loadReportPage({
        runId: 'server-no-component-card',
        samplers: [],
        overall: { totalSamples: 0 },
        serverCatalogue: loadCatalogue()
    });
    const st = WIR.serverKpis._state;
    Object.assign(st, { unavailable: null, evaluated: true, refused: false, gates: [], kpis: [], loadedKpis: [],
        declaredKpis: [{ id: 'cache-lag', gate: 'cache', query: 'lag' }], verdict: null }, setup);
    return WIR.serverKpis._cardHtml(null, null, [], null, '-c0');
}

test('the card carries the run\'s word for it, with the counts as this run was gated', () => {
    const html = orphanCard({ verdict: { status: 'NOT_EVALUATED', countLine: '1 server assert: 1 not judged',
        reserved: RESERVED } });
    assert.ok(html.includes('<strong class="wir-component-id">(no component)</strong>'), html);
    assert.ok(/class="wir-gate-badge [^"]*"[^>]*>NOT JUDGED<\/span>/.test(html), html);
    assert.ok(html.includes('1 declared, 0 passed, 0 warned, 0 failed, 1 not judged'), html);
    assert.ok(!/<button[^>]*wir-gate-badge/.test(html), 'not a filter button: there is no component to narrow to');
});

test('a FAIL in the reserved entry reads FAIL', () => {
    const html = orphanCard({ verdict: { status: 'FAIL', countLine: '1 server assert: 1 failed',
        reserved: Object.assign({}, RESERVED, { status: 'FAIL', failed: 1, notJudged: { total: 0 } }) } });
    assert.ok(/class="wir-gate-badge [^"]*"[^>]*>FAIL<\/span>/.test(html), html);
});

test('no reserved entry (an interim report, or none in the run): no badge, as before', () => {
    const html = orphanCard({ evaluated: false, verdict: null });
    assert.ok(!html.includes('wir-gate-badge'), html);
});

let failed = 0;
for (const t of tests) {
    try { t.fn(); console.log('  ok   ' + t.name); } catch (e) { failed++; console.log('  FAIL ' + t.name + '\n       ' + e.message.split('\n')[0].slice(0, 300)); }
}
console.log((tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed ? 1 : 0);
