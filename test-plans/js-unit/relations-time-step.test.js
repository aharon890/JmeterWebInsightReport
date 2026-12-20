/**
 * Relations that always hold, W16-006 (M-WIR-CALCULATIONS-03): a wider time step follows its documented rule over the
 * 1-second data.
 *
 * The report ships every series at 1 s; the Granularity selector (5 s to 10 min) folds the seconds into windows in the
 * browser. The docs say how (FEATURES.md, "Granularity Control"; Tutorial 03, "Granularity Impact"): "a sample-weighted
 * average for response times, percentiles and error rates, the bucket's rate for throughput and bytes, the maximum for
 * Max". JMeter's charts say where (TimeStampKeysSelector: a window is a multiple of the granularity from the epoch, its
 * point drawn at its start) and how wide a rate's window is (TimeRateAggregator: its full width).
 *
 * A thousand generated 1-second data sets, every step the selector offers, every metric a time-series chart folds:
 * what the page hands the chart (zipTimeSeries with the options aggOptsForMetric gives) must be what that rule gives,
 * worked out here on its own, and must keep what the rule keeps: a rate's windows hold every sample, a weighted
 * average's windows every weight, the max the run's max. At 1 s nothing is folded.
 *
 * Two series take another metric's rule at their call site, and are held to the rule JMeter's chart of the same thing
 * uses: the active threads, drawn with Max's (JMeter's Active Threads Over Time keeps a window's largest), and the
 * response codes, with the throughput's (JMeter's Codes per Second divides a window's count by its width). The docs
 * say the response-code bars keep their own resolution; the page folds them like the throughput, as JMeter does. That
 * difference is a candidate of this mission, not a relation.
 *
 * A coarse percentile is a weighted mean of the seconds' percentiles by design: the 1-second percentiles are all the
 * page has. It is held to that rule, not to the percentile of the window's samples.
 *
 * Each rule also has a planted fault — a plain average, a rate divided by the seconds that had data, windows opened at
 * the run's first second — which the same comparison must refuse.
 */
'use strict';

const assert = require('assert');
const { loadReportScope } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

/** The Granularity selector's steps above 1 s (report.html). */
const STEPS = [5000, 10000, 30000, 60000, 300000, 600000];
const DATA_SETS = 1000;

/** The documented rule of each metric key a time-series chart folds through aggOptsForMetric. */
const RULE_OF = {
    responseTime: 'weighted', p50: 'weighted', p90: 'weighted', p95: 'weighted', p99: 'weighted',
    errorRate: 'weighted', connectTime: 'weighted', latency: 'weighted',
    // k6's timing parts (the run another tool recorded), drawn as response times are
    blocked: 'weighted', connecting: 'weighted', tlsHandshaking: 'weighted', sending: 'weighted', waiting: 'weighted',
    receiving: 'weighted',
    throughput: 'rate', receivedBytes: 'rate', sentBytes: 'rate',
    max: 'max'
};
/** The two series whose chart passes another metric's options, and the rule JMeter's chart of them uses. */
const CALL_SITES = [
    { series: 'activeThreads', passes: 'max', rule: 'max' },
    { series: 'responseCodes', passes: 'throughput', rule: 'rate' }
];

/** A small seeded generator (mulberry32), so a failure names a data set that can be built again. */
function random(seed) {
    let a = seed >>> 0;
    return () => {
        a = (a + 0x6D2B79F5) >>> 0;
        let t = a;
        t = Math.imul(t ^ (t >>> 15), t | 1);
        t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
}

/**
 * One run's 1-second data, as the report ships it: the seconds that had a sample (gaps where none did), a value or
 * null in each, written to two decimals, and the samples that ended in each second, at least one under every value.
 */
function dataSet(n) {
    const r = random(20261220 + n);
    const first = Math.floor((1700000000000 + r() * 1e9) / 1000) * 1000;   // a second, anywhere in its windows
    const span = 1 + Math.floor(r() * (r() < 0.12 ? 2 * 3600 : 1800));
    const density = 0.2 + 0.8 * r();
    const filled = 0.5 + 0.5 * r();
    const ts = [];
    for (let s = 0; s < span; s++) {
        if (s === 0 || r() < density) ts.push(first + s * 1000);
    }
    const values = [];
    const counts = [];
    for (let i = 0; i < ts.length; i++) {
        if (r() < filled) {
            values.push(Math.round(r() * (r() < 0.1 ? 60000 : 2000) * 100) / 100);
            counts.push(1 + Math.floor(r() * (r() < 0.1 ? 500 : 20)));
        } else {
            values.push(null);
            counts.push(r() < 0.5 ? 0 : null);   // sampleCounts writes 0, a per-sampler samples series null
        }
    }
    return { n, ts, values, counts };
}

const SETS = Array.from({ length: DATA_SETS }, (_, n) => dataSet(n));

/** The rule worked out on its own: windows from the epoch, drawn at their start, in time order. */
function byTheRule(rule, ts, values, counts, step) {
    const windows = new Map();
    for (let i = 0; i < ts.length; i++) {
        if (values[i] == null) continue;
        const key = Math.floor(ts[i] / step) * step;
        let w = windows.get(key);
        if (!w) {
            w = { sum: 0, weighted: 0, weight: 0, max: -Infinity, low: Infinity };
            windows.set(key, w);
        }
        w.sum += values[i];
        w.weighted += values[i] * counts[i];
        w.weight += counts[i];
        w.max = Math.max(w.max, values[i]);
        w.low = Math.min(w.low, values[i]);
    }
    return Array.from(windows.keys()).sort((a, b) => a - b).map((key) => {
        const w = windows.get(key);
        const v = rule === 'rate' ? w.sum / (step / 1000) : rule === 'max' ? w.max : w.weighted / w.weight;
        return { key, v, w };
    });
}

function close(x, y) {
    return x === y || Math.abs(x - y) <= 1e-9 * Math.max(Math.abs(x), Math.abs(y));
}

/**
 * Every way the points a chart is handed can break the rule. `fold(ts, values, counts, step)` is what is held: the
 * page's own path, or a planted fault.
 */
function problemsOf(label, rule, fold, set, step, tally) {
    const problems = [];
    const say = (ok, what) => {
        tally.comparisons++;
        if (!ok && problems.length < 3) problems.push(label + ' at ' + step / 1000 + ' s, data set ' + set.n + ': ' + what());
    };
    const got = fold(set.ts, set.values, set.counts, step);
    const want = byTheRule(rule, set.ts, set.values, set.counts, step);
    say(got.length === want.length, () => got.length + ' points, the rule gives ' + want.length + ' windows');
    for (let i = 0; i < Math.min(got.length, want.length); i++) {
        const [t, v] = got[i];
        say(t % step === 0, () => 'a point at ' + t + ', not on a window of the epoch');
        say(t === want[i].key, () => 'point ' + i + ' at ' + t + ', its window starts at ' + want[i].key);
        say(close(v, want[i].v), () => 'window ' + want[i].key + ': ' + v + ', the rule gives ' + want[i].v);
        if (rule !== 'rate') {
            say(v >= want[i].w.low - 1e-9 && v <= want[i].w.max + 1e-9,
                () => 'window ' + want[i].key + ': ' + v + ' outside its seconds\' ' + want[i].w.low + ' to ' + want[i].w.max);
        }
    }
    // What the rule keeps, over the whole run
    let kept = 0;
    let all = 0;
    if (rule === 'rate') {
        got.forEach(([, v]) => { kept += v * step / 1000; });
        set.values.forEach((v) => { if (v != null) all += v; });
        say(Math.abs(kept - all) <= 1e-6 * Math.max(1, all), () => 'the windows hold ' + kept + ', the seconds ' + all);
    } else if (rule === 'weighted') {
        got.forEach(([, v], i) => { kept += v * (want[i] ? want[i].w.weight : 0); });
        set.values.forEach((v, i) => { if (v != null) all += v * set.counts[i]; });
        say(Math.abs(kept - all) <= 1e-6 * Math.max(1, all), () => 'the windows weigh ' + kept + ', the seconds ' + all);
    } else {
        got.forEach(([, v]) => { kept = Math.max(kept, v); });
        set.values.forEach((v) => { if (v != null) all = Math.max(all, v); });
        say(kept === all, () => 'the windows\' max ' + kept + ', the seconds\' ' + all);
    }
    return problems;
}

/** The page's own path for a metric key: zipTimeSeries at the chosen step, with aggOptsForMetric's options. */
function pageFold(scope, key) {
    return (ts, values, counts, step) => {
        scope.chartGranularity = step;
        return Array.from(scope.zipTimeSeries(ts, values, scope.aggOptsForMetric(key, counts)), (p) => [p[0], p[1]]);
    };
}

/**
 * Every data set at every step. `foldOf(n)` names the fold data set n is held to, and its label: the keys of one rule
 * take turns over the data sets, so each rule sees all of them and each key a share. `untilBroken` stops at the first
 * refusal, all a planted fault needs.
 */
function holdOver(rule, foldOf, untilBroken) {
    const tally = { comparisons: 0, broken: [] };
    for (let n = 0; n < DATA_SETS; n++) {
        const { label, fold } = foldOf(n);
        for (const step of STEPS) {
            const problems = problemsOf(label, rule, fold, SETS[n], step, tally);
            if (problems.length) {
                tally.broken.push(problems.join('; '));
                if (untilBroken) return tally;
            }
        }
    }
    return tally;
}

// ---------------------------------------------------------------------------

const summary = { comparisons: 0, held: {} };

const RULES = ['weighted', 'rate', 'max'];

for (const rule of RULES) {
    const keys = Object.keys(RULE_OF).filter((k) => RULE_OF[k] === rule);
    test('W16-006 ' + rule + ': every step folds the 1 s data by its documented rule (' + keys.join(', ') + ')', () => {
        const scope = loadReportScope();
        const tally = holdOver(rule, (n) => {
            const key = keys[n % keys.length];
            summary.held[key] = (summary.held[key] || 0) + 1;
            return { label: key, fold: pageFold(scope, key) };
        });
        summary.comparisons += tally.comparisons;
        assert.strictEqual(tally.broken.length, 0, tally.broken.length + ' data sets and steps broke it: '
            + tally.broken.slice(0, 3).join(' | '));
    });
}

for (const site of CALL_SITES) {
    test('W16-006 ' + site.series + ' (drawn with ' + site.passes + '\'s options): folded as JMeter\'s chart of it ('
        + site.rule + ')', () => {
        const scope = loadReportScope();
        const fold = pageFold(scope, site.passes);
        const tally = holdOver(site.rule, () => ({ label: site.series, fold }));
        summary.comparisons += tally.comparisons;
        summary.held[site.series] = DATA_SETS;
        assert.strictEqual(tally.broken.length, 0, tally.broken.length + ' data sets and steps broke it: '
            + tally.broken.slice(0, 3).join(' | '));
    });
}

test('W16-006 every metric key was held to its rule on 50 data sets or more', () => {
    for (const key of Object.keys(RULE_OF)) {
        assert.ok((summary.held[key] || 0) >= 50, key + ': held on ' + (summary.held[key] || 0) + ' data sets');
    }
});

test('W16-006 at 1 s nothing is folded: every second is a point, a gap a null', () => {
    const scope = loadReportScope();
    scope.chartGranularity = 1000;
    const keys = Object.keys(RULE_OF);
    for (let n = 0; n < DATA_SETS; n++) {
        const set = SETS[n];
        const key = keys[n % keys.length];
        const got = Array.from(scope.zipTimeSeries(set.ts, set.values, scope.aggOptsForMetric(key, set.counts)),
            (p) => [p[0], p[1]]);
        summary.comparisons++;
        assert.deepStrictEqual(got, set.ts.map((t, i) => [t, set.values[i] == null ? null : set.values[i]]),
            key + ', data set ' + n);
    }
});

test('W16-006 the data sets reach every step: windows of several seconds, gaps, and runs longer than 10 min', () => {
    let long = 0;
    let gaps = 0;
    let sparse = 0;
    for (let n = 0; n < DATA_SETS; n++) {
        const set = SETS[n];
        const span = set.ts[set.ts.length - 1] - set.ts[0];
        if (span > 2 * 600000) long++;
        if (set.values.some((v) => v == null)) gaps++;
        if (set.ts.length < span / 1000) sparse++;
    }
    assert.ok(long >= 100, long + ' data sets span two 10-minute windows');
    assert.ok(gaps >= 900, gaps + ' data sets have a second with no value');
    assert.ok(sparse >= 900, sparse + ' data sets skip a second');
});

// --- the planted faults: the same comparison must refuse each

function plantedFault(name, rule, fold) {
    test('W16-006 planted fault: ' + name + ' is refused', () => {
        const tally = holdOver(rule, () => ({ label: name, fold }), true);
        assert.ok(tally.broken.length > 0, name + ' passed every comparison: the check cannot see it');
        console.log('       refused: ' + tally.broken[0].split('; ')[0]);
    });
}

plantedFault('a plain average where the rule weighs by samples', 'weighted', (ts, values, counts, step) => {
    const scope = loadReportScope.cached || (loadReportScope.cached = loadReportScope());
    return Array.from(scope.aggregateTimeSeries(ts, values, step, { mode: 'avg' }), (p) => [p[0], p[1]]);
});

plantedFault('a rate divided by the seconds that had data, not the window\'s width', 'rate', (ts, values, counts, step) => {
    const windows = new Map();
    for (let i = 0; i < ts.length; i++) {
        if (values[i] == null) continue;
        const key = Math.floor(ts[i] / step) * step;
        const w = windows.get(key) || { sum: 0, seconds: 0 };
        w.sum += values[i];
        w.seconds++;
        windows.set(key, w);
    }
    return Array.from(windows.entries()).sort((x, y) => x[0] - y[0]).map(([key, w]) => [key, w.sum / w.seconds]);
});

plantedFault('windows opened at the run\'s first second, not on the epoch', 'max', (ts, values, counts, step) => {
    const windows = new Map();
    for (let i = 0; i < ts.length; i++) {
        if (values[i] == null) continue;
        const key = ts[0] + Math.floor((ts[i] - ts[0]) / step) * step;
        windows.set(key, Math.max(windows.has(key) ? windows.get(key) : -Infinity, values[i]));
    }
    return Array.from(windows.entries()).sort((a, b) => a[0] - b[0]);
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
console.log('W16-006: ' + DATA_SETS + ' data sets x ' + STEPS.length + ' steps, ' + RULES.length + ' rules and '
    + CALL_SITES.length + ' call sites, ' + summary.comparisons + ' comparisons');
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
