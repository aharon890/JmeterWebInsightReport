/**
 * The marks the Asserts tab puts on the build's findings (findingMark, SF18), driven through the
 * page's own lifecycle (harness.loadReportPage) with no browser. The rest of findingMark's contract —
 * fixed, edited and gone on a rule the tab edits — is server-findings.spec.ts's, over E25.
 *
 *  - NIT-3: the legacy loadValidity block's migration notice (GAP-1). GateEvaluation files it as a
 *    WARNING under the id of the rule the block became, on a run whose file carried a block that
 *    became a rule (GateEvaluationTest pins when). findingMark read every warning as a NO_MATCH, so
 *    editing load:throughput marked the notice "edited — the next run checks it again" and nothing
 *    ever marked it fixed. The next run files it again over the file this report was generated with,
 *    block and all, whatever the rule says; a draft's Download writes the migrated rule into
 *    assertions[] and never the block. So it stands while this page has no client draft and is fixed
 *    once it has one — the list's own scope line, "each marked where this draft has fixed…"; never
 *    edited, never gone. The page's document is no witness: the run consumed the block and
 *    documentOf writes none back, so it never carries one, and keyed on it the notice read fixed on
 *    every shipped report from the first load.
 *  - A rule without an id is found by what it reads as, not by its name, which moves (pairRules).
 *  - REV-1: a rule renamed in the draft is matched to the file's rule as both are written but for
 *    their ids (textButId), and the comparison copy assigned each key, so a "__proto__" key set
 *    the copy's prototype instead and dropped out of the comparison: a rule renamed with only its
 *    "__proto__" value changed read as the file's rule, renamed, and its finding as edited.
 */
'use strict';

const assert = require('assert');
const { loadReportJs, loadReportPage } = require('./harness');

const A0 = loadReportJs().asserts;

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const SAMPLERS = [{ name: 'A', count: 10, p95: 50, mean: 30, throughput: 5 }];
const OVERALL = { totalSamples: 10, p95: 50, mean: 30, throughput: 0.0019 };

/**
 * A page as the build writes it for a file declaring `entries`, with `findings` as the build filed
 * them: annotationsDocument is the document after the migration (documentOf writes no loadValidity
 * block — the run consumed it), and each payload rule carries the verdict the evaluator took. The
 * findings are drawn into `host`, where one is given.
 */
function page(entries, findings, host) {
    const chartData = {
        runId: 'asserts-findings',
        annotationsDocument: JSON.parse(JSON.stringify({ assertions: entries })),
        samplers: SAMPLERS,
        overall: OVERALL,
        assertFindings: findings
    };
    const judged = A0.evaluate(A0._rulesFromJson(entries), chartData);
    chartData.assertions = JSON.parse(JSON.stringify(judged.rules));
    chartData.gate = JSON.parse(JSON.stringify(judged.gate));
    return loadReportPage(chartData, undefined, host && { browser: (s) => {
        const was = s.document.getElementById;
        s.document.getElementById = (id) => (id === 'assertsFindings' ? host : was(id));
    } });
}

// ---------------------------------------------------------------------------
// NIT-3 — the migration notice
// ---------------------------------------------------------------------------

/* What LoadValidityMigration migrates E25's block into, and the notice GateEvaluation files for it. */
const MIGRATED = {
    id: 'load:throughput',
    description: 'Load validity — asked for 0.002 throughput. A run that never reached its target load cannot '
        + 'validate a threshold written for that load.',
    target: { scope: 'overall' },
    metric: 'throughput',
    warn: { lt: 0.0015 },
    fail: { lt: 0.001 }
};
const OTHER = { id: 'a-p95', target: { sampler: 'A' }, metric: 'p95', fail: { gt: 100 } };
const NOTICE = {
    severity: 'warning',
    ruleId: 'load:throughput',
    message: "the legacy loadValidity block was migrated into assertions[] as 'load:throughput'. It is now an "
        + 'ordinary rule you can edit, disable or delete from the Asserts tab. Save the file from that tab to '
        + 'make the change permanent — until you do, it is re-created on every run.'
};
/* The block itself, as the file the report was generated with wrote it. */
const BLOCK = { target: 0.002, warn: { tolerance: 0.25 }, fail: { tolerance: 0.5 } };

function shipped() {
    return page([OTHER, MIGRATED], [NOTICE]);
}

/** Open a document on the page, as Open file… and Edit document… do. */
function open(WIR, doc) {
    const problem = WIR.document.replace(JSON.parse(JSON.stringify(doc)), 'opened.json');
    assert.strictEqual(problem, null, 'the document was refused: ' + problem);
}

test('NIT-3: on the page as the build shipped it — no draft — the notice stands', () => {
    // The next run reads the file this report was generated with, block and all, and files it again.
    // Was 'fixed', struck through from the first load: the page's document carries no block (the run
    // consumed it), which says nothing about the file the next run reads.
    const WIR = shipped();
    assert.strictEqual(WIR.document.countOf('asserts'), 0, 'precondition: no client draft');
    assert.strictEqual(WIR.asserts._findingMark(NOTICE), null);
});

test('NIT-3: editing the migrated rule marks the notice fixed, never edited', () => {
    const WIR = shipped();
    WIR.asserts._retune('load:throughput', 0.0012, 'fail', 0.0001);
    assert.strictEqual(WIR.asserts._state.rules[1].draftState, 'edited', 'precondition: the rule is edited');
    // Was 'edited': read as a NO_MATCH finding about the rule, which the next run checks again. The
    // draft's Download writes the rule into assertions[] and no block, so no next run files it.
    assert.strictEqual(WIR.asserts._findingMark(NOTICE), 'fixed');
    assert.ok(!('loadValidity' in JSON.parse(WIR.document.text())), 'the Download writes no block');
});

test('NIT-3: deleting the migrated rule settles the notice as fixed, not gone', () => {
    const WIR = shipped();
    WIR.asserts.deleteRule(WIR.asserts._keyOf('load:throughput'));
    assert.strictEqual(WIR.asserts._findingMark(NOTICE), 'fixed');
});

test('NIT-3: an edit of any other rule fixes it as well — the rule is not what is checked', () => {
    const WIR = shipped();
    WIR.asserts._retune('a-p95', 120, 'fail', 1);
    assert.strictEqual(WIR.document.countOf('asserts'), 1, 'precondition: one client edit');
    assert.strictEqual(WIR.asserts._findingMark(NOTICE), 'fixed');
});

test('NIT-3: Discard drafts stands it again', () => {
    const WIR = shipped();
    WIR.asserts._retune('load:throughput', 0.0012, 'fail', 0.0001);
    assert.strictEqual(WIR.asserts._findingMark(NOTICE), 'fixed', 'precondition');
    WIR.asserts.discardDrafts();
    assert.strictEqual(WIR.document.countOf('asserts'), 0, 'precondition: the draft is gone');
    assert.strictEqual(WIR.asserts._findingMark(NOTICE), null);
});

test('NIT-3: the file the report was generated with, opened again, is no draft and leaves it standing', () => {
    const WIR = shipped();
    open(WIR, { assertions: [OTHER], loadValidity: BLOCK });
    assert.ok(WIR.asserts._keyOf('load:throughput'), 'precondition: the page migrated the block, as the run does');
    assert.strictEqual(WIR.document.countOf('asserts'), 0, 'precondition: the same rules as the build');
    assert.strictEqual(WIR.asserts._findingMark(NOTICE), null);
    // An edit is a draft whose Download carries the rule and no block.
    WIR.asserts._retune('load:throughput', 0.0012, 'fail', 0.0001);
    assert.strictEqual(WIR.asserts._findingMark(NOTICE), 'fixed');
    assert.ok(!('loadValidity' in JSON.parse(WIR.document.text())), 'the Download writes no block');
});

test('NIT-3: only the notice itself is read this way — another warning under the id keeps its marks', () => {
    // A NO_MATCH-shaped warning filed under the migrated rule's id: it is about the rule, and an edit
    // of the rule is what it is marked by.
    const other = { severity: 'warning', ruleId: 'load:throughput', message: 'target Whole run matched nothing' };
    const WIR = shipped();
    assert.strictEqual(WIR.asserts._findingMark(other), null, 'an unedited rule');
    WIR.asserts._retune('load:throughput', 0.0012, 'fail', 0.0001);
    assert.strictEqual(WIR.asserts._findingMark(other), 'edited');
    // And the notice's sentence under another id is not the notice.
    const elsewhere = Object.assign({}, NOTICE, { ruleId: 'a-p95' });
    assert.strictEqual(WIR.asserts._findingMark(elsewhere), null);
});

// ---------------------------------------------------------------------------
// REV-1 — a renamed rule is compared with its "__proto__" key
// ---------------------------------------------------------------------------

/* An entry carrying an own "__proto__" key, as JSON.parse and Java both keep one. */
function withProto(id, value) {
    return JSON.parse('{"id":' + JSON.stringify(id) + ',"target":{"sampler":"Gone"},"metric":"p95",'
        + '"fail":{"gt":100},"__proto__":' + JSON.stringify(value) + '}');
}

const UNMATCHED = { severity: 'warning', ruleId: 'r', message: 'target Gone matched nothing in this run' };

test('REV-1: a rule renamed and given another "__proto__" value is not the file\'s rule renamed', () => {
    const WIR = page([withProto('r', { keep: 'one' })], [UNMATCHED]);
    assert.strictEqual(WIR.asserts._state.loadedRules[0].notJudged, 'NO_MATCH', 'precondition');
    const doc = JSON.parse(WIR.document.text());
    doc.assertions = [withProto('r2', { keep: 'two' })];
    open(WIR, doc);
    assert.ok(Object.prototype.hasOwnProperty.call(JSON.parse(WIR.document.text()).assertions[0], '__proto__'),
        'precondition: the draft writes its "__proto__" key');
    // Was 'edited': both copies lost "__proto__", so the rule read as the file's, renamed.
    assert.strictEqual(WIR.asserts._findingMark(UNMATCHED), 'gone');
});

test('REV-1: renamed with its "__proto__" value as the file had it, it is the file\'s rule, renamed', () => {
    const WIR = page([withProto('r', { keep: 'one' })], [UNMATCHED]);
    const doc = JSON.parse(WIR.document.text());
    doc.assertions = [withProto('r2', { keep: 'one' })];
    open(WIR, doc);
    // Renamed and still unmatched: the next run files the warning again under r2.
    assert.strictEqual(WIR.asserts._findingMark(UNMATCHED), 'edited');
});

// ---------------------------------------------------------------------------
// An automatic name that moves takes no finding with it
// ---------------------------------------------------------------------------

test('a problem stays its rule\'s when the rule before it goes and leaves it its name', () => {
    const limit = (sampler, fail) => ({ target: { sampler }, metric: 'p95', fail });
    const file = (second) => [limit('GET /api/v1/orders', { gt: 100 }), second];
    const about = (severity, ruleId) => ({ severity, ruleId, message: 'as the build said it' });
    [['error', limit('POST /api/v1/orders', { lt: 0 }), 'INVALID_RULE'],
        ['warning', limit('POST /api/v1/orders', { gt: 100 }), 'NO_MATCH']].forEach(([severity, second, notJudged]) => {
        const finding = about(severity, 'post-api-v1-orders-p95');
        const drop = () => {
            const host = { innerHTML: '' };
            const WIR = page(file(second), [finding], host);
            assert.strictEqual(WIR.asserts._state.loadedRules[1].id, finding.ruleId, 'precondition');
            assert.strictEqual(WIR.asserts._state.loadedRules[1].notJudged, notJudged, 'precondition');
            WIR.asserts.deleteRule(WIR.asserts._state.rules[0].key);
            assert.strictEqual(WIR.asserts._state.rules[0].id, 'api-v1-orders-p95', 'precondition: the name moved');
            return { WIR, says: host.innerHTML.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ') };
        };
        // Was 'gone', struck through under "None of the generated file's problems remains", beside the rule that had it.
        const { WIR, says } = drop();
        assert.strictEqual(WIR.asserts._findingMark(finding), 'moved', severity);
        assert.match(says, /^ 1 configuration problem .* this draft calls the rule api-v1-orders-p95 $/);
        if (severity === 'error') {
            const doc = JSON.parse(WIR.document.text());
            doc.assertions[0].fail = { gt: 100 };
            open(WIR, doc);
            assert.strictEqual(WIR.asserts._findingMark(finding), 'fixed', 'repaired under its new name');
        }
        WIR.asserts.deleteRule(WIR.asserts._state.rules[0].key);
        assert.strictEqual(WIR.asserts._findingMark(finding), 'gone', severity);
    });
});

test('a rule without a name whose request is corrected in the document is that rule, corrected', () => {
    const rule = (target) => ({ target, metric: 'p95', fail: { gt: 100 } });
    [[rule({ nothing: 1 }), { severity: 'error', ruleId: 'assertions[1]' }],
        [rule({ sampler: 'Nowhere' }), { severity: 'warning', ruleId: 'nowhere-p95' }]].forEach(([wrong, about]) => {
        const finding = Object.assign({ message: 'as the build said it' }, about);
        const WIR = page([OTHER, wrong], [finding]);
        const doc = JSON.parse(WIR.document.text());
        doc.assertions[1].target = { sampler: 'A' };
        open(WIR, doc);
        // Was 'gone' beside 2 changes: no text, id or request in the file says that it is the same rule.
        assert.deepStrictEqual([WIR.document.count(), WIR.asserts._findingMark(finding)], [1, 'fixed'], about.severity);
        assert.strictEqual(WIR.asserts._state.rules[1].draftState, 'edited');
    });
});

test('a problem filed under a place is the rule\'s at that place, also where another rule has that id', () => {
    const file = [{ target: { nothing: 1 }, metric: 'p95', fail: { gt: 100 } }, Object.assign({}, OTHER, { id: 'assertions[0]' })];
    const finding = { severity: 'error', ruleId: 'assertions[0]', message: 'as the build said it' };
    const after = (at) => {
        const WIR = page(file, [finding]);
        assert.deepStrictEqual(Array.from(WIR.asserts._state.rules, (r) => r.id), ['invalid-target-p95', 'assertions[0]'], 'precondition');
        WIR.asserts.deleteRule(WIR.asserts._state.rules[at].key);
        return WIR.asserts._findingMark(finding);
    };
    assert.strictEqual(after(0), 'gone', 'the rule that cannot be read is deleted');
    assert.notStrictEqual(after(1), 'gone', 'the good rule is deleted');
});

test('"deleted" is said of the rule, also where another rule has its name now', () => {
    const limit = (sampler) => ({ target: { sampler }, metric: 'p95', fail: { gt: 100 } });
    const host = { innerHTML: '' };
    const finding = { severity: 'warning', ruleId: 'api-v1-orders-p95', message: 'as the build said it' };
    const WIR = page([limit('GET /api/v1/orders'), limit('POST /api/v1/orders')], [finding], host);
    WIR.asserts.deleteRule(WIR.asserts._state.rules[0].key);
    assert.strictEqual(WIR.asserts._state.rules[0].id, finding.ruleId, 'precondition: the other rule has the name now');
    assert.match(host.innerHTML.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' '), / the rule is deleted in this draft $/);
});

test('one id on two rules: a finding is about the rule that has the problem, and the repeated id is fixed by either', () => {
    const rule = (sampler, fail) => ({ id: 'dup', target: { sampler }, metric: 'p95', fail: fail || { gt: 100 } });
    const twice = { severity: 'error', ruleId: 'dup', message: 'duplicate id — ids name JUnit testcases and CI/CD entries' };
    [[rule('Nowhere'), 'warning', null], [rule('A', { lt: 0 }), 'error', null]].forEach(([second, severity]) => {
        const about = { severity, ruleId: 'dup', message: 'as the build said it' };
        const marks = (change) => {
            const WIR = page([rule('A'), second], [twice, about]);
            change(WIR, WIR.asserts._state.rules.map((r) => r.key));
            return Array.from(WIR.asserts._state.findings, (f) => WIR.asserts._findingMark(f));
        };
        assert.deepStrictEqual(marks(() => {}), [null, null], severity);
        assert.deepStrictEqual(marks((W, keys) => W.asserts.deleteRule(keys[0])), ['fixed', null], severity + ': the good one deleted');
        assert.deepStrictEqual(marks((W, keys) => W.asserts.deleteRule(keys[1])), ['fixed', 'gone'], severity + ': the bad one deleted');
        assert.deepStrictEqual(marks((W) => { const doc = JSON.parse(W.document.text()); doc.assertions[1].id = 'other'; open(W, doc); }),
            ['fixed', 'edited'], severity + ': the bad one renamed');
    });
});

test('three rules of one id: each of the two findings goes with one of them', () => {
    const rule = (gt) => ({ id: 'dup', target: { sampler: 'A' }, metric: 'p95', fail: { gt } });
    const twice = () => ({ severity: 'error', ruleId: 'dup', message: 'duplicate id — ids name JUnit testcases and CI/CD entries' });
    const WIR = page([rule(100), rule(200), rule(300)], [twice(), twice()]);
    const marks = () => Array.from(WIR.asserts._state.findings, (f) => WIR.asserts._findingMark(f));
    assert.deepStrictEqual(marks(), [null, null]);
    WIR.asserts.deleteRule(WIR.asserts._state.rules[1].key);
    assert.deepStrictEqual(marks(), [null, 'fixed']);
    WIR.asserts.deleteRule(WIR.asserts._state.rules[0].key);
    assert.deepStrictEqual(marks(), ['fixed', 'fixed']);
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
        console.log('       ' + (e && e.message ? e.message.split('\n')[0] : e));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
