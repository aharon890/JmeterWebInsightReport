/**
 * The comparison with JMeter that R09 runs (test-plans/playwright/campaign/jmeter-vs-web-insight-report.mjs) and the list of
 * failed requests on the Errors tab (C-0822): what it expects there, from the results file. The report keeps the first 500 failed
 * requests it gets and lists them by start, sampler and user; the file has them as they ended. The comparison took the file's
 * order, and called a right report wrong as soon as the failed requests of two users overlapped.
 *
 * Also what its "Run report vs rebuilt" takes for the same: the allowance for the last digits of a calculated figure let a time
 * since 1970 be up to 1.8 seconds off (C-0823).
 *
 * The test beds' copy has the same rule, with tests that compare whole pages (scripts/jmeter/jmeter-vs-web-insight-report.test.mjs).
 * No JMeter, no report: the results files are written here.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { pathToFileURL } = require('url');

const COMPARISON = path.join(__dirname, '..', 'playwright', 'campaign', 'jmeter-vs-web-insight-report.mjs');
const HEADER = 'timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,bytes,sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect';

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const failed = (start, elapsed, label, user = 'users 1-1', { stamp = start, idle = 0 } = {}) => ({ start, end: start + elapsed, label, user,
    row: `${stamp},${elapsed},${label},500,Internal Server Error,${user},text,false,,100,50,8,8,http://x/,20,${idle},1` });
const transaction = (start) => ({ row: `${start},900,Checkout,,"Number of samples in transaction : 2, number of failing samples : 1",users 1-1,,false,,100,50,1,1,,25,0,1` });
/** The own row of a transaction with a parent sample ("Generate parent sample"), which the file has before the rows of its steps; idle: its pauses. */
const parent = (start, end, steps, user, idle = 0) => ({ row: `${start},${end - start - idle},Checkout,500,"Number of samples in transaction : ${steps}, number of failing samples : ${steps}",${user},,false,,100,50,8,8,,0,${idle},0` });
const byStart = (failures) => [...failures].sort((a, b) => a.start - b.start);
const listed = (failures) => failures.map((f) => [f.start, f.label, '500']);

/** What the comparison expects of a report over this results file; records: what the report of the run lists; names: the file has the users' names. */
async function expected(file, { startIsTimestamp = true, records = null, names = true, say = null } = {}) {
    const { readResultsFile, expectedErrorRecords } = await import(pathToFileURL(COMPARISON).href);
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'error-list-'));
    try {
        const results = path.join(dir, 'results.jtl');
        const name = HEADER.split(',').indexOf('threadName');
        fs.writeFileSync(results, [HEADER, ...file.map((f) => f.row)].map((l) => (names ? l : l.split(',').filter((_, i) => i !== name).join(','))).join('\n') + '\n');
        const recordsOfTheRun = (records || []).map((f) => ({ timestamp: f.start, sampler: f.label, code: '500', thread: f.user }));
        const jtl = await readResultsFile(results, { startIsTimestamp, apdexThreshold: 500, apdexToleratedThreshold: 1500, recordsOfTheRun });
        return say ? say(jtl) : expectedErrorRecords(jtl, jtl.swaps).expected;
    } finally {
        fs.rmSync(dir, { recursive: true, force: true });
    }
}

test('failed requests that overlap are listed by their start, a transaction\'s own row left out', async () => {
    const home = failed(1500, 300, 'Home'), search = failed(1000, 2000, 'Search', 'users 1-2');
    assert.deepStrictEqual(await expected([home, transaction(1400), search]), listed([search, home]));
});

test('failed requests that began at the same time are listed by sampler, then by user', async () => {
    const { readResultsFile, expectedErrorRecords } = await import(pathToFileURL(COMPARISON).href);
    assert.ok(readResultsFile && expectedErrorRecords);
    const file = [failed(1000, 150, 'pay', 'users 1-2'), failed(1000, 200, 'Pay', 'users 1-3'), failed(900, 600, 'Search')];
    assert.deepStrictEqual(await expected(file), listed([file[2], file[1], file[0]]));
    // the user decides between two of one sampler: seen by the code each got
    const two = [['users 1-2', '503'], ['users 1-10', '500']].map(([user, code]) => ({ row: failed(1000, 100, 'Pay', user).row.replace(',500,', `,${code},`) }));
    assert.deepStrictEqual((await expected(two)).map((r) => r[2]), ['500', '503'], 'as text: "users 1-10" before "users 1-2"');
});

test('a file stamped by the end: the start is worked out, the pause too', async () => {
    const file = [failed(3200, 100, 'Home', 'users 1-1', { stamp: 3500, idle: 200 }), failed(1000, 3000, 'Search', 'users 1-2', { stamp: 4000 })];
    assert.deepStrictEqual(await expected(file, { startIsTimestamp: false }), listed([file[1], file[0]]));
});

// 520 failed requests of 8 users that begin 10 ms apart and take 30 ms, but for the one of the eighth, which takes a minute: the 101st
// by start, the last to end
const MANY = Array.from({ length: 520 }, (_, i) => failed(1000 + 10 * i, i === 100 ? 60000 : 30, 'Search', `users 1-${i === 100 ? 8 : i % 7 + 1}`)).sort((a, b) => a.end - b.end);

test('past 500: the first 500 of the file are kept, then sorted', async () => {
    const right = listed(byStart(MANY.slice(0, 500)));
    assert.deepStrictEqual(await expected(MANY), right);
    assert.deepStrictEqual(await expected(MANY, { records: byStart(MANY.slice(0, 500)) }), right);
});

test('past 500: the report of the run may list one that the file has after its 500th, for one before', async () => {
    const swapped = byStart([...MANY.slice(0, 498), MANY[499], MANY[501]]);
    assert.deepStrictEqual(await expected(MANY, { records: swapped }), listed(swapped));
    // one lost at the beginning for the 501st, or one from the end of the file, is no such change of places
    for (const wrong of [MANY.slice(1, 501), [...MANY.slice(0, 499), MANY[518]]])
        assert.notDeepStrictEqual(await expected(MANY, { records: byStart(wrong) }), listed(byStart(wrong)));
});

/** n requests of these users in turn, one failed request every 10 ms; at(i): when the i-th began */
const inTurn = (n, users, at = (i) => 1000 + 10 * i) => Array.from({ length: n }, (_, i) => failed(at(i), 5, 'Search', users[i % users.length]));
const usersOf = (n, name = 'users 1-') => Array.from({ length: n }, (_, i) => `${name}${i + 1}`);

test('past 500: any distance is right for a user\'s next request', async () => {
    // JMeter lacked processor time: the file got this request 900 requests after the report
    const others = inTurn(1400, usersOf(7)), held = failed(5000, 5, 'Search', 'users 1-8');
    const file = [...others.slice(0, 1300), held, ...others.slice(1300)], right = byStart([...file.slice(0, 499), held]);
    assert.deepStrictEqual(await expected(file, { records: right }), listed(right));
});

test('past 500: all requests of a transaction with a parent sample come at once', async () => {
    // 4 users, transactions of 10 failed requests: the report got the 51st before the 50th, 10 places for 4 users
    const file = inTurn(600, usersOf(4).flatMap((u) => Array(10).fill(u)));
    const rows = file.flatMap((f, i) => (i % 10 ? [f] : [parent(f.start, f.start + 95, 10, f.user), f]));
    const right = [...file.slice(0, 490), ...file.slice(500, 510)], gap = byStart([...file.slice(0, 480), ...file.slice(490, 500), ...file.slice(520, 530)]);
    assert.deepStrictEqual(await expected(rows, { records: right }), listed(right));
    // a user's transaction left out, though his next one is listed
    assert.notDeepStrictEqual(await expected(rows, { records: gap }), listed(gap));
});

// JMeter hands on what a user did before he begins anything new. Of a user none of whose requests is listed, "his first ones, none left out in
// between" said nothing, and a list that lacked all his failed requests was taken for right (F-876).
test('past 500: a list that lacks all failed requests of one user is wrong, one that lacks his last is right', async () => {
    const file = inTurn(1112, usersOf(12)), isHis = (f) => f.user === 'users 1-5';
    const without = (from, isLost) => {
        const l = from.slice(0, 500).filter((f) => !isLost(f));
        return byStart([...l, ...from.slice(500).filter((f) => !isLost(f)).slice(0, 500 - l.length)]);
    };
    const lost = without(file, isHis), last = file.slice(0, 500).filter(isHis).pop(), late = without(file, (f) => f === last);
    assert.strictEqual(file.slice(0, 500).filter(isHis).length, 42);
    assert.deepStrictEqual(await expected(file, { records: lost }), listed(file.slice(0, 500)), 'the file\'s own list is expected');
    assert.deepStrictEqual(await expected(file, { records: late }), listed(late), 'handed on after the 500th');
    // nobody can tell when the request of a user came who did nothing after it
    const once = failed(2002, 5, 'Search', 'users 1-99'), more = [...file.slice(0, 101), once, ...file.slice(101)];
    const left = without(more, (f) => f === once);
    assert.deepStrictEqual(await expected(more, { records: left }), listed(left));
});

test('past 500: the requests of a transaction with a parent sample are handed on when it ends, not when its next step begins', async () => {
    const others = inTurn(600, usersOf(4)), steps = [failed(5003, 5, 'Cart', 'users 1-9'), failed(5603, 5, 'Pay', 'users 1-9')];
    const file = [...others.slice(0, 498), parent(5003, 5993, 2, 'users 1-9', 980), ...steps, ...others.slice(498), failed(8000, 5, 'Cart', 'users 1-9')];
    assert.deepStrictEqual(await expected(file, { records: others.slice(0, 500) }), listed(others.slice(0, 500)));
});

for (const [of, ...names] of [['one thread group', 'host1-users 1-', 'host2-users 1-'], ['a thread group each', 'host1-browse 1-', 'host2-buy 2-']]) test(`past 500: the batches of several load generators may come to the report in another order (${of})`, async () => {
    const [a, b] = names.map((name, i) => inTurn(400, usersOf(3, name), (n) => 1000 + 10 * n + 3 * i));
    const batches = [a, b, a, b, a, b, a].flatMap((of, i) => of.slice(100 * (i >> 1), 100 * (i >> 1) + 100));
    const other = byStart([...a.slice(0, 200), ...b.slice(0, 300)]);
    assert.deepStrictEqual(await expected(batches, { records: other }), listed(other));
    // all of one user of the second, the next ones of the first in their place
    const rest = other.filter((f) => f.user !== `${names[1]}2`), lost = byStart([...rest, ...a.slice(200, 700 - rest.length)]);
    assert.notDeepStrictEqual(await expected(batches, { records: lost }), listed(lost));
});

test('past 500, a results file without the users\' names: a changed place is not judged', async () => {
    const swapped = byStart([...MANY.slice(0, 498), MANY[499], MANY[501]]), why = (jtl) => jtl.swaps.notJudged;
    assert.deepStrictEqual(await expected(MANY, { records: swapped, names: false }), listed(swapped));
    assert.strictEqual(await expected(MANY, { records: swapped, names: false, say: why }), 'results.jtl has no threadName column');
    assert.strictEqual(await expected(MANY, { records: byStart(MANY.slice(0, 500)), names: false, say: why }), null);
    assert.strictEqual(await expected(MANY, { records: swapped, say: why }), null);
});

/** The groups that differ between the report of a run and its rebuild, each with how many of its values. */
async function differing(plant, { rebuilt = () => {}, say = (r) => `${r.item}: ${r.diff}`, jtl = null, status = 'differs' } = {}) {
    const { compareRunReportWithRebuilt } = await import(pathToFileURL(COMPARISON).href);
    const report = (change) => {
        const data = { runWindow: { start: 1798362000000, end: 1798362003100 }, samplers: [{ name: 'Search', sampleCount: 5, exact: { stdDev: 1.0500740714614165 } }],
            errorRecords: [{ timestamp: 1798362000500, sampler: 'Search', code: '500', message: 'x' }] };
        change(data);
        return { data, shown: { tiles: {} } };
    };
    const rows = [];
    compareRunReportWithRebuilt({ rows, jtl }, report(plant), report(rebuilt));
    return rows.filter((r) => r.status === status).map(say);
}

test('run report vs rebuilt: a time or a count off by 1 differs, a figure off in its last digit does not', async () => {
    assert.deepStrictEqual(await differing(() => {}), []);
    assert.deepStrictEqual(await differing((d) => { d.samplers[0].exact.stdDev = 1.0500740714614158; }), []);
    assert.deepStrictEqual(await differing((d) => { d.samplers[0].exact.stdDev = 3; }, { rebuilt: (d) => { d.samplers[0].exact.stdDev = 3.0000000000000004; } }), []);
    assert.deepStrictEqual(await differing((d) => { d.runWindow.start++; }), ['Run window: 1']);
    assert.deepStrictEqual(await differing((d) => { d.errorRecords[0].timestamp += 1000; }), ['Error records (first 500: time, sampler, code, message): 1']);
    assert.deepStrictEqual(await differing((d) => { d.samplers[0].sampleCount++; }), ['Samplers table values: 1']);
    assert.match((await differing((d) => { d.runWindow.start++; }, { say: (r) => r.reference }))[0], /whole numbers and times exactly, decimals within 1e-9 relative/);
});

test('run report vs rebuilt: requests that changed places are left out, and without the users\' names that is not judged', async () => {
    const other = { rebuilt: (d) => { d.errorRecords[0].timestamp = 1798362000400; }, say: (r) => r.note };
    const swaps = (notJudged) => ({ swaps: { left: [{ start: 1798362000400, label: 'Search', code: '500' }], taken: [{ start: 1798362000500, label: 'Search', code: '500' }], notJudged } });
    assert.deepStrictEqual(await differing(() => {}, { ...other, jtl: swaps(null) }), []);
    assert.deepStrictEqual(await differing(() => {}, { ...other, jtl: swaps('it has no names'), status: 'not_applicable' }), ['1 request that changed places at the 500th is left out: not judged, as it has no names.']);
});

(async () => {
    let failures = 0;
    for (const t of tests) {
        try {
            await t.fn();
            console.log('  ok   ' + t.name);
        } catch (e) {
            failures++;
            console.log('  FAIL ' + t.name);
            console.log('       ' + (e && e.message ? e.message.split('\n')[0] : e));
        }
    }
    console.log('\n' + (tests.length - failures) + '/' + tests.length + ' passed');
    process.exit(failures === 0 ? 0 : 1);
})();
