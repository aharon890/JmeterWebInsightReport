#!/usr/bin/env node
'use strict';
/*
 * make-files.js: writes the two hand-made results files of the known-answer comparison (M-WIR-BEHAVIOUR-03),
 * baseline.jtl and current.jtl, beside this script. They are committed; this is how they were made, so a change to the
 * design is made here and the files written again (`node make-files.js`), never edited by hand.
 *
 * Every sampler is a designed change with an answer worked out by hand in expected.json: a change exactly on each
 * limit and just over it, a sampler gone, a sampler new, a baseline of 0, and a sampler whose mean and throughput sit
 * where two roundings in a row read otherwise than one. A sampler of 100 has six levels (m, a, b, c, d, e):
 * 1 x m, 40 x b, 5 x c, 4 x d, 1 x e and 49 x a, in that order in time, so by JMeter's percentile rule its min is m,
 * median a, P90 b, P95 c, P99 d, max e, its mean (m + 49a + 40b + 5c + 4d + e) / 100, and its last sample an `a`: a
 * change of b, c, d or e leaves its window, 9900 + a ms, and its throughput alone.
 */
const fs = require('fs');
const path = require('path');

const BASELINE_START = 1700000000000;   // 2023-11-14T22:13:20Z, a whole second
const CURRENT_START = 1700086400000;    // a day later
const HEADER = 'timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,' +
  'bytes,sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect';

const repeat = (v, n) => Array.from({ length: n }, () => v);
/** The 100 elapsed times of a six-level sampler, in time order. */
const levels = (m, a, b, c, d, e) => [m].concat(repeat(b, 40), repeat(c, 5), repeat(d, 4), [e], repeat(a, 49));
/** Starts every `step` ms; `last`, when given, moves the last sample's start. */
const every = (n, step, last) => Array.from({ length: n }, (_, i) => (i === n - 1 && last != null ? last : i * step));
const run = (elapsed, starts, errors) => ({ elapsed, starts: starts || every(elapsed.length, 100), errors: errors || [] });

const SAMPLERS = [
  { name: 'unchanged', base: run(levels(40, 100, 150, 200, 300, 400)), curr: run(levels(40, 100, 150, 200, 300, 400)) },
  { name: 'p95 up 10 percent', base: run(levels(40, 100, 150, 200, 300, 400)), curr: run(levels(40, 100, 150, 220, 300, 400)) },
  { name: 'p95 up 10.1 percent', base: run(levels(100, 500, 800, 1000, 1200, 1500)),
    curr: run(levels(100, 500, 800, 1101, 1200, 1500)) },
  { name: 'errors up 2 points', base: run(levels(40, 100, 150, 200, 300, 400)),
    curr: run(levels(40, 100, 150, 200, 300, 400), null, [60, 70]) },
  { name: 'errors up 2.04 points', base: run(repeat(100, 49), every(49, 200, 9700)),
    curr: run(repeat(100, 49), every(49, 200, 9700), [10]) },
  { name: 'errors up 2.004 points', base: run(repeat(100, 449), every(449, 20)),
    curr: run(repeat(100, 449), every(449, 20), [40, 80, 120, 160, 200, 240, 280, 320, 360]) },
  { name: 'mean up 10 percent', base: run(levels(20, 100, 110, 200, 300, 480)), curr: run(levels(20, 100, 140, 200, 300, 480)) },
  { name: 'mean up 10.03 percent', base: run(levels(20, 100, 110, 200, 300, 480)), curr: run(levels(20, 100, 140, 200, 300, 484)) },
  { name: 'p99 up 10 percent', base: run(levels(40, 100, 150, 200, 300, 400)), curr: run(levels(40, 100, 150, 200, 330, 400)) },
  { name: 'p99 up 10.3 percent', base: run(levels(40, 100, 150, 200, 300, 400)), curr: run(levels(40, 100, 150, 200, 331, 400)) },
  { name: 'throughput down 10 percent', base: run(repeat(100, 50), every(50, 180, 8900)),
    curr: run(repeat(100, 50), every(50, 200, 9900)) },
  { name: 'throughput down 10.7 percent', base: run(repeat(100, 100), every(100, 100)),
    curr: run(repeat(100, 100), every(100, 100, 11100)) },
  { name: 'gone', base: run(levels(40, 100, 150, 200, 300, 400)), curr: null },
  { name: 'new', base: null, curr: run(levels(40, 100, 150, 200, 300, 450)) },
  { name: 'baseline of 0', base: run(repeat(0, 100)), curr: run(levels(0, 0, 0, 5, 5, 5)) },
  { name: '0 and 0', base: run(repeat(0, 100)), curr: run(repeat(0, 100)) },
  { name: 'p95 down 10 percent', base: run(levels(40, 100, 150, 200, 300, 400)), curr: run(levels(40, 100, 150, 180, 300, 400)) },
  { name: 'throughput 10/s to 9/s', base: run(repeat(100, 90), every(90, 100, 8900)),
    curr: run(repeat(100, 90), every(90, 100, 9900)) },
  { name: 'rounded twice', base: run([199].concat(repeat(100, 199)), every(200, 50, 9925)),
    curr: run([199].concat(repeat(100, 199)), every(200, 50, 9925)) },
];

function rowsOf(side, start) {
  const rows = [];
  SAMPLERS.forEach((s, k) => {
    const r = s[side];
    if (!r) return;
    if (r.starts.length !== r.elapsed.length) throw new Error(s.name + ': ' + side + ' starts and elapsed differ in length');
    r.elapsed.forEach((elapsed, i) => {
      const failed = r.errors.indexOf(i) >= 0;
      rows.push({ ts: start + r.starts[i], k, i, text: [start + r.starts[i], elapsed, s.name,
        failed ? 500 : 200, failed ? 'Internal Server Error' : 'OK', 'Thread Group 1-1', 'text', failed ? 'false' : 'true', '',
        1024, 512, 1, 1, 'null', elapsed, 0, 0].join(',') });
    });
  });
  // In start order, a sampler's own order kept, as one thread would have written them
  rows.sort((x, y) => x.ts - y.ts || x.k - y.k || x.i - y.i);
  return HEADER + '\n' + rows.map((r) => r.text).join('\n') + '\n';
}

if (require.main === module) {
  fs.writeFileSync(path.join(__dirname, 'baseline.jtl'), rowsOf('base', BASELINE_START));
  fs.writeFileSync(path.join(__dirname, 'current.jtl'), rowsOf('curr', CURRENT_START));
  console.log('wrote baseline.jtl and current.jtl');
}

module.exports = { SAMPLERS, BASELINE_START, CURRENT_START, rowsOf };
