/**
 * The Server tab's not-judged banner says what webinsight.report.server.failonerror does to the rows
 * it counts, and nothing more.
 *
 * It counts every row that decided nothing for a configuration or collection error (INVALID_RULE,
 * SOURCE_FAILED, LOW_COVERAGE) and every UNMATCHED one (NO_MATCH), and it ended "…=true makes them
 * fatal" whatever the mix. Java's NotJudged.isConfigError() excludes NO_MATCH, so the flag does
 * nothing for an UNMATCHED row: an operator who set it on a run whose only unjudged row was
 * UNMATCHED still exited 0 (PR #19/#20 review, finding 3).
 */
/**
 * Spec 008, the owner's answer of 2026-12-11 ("Count as the words do"): the number counts every row that reads
 * NO DATA or ERROR, with the words in brackets; the SKIPPED ones are named after it. DISABLED is never named.
 * The flag sentence names what webinsight.report.server.failonerror makes fatal: every ERROR and a LOW_COVERAGE
 * skip (NotJudged.isConfigError), never NO DATA or another skip.
 */
'use strict';

const assert = require('assert');
const { loadReportPage, loadCatalogue } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

function banner(reasons) {
    const WIR = loadReportPage({
        runId: 'server-problems',
        samplers: [],
        overall: { totalSamples: 0 },
        serverCatalogue: loadCatalogue()
    });
    const st = WIR.serverKpis._state;
    st.evaluated = true;
    st.kpis = reasons.map((r, i) => ({ id: 'k' + i, status: 'NOT_JUDGED', notJudged: r }));
    return WIR.serverKpis._problemsHtml();
}

test('E26 mix: error and no data counted, skipped named after, the flag names what it makes fatal', () => {
    const html = banner(['INVALID_RULE', 'SOURCE_FAILED', 'NO_MATCH', 'LOW_COVERAGE', 'LOAD_NOT_ACHIEVED', 'DISABLED']);
    assert.ok(html.includes('3 server asserts were not judged (2 error, 1 no data); 2 skipped'), html);
    assert.ok(html.includes('webinsight.report.server.failonerror=true makes the 2 ERROR ones and the 1 skipped for '
        + 'low coverage fatal; the others never fail the build.'), html);
});

test('errors only: the flag makes them fatal', () => {
    const html = banner(['SOURCE_FAILED', 'INVALID_RULE']);
    assert.ok(html.includes('2 server asserts were not judged (2 error)'), html);
    assert.ok(!html.includes('skipped'), html);
    assert.ok(html.includes('webinsight.report.server.failonerror=true makes them fatal.'), html);
});

test('errors and a low-coverage skip: all of them fatal', () => {
    const html = banner(['SOURCE_FAILED', 'INVALID_RULE', 'LOW_COVERAGE']);
    assert.ok(html.includes('2 server asserts were not judged (2 error); 1 skipped'), html);
    assert.ok(html.includes('webinsight.report.server.failonerror=true makes them fatal.'), html);
});

test('NO DATA only (NO_MATCH and NO_VALUE): both counted, never fatal, and said so', () => {
    const html = banner(['NO_MATCH', 'NO_VALUE']);
    assert.ok(html.includes('2 server asserts were not judged (2 no data)'), html);
    assert.ok(!html.includes('makes them fatal'), html);
    assert.ok(html.includes('None of them fails the build, not even under '
        + 'webinsight.report.server.failonerror=true.'), html);
});

test('one NO DATA and one error: singular words', () => {
    const html = banner(['NO_VALUE', 'SOURCE_FAILED']);
    assert.ok(html.includes('2 server asserts were not judged (1 error, 1 no data)'), html);
    assert.ok(html.includes('makes the 1 ERROR one fatal; the others never fail the build.'), html);
});

test('skipped only: the box names them, and none is fatal', () => {
    const html = banner(['LOAD_NOT_ACHIEVED', 'TOO_FEW_POINTS']);
    assert.ok(html.includes('2 server asserts were skipped'), html);
    assert.ok(!html.includes('not judged'), html);
    assert.ok(html.includes('None of them fails the build'), html);
});

test('one skipped for low coverage alone: it was skipped, and the flag makes it fatal', () => {
    const html = banner(['LOW_COVERAGE']);
    assert.ok(html.includes('1 server assert was skipped'), html);
    assert.ok(html.includes('webinsight.report.server.failonerror=true makes it fatal.'), html);
});

test('a disabled row alone: no box', () => {
    assert.strictEqual(banner(['DISABLED']), '');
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
