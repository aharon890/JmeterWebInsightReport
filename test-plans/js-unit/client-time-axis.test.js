/**
 * The client charts' time axis (XLOG-1).
 *
 * The Timeline tab's charts, the Summary tab's response-time chart and the error timeline drew their
 * time labels with no hideOverlap, so at 390px they printed over one another ("22:1226:2…") — what
 * the Server tab's charts stopped doing in SF35 (EXPLORATORY-LOG's SF35 row: "the client Timeline's
 * overprint at 390 predates B6 and stays"). They take one axis now, timelineXAxis, which hides a
 * label that would land on another, as the Server tab's do.
 *
 * Two halves: the axis itself, read through the page's own builder; and every time axis report.js
 * writes with the client's formatter, read as text, so a chart that builds its own axis again — the
 * way all three did — cannot come back without the option. That labels do not overlap when drawn is
 * the browser's question: client-time-axis.spec.ts.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const { loadReportScope, REPORT_JS } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('XLOG-1: the client time axis hides a label that would print over another', () => {
    const scope = loadReportScope();
    assert.strictEqual(typeof scope.timelineXAxis, 'function', 'no shared client time axis');
    scope.globalChartData = { timestamps: [1700000000000, 1700000030000, 1700000600000] };
    const axis = scope.timelineXAxis();
    assert.strictEqual(axis.type, 'time');
    assert.strictEqual(axis.axisLabel.formatter, scope.formatTimeAxis, 'the clock / elapsed formatter');
    assert.strictEqual(axis.axisLabel.hideOverlap, true);
    // The run, end to end: what every client time chart has always been bounded to.
    assert.strictEqual(axis.min, 1700000000000);
    assert.strictEqual(axis.max, 1700000600000);
});

test('XLOG-1: with no run on the page the axis is unbounded, as it was', () => {
    const scope = loadReportScope();
    scope.globalChartData = {};
    const axis = scope.timelineXAxis();
    assert.strictEqual(axis.min, undefined);
    assert.strictEqual(axis.max, undefined);
    assert.strictEqual(axis.axisLabel.hideOverlap, true);
});

test('a Samplers row\'s axis is the same one, in its own labels and size (F-193)', () => {
    const scope = loadReportScope();
    scope.globalChartData = { timestamps: [1700000000000, 1700000030000, 1700000600000] };
    const axis = scope.timelineXAxis(scope.formatMiniTimeAxis, 9);
    assert.strictEqual(axis.axisLabel.formatter, scope.formatMiniTimeAxis);
    assert.strictEqual(axis.axisLabel.fontSize, 9);
    assert.strictEqual(axis.axisLabel.hideOverlap, true);
    assert.deepStrictEqual([axis.min, axis.max], [1700000000000, 1700000600000]);
});

test('XLOG-1: no client chart builds a time axis of its own', () => {
    const source = fs.readFileSync(REPORT_JS, 'utf8');
    // timelineXAxis's own; the Server tab's two are built by serverTimeAxis over their own span since the
    // 4.1.33 review (server-chart.test.js holds that one to hideOverlap).
    const own = [...source.matchAll(/\{\s*type:\s*'time'/g)].map((m) => source.slice(0, m.index).split('\n').length);
    assert.strictEqual(own.length, 1, 'time axes written out in report.js, lines ' + own.join(', '));
    const uses = (source.match(/xAxis:\s*timelineXAxis\(/g) || []).length;
    assert.strictEqual(uses, 5, 'finalizeTimelineChart, the Summary chart, the error timeline and a row\'s two: ' + uses);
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
