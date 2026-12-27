/**
 * The comparison with JMeter that R09 runs (test-plans/playwright/campaign/jmeter-vs-web-insight-report.mjs) and the list of
 * failed requests on the Errors tab (C-0822): what it expects there, from the results file. The report keeps the first 500 failed
 * requests it gets and lists them by start, sampler and user; the file has them as they ended. The comparison took the file's
 * order, and called a right report wrong as soon as the failed requests of two users overlapped.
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
    row: `${stamp},${elapsed},${label},500,Internal Server Error,${user},text,false,,100,50,1,1,http://x/,20,${idle},1` });
const transaction = (start) => ({ row: `${start},900,Checkout,,"Number of samples in transaction : 2, number of failing samples : 1",users 1-1,,false,,100,50,1,1,,25,0,1` });
const byStart = (failures) => [...failures].sort((a, b) => a.start - b.start);
const listed = (failures) => failures.map((f) => [f.start, f.label, '500']);

/** What the comparison expects of a report over this results file; records: what the report of the run lists. */
async function expected(file, { startIsTimestamp = true, records = null } = {}) {
    const { readResultsFile, expectedErrorRecords, listenerSwaps } = await import(pathToFileURL(COMPARISON).href);
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'error-list-'));
    try {
        const results = path.join(dir, 'results.jtl');
        fs.writeFileSync(results, [HEADER, ...file.map((f) => f.row)].join('\n') + '\n');
        const jtl = await readResultsFile(results, { startIsTimestamp, apdexThreshold: 500, apdexToleratedThreshold: 1500 });
        if (!records) return expectedErrorRecords(jtl).expected;
        return expectedErrorRecords(jtl, listenerSwaps(jtl, records.map((f) => ({ timestamp: f.start, sampler: f.label, code: '500' })))).expected;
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

// 520 failed requests that begin 10 ms apart and take 30 ms, but for one that takes a minute: the 101st by start, the last to end
const MANY = Array.from({ length: 520 }, (_, i) => failed(1000 + 10 * i, i === 100 ? 60000 : 30, 'Search', `users 1-${i % 7}`)).sort((a, b) => a.end - b.end);

test('past 500: the first 500 of the file are kept, then sorted', async () => {
    const right = listed(byStart(MANY.slice(0, 500)));
    assert.deepStrictEqual(await expected(MANY), right);
    // a report that sorted first and cut then has the one that ended a minute later; it was under way at the cut, and is wrong
    assert.deepStrictEqual(await expected(MANY, { records: byStart(MANY).slice(0, 500) }), right);
});

test('past 500: the report of the run may list one that the file has just after its 500th, for one just before', async () => {
    const swapped = byStart([...MANY.slice(0, 498), MANY[499], MANY[501]]);
    assert.deepStrictEqual(await expected(MANY, { records: swapped }), listed(swapped));
    // one lost at the beginning for the 501st, or one from the end of the file, is no such change of places
    for (const wrong of [MANY.slice(1, 501), [...MANY.slice(0, 499), MANY[518]]])
        assert.notDeepStrictEqual(await expected(MANY, { records: byStart(wrong) }), listed(byStart(wrong)));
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
