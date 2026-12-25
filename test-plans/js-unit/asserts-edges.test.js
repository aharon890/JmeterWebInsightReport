/**
 * The edges of the Asserts tab's own judge that no other test held: each case here was a change of report.js that every
 * js-unit test let pass (mutation testing, `test-plans/scripts/mutation-test.mjs page --scope client-judge`). Expected
 * values are worked out by hand from the documented rules; where Java has the same edge, ClientJudgeEdgesTest holds it.
 */
'use strict';

const assert = require('assert');
const { loadReportJs, loadReportPage } = require('./harness');

const WIR = loadReportJs();
const A = WIR.asserts;

const tests = [];
const test = (name, fn) => tests.push({ name, fn });
const plain = (v) => JSON.parse(JSON.stringify(v === undefined ? null : v));

const sampler = (name, over) => Object.assign({ name, count: 100, errorCount: 0, errorRate: 0, mean: 100, p95: 200 }, over);
const run = (samplers, over) => Object.assign({
    samplers, overall: { totalSamples: 200, errorRate: 0, mean: 100, throughput: 5, p95: 200 }
}, over);
const judge = (rule, data) => A.evaluate([A._ruleFromJson(rule, 0)], data).rules[0];
/** The samplers a target selects: a rule no value can fail names them all. */
const selected = (target, data) => judge({ id: 'r', target, metric: 'p95', fail: { gt: 1e9 } }, data).results.map((m) => m.sampler);
const same = (actual, expected, why) => assert.deepStrictEqual(plain(actual), expected, why);

// ---------------------------------------------------------------------------
// which samplers a rule judges
// ---------------------------------------------------------------------------

test('a quoted part of a pattern is literal wherever it stands and however often', () => {
    const data = run(['a.b', 'aXb', 'a.bc.d', 'a.bcXd', 'GET /a.b', 'GET /aXb', 'GET /a.b/1', 'xa.b', 'xaXb'].map((n) => sampler(n)));
    for (const [pattern, names] of [
        ['\\Qa.b\\E', ['a.b']], ['a.b', ['a.b', 'aXb']],
        ['\\Qa.b\\E\\Qc.d\\E', ['a.bc.d']], ['\\Qa.b\\Ec.d', ['a.bc.d', 'a.bcXd']],
        ['GET \\Q/a.b\\E.*', ['GET /a.b', 'GET /a.b/1']], ['\\Qa.b\\E.*', ['a.b', 'a.bc.d', 'a.bcXd']],
        ['\\Qa.b', ['a.b']], ['x\\Qa.b', ['xa.b']]]) {
        same(selected({ match: 'regex:' + pattern }, data), names, pattern);
    }
});

test('a pattern that is none refuses the rule, as a target and as an exclusion; an absent exclusion excludes nothing', () => {
    const data = run([sampler('A'), sampler('B')]);
    for (const target of [{ match: 'regex:(' }, { match: '*', exclude: ['regex:('] }, { match: '*', exclude: ['A', 'regex:('] }]) {
        const r = judge({ id: 'r', target, metric: 'p95', fail: { gt: 1 } }, data);
        same([r.status, r.notJudged, r.notJudgedDetail, r.results], ['NOT_JUDGED', 'INVALID_RULE', 'pattern is not valid', []]);
        same(loadReportJs(data).asserts._resolvedNames(A._ruleFromJson({ id: 'r', target, metric: 'p95' }, 0)), []);
    }
    same(selected({ match: '*', exclude: [null] }, data), ['A', 'B']);
    same(selected({ match: '*', exclude: 'A' }, data), ['A', 'B'], 'an exclusion is a list');
});

test('a list of names judges each once, and only those that ran', () => {
    const data = run([sampler('A'), sampler('B')]);
    same(selected({ samplers: ['B', 'A', 'B', 'gone'] }, data), ['B', 'A']);
    const P = loadReportJs(data).asserts;
    same(P._resolvedNames({ target: { kind: 'samplers' } }), []);
    same(P._resolvedNames({ target: { kind: 'invalid', text: 'no target' } }), []);
    same(P._resolvedNames({ target: null }), []);
});

test('a rule keeps its own copy of the names, and a target that is no object is none', () => {
    const names = ['A'];
    const rule = A._ruleFromJson({ id: 'r', target: { samplers: names }, metric: 'p95', fail: { gt: 1 } }, 0);
    names.push('B');
    same(rule.target.samplers, ['A']);
    same(A._ruleFromJson({ id: 'r', target: { match: '*' }, metric: 'p95' }, 0).target.exclude, []);
    for (const target of [undefined, null, 'A', 5, ['A']]) {
        const r = judge({ id: 'r', target, metric: 'p95', fail: { gt: 1 } }, run([sampler('A')]));
        assert.ok(String(r.notJudgedDetail).startsWith('no target — add one of'), String(r.notJudgedDetail));
    }
    // A blank form is no form, so the other one stands alone.
    same(A._ruleFromJson({ id: 'r', target: { sampler: 'A', scope: ' ' }, metric: 'p95' }, 0).target.kind, 'sampler');
});

// ---------------------------------------------------------------------------
// the number a rule judges
// ---------------------------------------------------------------------------

test('a number the run does not have is no value, never 0', () => {
    for (const missing of [undefined, null]) {
        const data = run([sampler('A', { mean: missing, p95: missing })], { overall: { totalSamples: 1, mean: missing, p95: missing } });
        for (const metric of ['mean', 'p95', 'p99.9']) for (const target of [{ sampler: 'A' }, { scope: 'overall' }]) {
            const r = judge({ id: 'r', target, metric, fail: { lt: 5 } }, data);
            same([r.status, r.notJudged, r.results[0].actual], ['NOT_JUDGED', 'NO_VALUE', null], metric + ' ' + missing);
        }
    }
    // A percentile the run kept only for the rules is read from there, under either spelling.
    for (const key of ['85', '85.0']) {
        const r = judge({ id: 'r', target: { sampler: 'A' }, metric: 'p85', fail: { gt: 1 } },
            run([sampler('A')], { assertPercentiles: { A: { [key]: 170 } } }));
        assert.strictEqual(r.results[0].actual, 170, key);
    }
});

test('the whole run is judged only when it has samples, and is named in words', () => {
    const rule = { id: 'r', target: { scope: 'overall' }, metric: 'mean', fail: { gt: 1 } };
    for (const data of [{}, run([]), run([], { overall: null }), run([], { overall: { totalSamples: 0, mean: 5 } })]) {
        if (data.overall && data.overall.totalSamples) continue;
        const r = judge(rule, data);
        same([r.status, r.notJudged, r.matched, r.results], ['NOT_JUDGED', 'NO_MATCH', 0, []]);
    }
    same(judge(rule, run([])).results, [{ sampler: 'Whole run', actual: 100, status: 'FAIL' }]);
    same(judge({ id: 'r', target: { match: '*' }, metric: 'mean', fail: { gt: 1 } }, {}).results, [], 'a page with no samplers');
});

test('errors of a kind are counted per sampler, and over the whole run without those inside a transaction', () => {
    const samplers = [sampler('A'), sampler('T'), sampler('child', { parent: 'T' })];
    const errors = [
        { samplerName: 'A', occurrenceCount: 6, topLevelOccurrenceCount: 0, responseCode: '503', errorClass: 'protocol' },
        { samplerName: 'A', occurrenceCount: 4, topLevelOccurrenceCount: 4, responseCode: '404', errorClass: 'protocol' },
        { samplerName: 'child', occurrenceCount: 5, topLevelOccurrenceCount: 0, errorClass: 'transport' }];
    const value = (metric, target, list) => judge({ id: 'r', target, metric, fail: { gte: 0 } },
        run(samplers, { errorSummaries: list })).results[0].actual;
    const whole = { scope: 'overall' }, a = { sampler: 'A' }, child = { sampler: 'child' };
    assert.strictEqual(value('errorCount:code=5*', a, errors), 6);
    assert.strictEqual(value('errorRate:code=5*', whole, errors), 0, 'all six ran inside a transaction');
    assert.strictEqual(value('errorRate:class=protocol', a, errors), 10, '10 of 100');
    assert.strictEqual(value('errorRate:class=protocol', whole, errors), 2, '4 of 200');
    assert.strictEqual(value('errorCount:code=*', child, errors), 5, 'an error with no code has the empty one');
    assert.strictEqual(value('errorCount:code=u*', child, errors), 0, 'not the word undefined');
    assert.strictEqual(value('errorRate:class=protocol', whole, undefined), 0, 'a run with no errors');
    // A payload written before the top-level count: the names that ran on their own.
    const before = [{ samplerName: 'A', occurrenceCount: 6, responseCode: '503' }, { sampler: 'T', count: 3, responseCode: '503' },
        { samplerName: 'T', responseCode: '503' }, { samplerName: 'child', occurrenceCount: 5, responseCode: '503' }];
    assert.strictEqual(value('errorRate:code=5*', whole, before), 4.5, '9 of 200');
    assert.strictEqual(value('errorCount:code=5*', { sampler: 'T' }, before), 3);
    // -1 is "not known", never a count to take away.
    assert.strictEqual(value('errorRate:code=5*', whole, [Object.assign({}, before[0], { topLevelOccurrenceCount: -1 })]), 3, '6 of 200');
});

// ---------------------------------------------------------------------------
// a metric's name
// ---------------------------------------------------------------------------

test('a class is read in any case, letter by letter as Java compares them', () => {
    for (const [written, token] of [['PROTOCOL', 'protocol'], ['nonprotocol', 'nonProtocol'], ['TranSport', 'transport'],
        ['tran\u017fport', 'transport'], ['protocox', null], ['protoco', null], ['tranßport', null]]) {
        assert.strictEqual(A._canonicalMetric('errorRate:class=' + written), token && 'errorRate:class=' + token, written);
    }
});

test('a selector that cannot be read is told its own mistake', () => {
    const why = (metric) => A._whyUnusable(A._ruleFromJson({ id: 'r', target: { sampler: 'A' }, metric, fail: { gt: 1 } }, 0));
    const written = 'a selector must be written key=value, e.g. errorRate:class=nonProtocol';
    for (const metric of ['errorRate:', 'errorRate:class', 'errorRate:=protocol', 'errorRate:class=', 'errorRate:class= ', 'errorRate:=']) {
        assert.strictEqual(why(metric), written, metric);
    }
    assert.ok(why('errorRate:size=5').startsWith("unknown selector 'size'"), why('errorRate:size=5'));
    assert.ok(why('errorRate:class=5*').startsWith("unknown error class '5*'"), why('errorRate:class=5*'));
    assert.ok(why('errorRate:class=regex:(').startsWith("unknown error class 'regex:('"), why('errorRate:class=regex:('));
    assert.ok(why('errorRate:code=regex:(').startsWith("'regex:(' is not a valid pattern"), why('errorRate:code=regex:('));
    assert.ok(why(':class=protocol').startsWith("'' is not a metric"), why(':class=protocol'));
    assert.ok(why('cpu:class=protocol').startsWith("'cpu' is not a metric"), why('cpu:class=protocol'));
    assert.ok(why('mean:class=protocol').startsWith("'mean' does not take a selector"), why('mean:class=protocol'));
    assert.strictEqual(why('errorRate:code=5*'), null);
    for (const none of [undefined, null, '', 'p', 'p0', 'p100']) {
        assert.ok(String(why(none)).startsWith("unknown metric '"), String(none));
    }
});

test('only a band that points down can be out of reach', () => {
    const why = (fail) => A._whyUnusable(A._ruleFromJson({ id: 'r', target: { sampler: 'A' }, metric: 'mean', fail }, 0));
    for (const fail of [{ gt: 0 }, { gte: 0 }, { gt: -1 }, { lte: 0 }, { lt: 0.1 }]) assert.strictEqual(why(fail), null, JSON.stringify(fail));
    for (const fail of [{ lt: 0 }, { lte: -0.1 }]) assert.ok(why(fail).startsWith('fail can never fire'), JSON.stringify(fail));
    same(A._bandFromJson('gt 5', 'fail', []) === undefined, true, 'text is no band');
});

// ---------------------------------------------------------------------------
// the worst match, how far past its limit, and how much of it was used
// ---------------------------------------------------------------------------

const judged = (status, fail, values, over) => Object.assign({
    id: 'x' + (judged.n = (judged.n || 0) + 1), metric: 'p95', unit: 'ms', status, fail, matched: values.length,
    results: values.map((v, i) => ({ sampler: 'S' + i, actual: v, status: Array.isArray(status) ? status[i] : status }))
}, over);

test('the margin is the share of the limit a value is past it, whichever way the limit points', () => {
    const margin = (op, limit, values, status) => A._breachMargin(judged(status || 'FAIL', { op, value: limit }, values));
    assert.strictEqual(margin('gt', 100, [150, 120]), 0.5);
    assert.strictEqual(margin('gte', 100, [150, 120]), 0.5);
    assert.strictEqual(margin('lt', 100, [40, 75]), 0.6);
    assert.strictEqual(margin('lte', 100, [40, 75]), 0.6);
    assert.strictEqual(margin('gt', 100, [25], 'PASS'), -0.75);
    for (const [why, rule] of [
        ['no rule', null], ['nothing judged', judged('NOT_JUDGED', { op: 'gt', value: 1 }, [])],
        ['no limit', judged('PASS', undefined, [5])], ['a limit of 0', judged('FAIL', { op: 'gt', value: 0 }, [5])],
        ['a limit with no number', judged('FAIL', { op: 'gt' }, [5])], ['a limit of null', judged('FAIL', { op: 'gt', value: null }, [5])],
        ['a value of null', judged('FAIL', { op: 'gt', value: 1 }, [null])], ['no value', judged('FAIL', { op: 'gt', value: 1 }, [undefined])]]) {
        assert.strictEqual(A._breachMargin(rule), -Infinity, why + ' sorts last');
    }
});

test('the worst match is the furthest past its limit, whatever comes first, and one with a value before one with none', () => {
    const worst = (op, values) => { const a = A._attainment(judged('FAIL', { op, value: 100 }, values), {}); return a && a.actual; };
    for (const op of ['gt', 'gte']) {
        assert.strictEqual(worst(op, [150, 300, 200]), 300, op);
        assert.strictEqual(worst(op, [null, 150]), 150, op + ', none first');
        assert.strictEqual(worst(op, [150, null, undefined]), 150, op + ', none last');
        assert.strictEqual(worst(op, [undefined, 150]), 150, op);
    }
    for (const op of ['lt', 'lte']) {
        assert.strictEqual(worst(op, [50, 20, 30]), 20, op);
        assert.strictEqual(worst(op, [50, null, undefined]), 50, op + ', none last');
        assert.strictEqual(worst(op, [null, 50]), 50, op + ', none first');
    }
    // A match that was not judged is no match, whatever it holds.
    const mixed = judged('FAIL', { op: 'gt', value: 100 }, [900, 150]);
    mixed.results[0].status = 'NOT_JUDGED';
    assert.strictEqual(A._attainment(mixed, {}).actual, 150);
});

test('the share of a limit that was used, and none where there is nothing to divide', () => {
    const used = (status, fail, values) => { const a = A._attainment(judged(status, fail, values), {}); return a && a.consumed; };
    assert.strictEqual(used('PASS', { op: 'gt', value: 200 }, [50]), 0.25);
    assert.strictEqual(used('PASS', { op: 'gte', value: 200 }, [50]), 0.25);
    assert.strictEqual(used('PASS', { op: 'lt', value: 50 }, [200]), 0.25);
    assert.strictEqual(used('PASS', { op: 'lte', value: 50 }, [200]), 0.25);
    for (const [why, got] of [
        ['a limit of 0', used('FAIL', { op: 'gt', value: 0 }, [5])], ['a value of 0 under a floor', used('FAIL', { op: 'lt', value: 5 }, [0])],
        ['a limit of null', used('FAIL', { op: 'gt', value: null }, [5])], ['no number', used('FAIL', { op: 'lt' }, [5])],
        ['a value of null', used('FAIL', { op: 'gt', value: 5 }, [null])], ['no value', used('FAIL', { op: 'lt', value: 5 }, [undefined])],
        ['no fail band', used('PASS', undefined, [5])], ['not judged', used('NOT_JUDGED', { op: 'gt', value: 5 }, [5])]]) {
        assert.strictEqual(got, null, why);
    }
    assert.strictEqual(A._attainment(null, {}), null);
    for (const rule of [null, judged('NOT_JUDGED', { op: 'gt', value: 5 }, [5]), judged('PASS', undefined, [5])]) {
        assert.strictEqual(A._attainmentOf(rule), null);
    }
});

test('a level clicked on a chart becomes a limit a person would have chosen, on the side that fails the run', () => {
    const band = (metric, value) => { const b = A._chartBand(metric, value); return [b.op, Number(b.value.toPrecision(12))]; };
    // Lower is worse: a floor, rounded down, away from the value it protects
    for (const [value, floor] of [[4.7, 4], [4, 4], [3.9, 3], [2.4, 2], [1.4, 1], [1, 1], [10, 10], [99, 75], [0.0034, 0.003], [260, 250]]) {
        assert.deepStrictEqual(band('throughput', value), ['lt', floor], 'throughput ' + value);
    }
    assert.deepStrictEqual(band('apdex', 0.94), ['lt', 0.75]);
    assert.deepStrictEqual(band('receivedKbPerSec', 160), ['lt', 150]);
    // Higher is worse: a ceiling, rounded up
    for (const [value, ceiling] of [[812, 1000], [750, 750], [751, 1000], [4.1, 5], [3.1, 4], [2.6, 3], [1.1, 1.5], [1, 1], [0.0034, 0.004]]) {
        assert.deepStrictEqual(band('p95', value), ['gt', ceiling], 'p95 ' + value);
    }
    assert.deepStrictEqual(band('p95', 0), ['gt', 0], 'nothing to round');
    assert.deepStrictEqual(band('throughput', 0), ['lt', 0]);
});

// ---------------------------------------------------------------------------
// what the Samplers table says about a sampler
// ---------------------------------------------------------------------------

test('a sampler and each of its numbers carry the worst verdict of all the rules on them, in either order', () => {
    const rules = [
        { id: 'ok', target: { sampler: 'A' }, metric: 'p95', fail: { gt: 900 } },
        { id: 'warns', target: { sampler: 'A' }, metric: 'p95', warn: { gt: 150 } },
        { id: 'fails', target: { sampler: 'A' }, metric: 'mean', fail: { gt: 50 } },
        { id: 'blind', target: { sampler: 'A' }, metric: 'latency', fail: { gt: 1 } },
        { id: 'broken', target: { sampler: 'A' }, metric: 'p95' }];
    const data = run([sampler('A'), sampler('B')]);
    for (const list of [rules, rules.slice().reverse()]) {
        const result = A.evaluate(list.map((r, i) => A._ruleFromJson(r, i)), data);
        const P = loadReportPage(Object.assign({
            runId: 'worst-of-a-sampler', annotationsDocument: { assertions: list }, assertions: plain(result.rules), gate: plain(result.gate)
        }, data)).asserts;
        const index = P._verdictsBySampler();
        same(Object.keys(index), ['A'], 'B is judged by no rule');
        assert.strictEqual(index.A.worst, 'FAIL');
        same([index.A.byMetric.p95.worst, index.A.byMetric.mean.worst], ['WARN', 'FAIL']);
        same(index.A.rules.map((p) => p.rule.id).sort(), ['fails', 'ok', 'warns'], 'a rule that judged nothing says nothing');
        assert.strictEqual(P._verdictsBySampler(), index, 'worked out once a render');
    }
});

test('the title of a cell names the rule that decides it: the worst, and the first of equals', () => {
    const title = (limits) => {
        const list = limits.map(([id, gt]) => ({ id, target: { sampler: 'A' }, metric: 'p95', fail: { gt } }));
        const data = run([sampler('A')]);
        const result = A.evaluate(list.map((r, i) => A._ruleFromJson(r, i)), data);
        return loadReportPage(Object.assign({
            runId: 'title-of-a-cell', annotationsDocument: { assertions: list }, assertions: plain(result.rules), gate: plain(result.gate)
        }, data)).asserts._cellTitle('A', 'p95');
    };
    assert.ok(title([['held', 900], ['broken', 150]]).includes(' · broken · '), title([['held', 900], ['broken', 150]]));
    assert.ok(title([['broken', 150], ['held', 900]]).includes(' · broken · '));
    assert.ok(title([['first', 150], ['second', 100]]).includes(' · first · '));
});

// ---------------------------------------------------------------------------
// what a rule may say
// ---------------------------------------------------------------------------

test('a selector with no equals sign, or a half of one, is no metric', () => {
    for (const metric of ['errorRate:codes', 'errorRate:code5', 'errorCount:classy', 'errorRate:=5', 'errorRate:code=', 'errorRate:']) {
        assert.strictEqual(A._canonicalMetric(metric), null, metric);
        same(judge({ id: 'r', target: { scope: 'overall' }, metric, fail: { gt: 1 } }, run([])).notJudged, 'INVALID_RULE', metric);
    }
});

test('a limit is a number, or a number written as text, and nothing else', () => {
    const band = (gt) => { const problems = []; return [plain(A._bandFromJson({ gt }, 'fail', problems)), problems.length]; };
    same(band(5), [{ op: 'gt', value: 5 }, 0]);
    same(band('5'), [{ op: 'gt', value: 5 }, 0]);
    for (const other of [[5], ['5'], true, false, null, {}, 'five', '']) same(band(other), [null, 1], JSON.stringify(other));
});

// ---------------------------------------------------------------------------
// the retired loadValidity block
// ---------------------------------------------------------------------------

test('a loadValidity block becomes one rule, only when it declares one and none is there', () => {
    const migrate = (block, assertions) => A._migrateLoadValidity({ assertions, loadValidity: block });
    const fail = { tolerance: 0.1 };
    const one = migrate({ target: 100, fail });
    same([one.length, one[0].id, one[0].fail.lt, one[0].warn === undefined], [1, 'load:throughput', 90, true]);
    same(migrate({ target: '100', warn: {}, metric: null })[0].warn, { lt: 100 }, 'no tolerance is none');
    for (const metric of [null, undefined, '', ' ']) same(migrate({ target: 100, fail, metric })[0].id, 'load:throughput', String(metric));
    for (const nothing of [null, 'x', [], {}, { target: 100 }, { target: 100, fail: null, warn: null }, { target: 100, fail: 'x', warn: 5 },
        { target: 0, fail }, { target: -1, fail }, { fail }, { target: ' ', fail }, { target: null, fail }]) {
        same(migrate(nothing), [], JSON.stringify(nothing));
    }
    // Beside entries of every kind, and only once whatever the case of the id.
    const others = [null, 'text', {}, { id: null }, { id: 5 }];
    assert.strictEqual(migrate({ target: 100, fail }, others).length, others.length + 1);
    assert.strictEqual(migrate({ target: 100, fail }, [{ id: 'LOAD:Throughput' }]).length, 1);
    assert.strictEqual(migrate({ target: 100, fail, metric: 'mean' }, [{ id: 'load:throughput' }]).length, 2);
});

test('a loadValidity number that is not finite is refused under the name the file gives it', () => {
    const why = (block) => A._whyUnusable(A._ruleFromJson(A._migrateLoadValidity({ loadValidity: block })[0], 0));
    for (const [text, says] of [['INF', 'Infinity'], ['Infinity', 'Infinity'], ['-INF', '-Infinity'], ['-Infinity', '-Infinity'], ['NaN', 'NaN']]) {
        assert.ok(why({ target: text, fail: { tolerance: 0.1 } }).startsWith('loadValidity.target must be a finite number, not ' + says + ' '), text);
        assert.ok(why({ target: 100, fail: { tolerance: text } }).startsWith('loadValidity.fail.tolerance must be a finite number, not ' + says + ' '), text);
    }
    assert.strictEqual(why({ target: 100, fail: { tolerance: 0.1 } }), null);
});

test('starting limits: an error rate has room for a few errors, an Apdex stays under 1, a floor stays above 0', () => {
    const seed = (...of) => JSON.stringify(A._seedBands(...of));
    const bands = (op, warn, fail) => JSON.stringify({ warn: warn === null ? null : { op, value: warn }, fail: { op, value: fail } });
    assert.strictEqual(seed('errorRate', 0), bands('gt', 0.4, 0.5), 'no error at all: half a percent, and 80 % of it');
    assert.strictEqual(seed('errorRate', 0.1), bands('gt', 0.4, 0.5));
    assert.strictEqual(seed('apdex', 0.9), bands('lt', 0.76, 0.72), '20 % below, and 16 %');
    assert.strictEqual(seed('apdex', 1, 0, 0.8), bands('lt', null, 0.99), 'a perfect score leaves room for no warning');
    assert.strictEqual(seed('throughput', 100, 1, 0.8), bands('lt', 20, 1), 'a floor of zero could never fail: 1 % of the run');
    assert.strictEqual(seed('throughput', 100, 0.2, 1), bands('lt', 84, 80), 'a warning on the limit itself moves a fifth of the way to the run');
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
        console.log('       ' + (e && e.message ? e.message.split('\n').slice(0, 8).join(' | ') : e));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
