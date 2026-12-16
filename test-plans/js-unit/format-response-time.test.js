/**
 * How the page writes a time (the re-test of 16 Dec 2026, F-017).
 *
 * The Timeline's tooltips wrote "3.00s" beside "100 ms", and a time that rounded to 60 seconds or 60 minutes kept the
 * 60: 119,600 ms read "1m 60s", an elapsed axis label "1:60", a Compare change "+1m60s". A single unit now has a space
 * before it, as the Summary's and the Samplers tab's do, and a rounded 60 carries into the next unit, as the Summary's
 * duration does (FormatUtil.formatDuration, F-010).
 */
'use strict';

const assert = require('assert');
const { loadReportScope } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('F-017: a single unit has a space before it', () => {
    const scope = loadReportScope();
    assert.strictEqual(scope.formatResponseTime(100), '100 ms');
    assert.strictEqual(scope.formatResponseTime(3000), '3.00 s');
    assert.strictEqual(scope.formatResponseTime(48400), '48.40 s');
});

test('F-017: a rounded 60 carries into the next unit', () => {
    const scope = loadReportScope();
    assert.strictEqual(scope.formatResponseTime(119600), '2m 0s');
    assert.strictEqual(scope.formatResponseTime(150000), '2m 30s');
    assert.strictEqual(scope.formatResponseTime(59999), '1m 0s');
    assert.strictEqual(scope.formatResponseTime(999.6), '1.00 s');
    assert.strictEqual(scope.formatResponseTime(3599600), '1h 0m');
    assert.strictEqual(scope.formatResponseTime(7170000), '2h 0m');
    assert.strictEqual(scope.formatResponseTime(-119600), '-2m 0s');
});

test('F-017: an elapsed axis label carries a rounded 60', () => {
    const scope = loadReportScope();
    scope.globalChartData = { timestamps: [0, 600000] };
    assert.strictEqual(scope.formatMiniTimeAxis(119600), '2:00');
    assert.strictEqual(scope.formatMiniTimeAxis(90000), '1:30');
});

test('F-017: a Compare change in time carries a rounded 60', () => {
    const scope = loadReportScope();
    assert.strictEqual(scope.deltaText(119600, ' ms'), '+2m0s');
    assert.strictEqual(scope.deltaText(-119600, ' ms'), '-2m0s');
    assert.strictEqual(scope.deltaText(90000, ' ms'), '+1m30s');
});

test('F-009: an infinite rate is written as JMeter writes it', () => {
    const scope = loadReportScope();
    assert.strictEqual(scope.formatRate(Infinity), '\u221e/s');
    assert.strictEqual(scope.formatRate('Infinity'), '\u221e/s', 'the page data carries it as text');
    assert.strictEqual(scope.formatRate(null), '#N/A');
    assert.strictEqual(scope.formatRate(2), '2.0/s');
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
