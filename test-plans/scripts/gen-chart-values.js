#!/usr/bin/env node
'use strict';
/*
 * gen-chart-values.js <out dir>: writes <out dir>/chart-values.jtl, E33's input (M-WIR-DISPLAY-01).
 *
 * A JTL designed for the chart checks of chart-values.spec.ts, with a fixed seed, so the runId and every number are
 * the same on every machine. No row nests (no transaction, no sub-result), so R07 holds the report to JMeter's
 * Aggregate Report over this file, as it holds E26-E29 to theirs. What it carries that no timer-driven fixture can:
 *
 *   - more than 500 errors, spread over the whole run, so the Error Timeline keeps only the first 500 and says so;
 *   - every bin edge of the heatmap and the distribution (50, 100, 200, 500, 1000, 2000, 5000 ms) and one ms either
 *     side, plus 0 ms and a value past 5000;
 *   - seven samplers whose P95s tie twice: Cart and Checkout (both 1000 ms, inside the Top 5) and Login and Profile
 *     (both 500 ms, across its fifth row), each pair with different means;
 *   - requests that start in one second and end in a later one (Export runs about 5 s), so Throughput, keyed by the
 *     second a request started, differs from the charts keyed by the second it ended;
 *   - three seconds in which no request starts or ends.
 *
 * The values are built, not drawn at random where a check depends on them: each sampler's sorted response times put
 * its target P95 at JMeter's rank (the first value where the running count reaches round(n x 0.95)).
 *
 * made with love for performance testing
 */
const fs = require('fs');
const path = require('path');

const outDir = process.argv[2];
if (!outDir) {
  console.error('usage: node gen-chart-values.js <out dir>');
  process.exit(2);
}

/* mulberry32: a small seeded generator, so the file is the same on every machine */
function rng(seed) {
  let a = seed >>> 0;
  return function () {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
const rand = rng(20261220);
const between = (lo, hi) => lo + Math.floor(rand() * (hi - lo + 1));

const T0 = 1798761600250;       // 2027-01-01T00:00:00.250Z: requests start a quarter second into a second
const RUN_MS = 60000;
const GAP = [30000, 33000];     // no request starts or ends in these three seconds (relative to T0's second)
const PER_SAMPLER = 170;        // 170 x 0.95 rounds to 161 or 162 by how 0.95 is held; both ranks hold the P95
const THREADS = 6;

/* name, P95 target, the range most values come from, the values above the P95, the edges it must carry, error share */
const SAMPLERS = [
  { name: 'Export',   p95: 5000, low: [1500, 4990], high: [5001, 5200, 7000, 6100, 5600, 5000, 5050, 5900], edges: [4999, 5000, 5001, 2000], errors: 0.62 },
  { name: 'Search',   p95: 2000, low: [700, 1990],  high: [2001, 2100, 2500, 3000, 2200, 2050, 2600, 2900], edges: [999, 1000, 1001, 1999, 2000, 2001], errors: 0.55 },
  { name: 'Cart',     p95: 1000, low: [300, 990],   high: [1001, 1100, 1200, 1300, 1050, 1150, 1250, 1400], edges: [499, 500, 501, 999, 1000], errors: 0.50 },
  { name: 'Checkout', p95: 1000, low: [150, 700],   high: [1001, 1500, 1800, 1600, 1100, 1700, 1900, 1999], edges: [199, 200, 201, 1000], errors: 0.50 },
  { name: 'Login',    p95: 500,  low: [120, 495],   high: [501, 520, 600, 700, 800, 550, 650, 750], edges: [199, 200, 201, 499, 500], errors: 0.55 },
  { name: 'Profile',  p95: 500,  low: [60, 300],    high: [501, 900, 999, 950, 920, 610, 640, 660], edges: [99, 100, 101, 500], errors: 0.55 },
  { name: 'Home',     p95: 100,  low: [0, 98],      high: [101, 150, 199, 120, 130, 140, 160, 170], edges: [0, 49, 50, 51, 99, 100], errors: 0.40 },
];

/* sorted values with the P95 at JMeter's rank: positions 0..160 below or at the target, 161 the target, then above */
function elapsedValues(s) {
  const rank = Math.round(PER_SAMPLER * 0.95) - 1; // 161, zero-based
  const below = [];
  s.edges.filter((e) => e <= s.p95).forEach((e) => below.push(e));
  while (below.length < rank) below.push(between(s.low[0], s.low[1]));
  const above = s.high.slice();
  s.edges.filter((e) => e > s.p95).forEach((e, i) => { above[i] = e; });
  while (above.length < PER_SAMPLER - rank - 1) above.push(s.p95 + between(1, 500));
  below.sort((a, b) => a - b);
  above.sort((a, b) => a - b);
  const values = below.concat([s.p95], above.slice(0, PER_SAMPLER - rank - 1));
  if (values.length !== PER_SAMPLER || values[rank] !== s.p95) throw new Error('bad values for ' + s.name);
  /* shuffle into time order */
  for (let i = values.length - 1; i > 0; i--) {
    const j = Math.floor(rand() * (i + 1));
    [values[i], values[j]] = [values[j], values[i]];
  }
  return values;
}

const ERRORS = [
  { code: '500', message: 'Internal Server Error', failure: '' },
  { code: '503', message: 'Service Unavailable', failure: '' },
  { code: '404', message: 'Not Found', failure: '' },
  { code: 'Non HTTP response code: java.net.SocketTimeoutException', message: 'Non HTTP response message: Read timed out', failure: '' },
  { code: '200', message: 'OK', failure: 'Test failed: text expected to contain /order placed/' },
];

const second0 = Math.floor(T0 / 1000) * 1000;
const inGap = (t) => t - second0 >= GAP[0] && t - second0 < GAP[1];

const rows = [];
SAMPLERS.forEach((s, si) => {
  elapsedValues(s).forEach((elapsed) => {
    let start;
    for (let tries = 0; ; tries++) {
      start = T0 + between(0, RUN_MS - elapsed - 1);
      if (!inGap(start) && !inGap(start + elapsed)) break;
      if (tries > 1000) throw new Error('no place for a request of ' + elapsed + ' ms');
    }
    const failed = rand() < s.errors;
    const err = failed ? ERRORS[between(0, ERRORS.length - 1)] : null;
    const timeout = err && err.code.indexOf('Non HTTP') === 0;
    const connect = rand() < 0.2 ? Math.min(elapsed, between(1, 30)) : 0;
    const latency = timeout ? 0 : Math.max(connect, Math.min(elapsed, Math.round(elapsed * (0.3 + rand() * 0.65))));
    const thread = 1 + between(0, THREADS - 1);
    rows.push({
      timeStamp: start,
      elapsed,
      label: s.name,
      responseCode: err ? err.code : '200',
      responseMessage: err ? err.message : 'OK',
      threadName: 'Shoppers 1-' + thread,
      dataType: 'text',
      success: failed ? 'false' : 'true',
      failureMessage: err ? err.failure : '',
      bytes: timeout ? 0 : between(200, 48000),
      sentBytes: timeout ? 0 : between(120, 2400),
      grpThreads: THREADS,
      allThreads: THREADS,
      URL: 'http://shop.test/' + s.name.toLowerCase(),
      Latency: latency,
      IdleTime: 0,
      Connect: connect,
      order: si,
    });
  });
});

/* JMeter writes a row when its sample ends */
rows.sort((a, b) => (a.timeStamp + a.elapsed) - (b.timeStamp + b.elapsed) || a.order - b.order || a.timeStamp - b.timeStamp);

const HEADER = ['timeStamp', 'elapsed', 'label', 'responseCode', 'responseMessage', 'threadName', 'dataType', 'success',
  'failureMessage', 'bytes', 'sentBytes', 'grpThreads', 'allThreads', 'URL', 'Latency', 'IdleTime', 'Connect'];
const text = [HEADER.join(',')].concat(rows.map((r) => HEADER.map((h) => String(r[h])).join(','))).join('\n') + '\n';

fs.mkdirSync(outDir, { recursive: true });
const file = path.join(outDir, 'chart-values.jtl');
fs.writeFileSync(file, text);
const errors = rows.filter((r) => r.success === 'false').length;
console.log('gen-chart-values: ' + rows.length + ' rows, ' + errors + ' errors, ' + SAMPLERS.length + ' samplers -> ' + file);
