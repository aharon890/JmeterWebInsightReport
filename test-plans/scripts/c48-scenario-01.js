'use strict';
/*
 * C48 (spec 007, T014, SC-003): the spec's scenario 01 end to end through build-report, with no JMeter run.
 * A one-hour run of an imaginary Orders API and three server points 20 minutes apart, with no setting: WIR judges
 * whatever data it is given, so the four server asserts read PASS, PASS, WARN and FAIL, each on 3 points, one point
 * every 20 min, coverage 100% (3 of 3). Before spec 007 all four were LOW_COVERAGE ("coverage 1% ... below the floor
 * 90%") with no number.
 *
 *   node c48-scenario-01.js write DIR   writes the run data, the two asserts files and the server CSV into DIR
 *   node c48-scenario-01.js check DIR   holds build-report's three artifacts in DIR/out to the scenario and to one
 *                                       another: the CI/CD JSON, the JUnit file and the page's chartData.serverKpis
 * The check prints one line per problem and exits 1 on any; it prints nothing and exits 0 when all agree.
 */
const fs = require('fs');
const path = require('path');

const T0 = Date.UTC(2026, 11, 9, 8, 0, 0);          // the run starts 2026-12-09T08:00:00Z and lasts an hour
const MINUTE = 60 * 1000;
const POINTS = [10, 30, 50];                          // the server points, minutes into the run
const SERVER_ROWS = {                                 // per query, one value at each point
    cpu_percent: [35, 62, 48],
    memory_used_percent: [71, 78, 77],
    connections_in_use: [22, 47, 31],
};
const COMPONENT_OF = { cpu_percent: 'orders-api', memory_used_percent: 'orders-api', connections_in_use: 'orders-database' };
// id, query, reducer, bands, and what scenario 01 says it reads
const ASSERTS = [
    ['orders-api-cpu-peak', 'cpu_percent', 'max', { gt: 70 }, { gt: 80 }, 'PASS', 62],
    ['orders-api-cpu-average', 'cpu_percent', 'avg', null, { gt: 60 }, 'PASS', 48.3333],
    ['orders-api-memory-peak', 'memory_used_percent', 'max', { gt: 75 }, { gt: 90 }, 'WARN', 78],
    ['orders-database-connections-peak', 'connections_in_use', 'max', { gt: 30 }, { gt: 40 }, 'FAIL', 47],
];
const POINTS_TEXT = 'on 3 points · one point every 20 min · coverage 100% (3 of 3)';
const iso = (ms) => new Date(ms).toISOString().replace('.000Z', 'Z');

function write(dir) {
    fs.mkdirSync(dir, { recursive: true });
    const lines = [JSON.stringify({
        type: 'run', formatVersion: '1.1', tool: { name: 'jmeter', version: '5.6.3' },
        testName: 'Orders API, a one-hour run', producer: { name: 'wir-config-scenario-c48', version: '1' },
    }), JSON.stringify({ type: 'users', time: T0, active: 5 })];
    for (let s = 0; s <= 3600; s++) {
        lines.push(JSON.stringify({ type: 'sample', name: 'GET /api/orders', start: T0 + s * 1000,
            elapsed: 80 + (s * 37) % 80, success: true, code: '200', message: 'OK', user: 'user ' + (1 + s % 5), threads: 5 }));
    }
    fs.writeFileSync(path.join(dir, 'run.jsonl'), lines.join('\n') + '\n');
    fs.writeFileSync(path.join(dir, 'report-annotations.json'), JSON.stringify({
        version: '1.0',
        assertions: [{ id: 'get-orders-p95', target: { sampler: 'GET /api/orders' }, metric: 'p95', fail: { gt: 500 } }],
    }, null, 2) + '\n');
    const asserts = ASSERTS.map(([id, query, kind, warn, fail]) => {
        const a = { id, component: COMPONENT_OF[query], query, unit: query === 'connections_in_use' ? '' : '%',
            reduce: { kind }, across: 'max' };
        if (warn) a.warn = warn;
        a.fail = fail;
        return a;
    });
    fs.writeFileSync(path.join(dir, 'server-asserts.json'), JSON.stringify({
        serverMetrics: {
            components: {
                'orders-api': { type: 'custom', description: 'Orders API' },
                'orders-database': { type: 'custom', description: 'Orders database' },
            },
            asserts,
        },
    }, null, 2) + '\n');
    const rows = ['time,component,metric,instance,value'];
    POINTS.forEach((minute, i) => {
        for (const query of Object.keys(SERVER_ROWS)) {
            rows.push([iso(T0 + minute * MINUTE), COMPONENT_OF[query], query, '', SERVER_ROWS[query][i]].join(','));
        }
    });
    fs.writeFileSync(path.join(dir, 'server-data.csv'), rows.join('\n') + '\n');
}

/* The page's chartData: a JS string literal holding JSON, so it is decoded twice. */
function chartDataOf(html) {
    const m = /var chartData = (.*);/.exec(html);
    if (!m) throw new Error('the page has no inline chartData');
    let data = JSON.parse(m[1].trim());
    if (typeof data === 'string') data = JSON.parse(data);
    return data;
}

function testcaseOf(xml, id) {
    const at = xml.indexOf('<testcase name="' + id + '"');
    if (at < 0) return null;
    return xml.slice(at, xml.indexOf('</testcase>', at));
}

function check(dir) {
    const out = path.join(dir, 'out');
    const problems = [];
    const say = (text) => problems.push(text);
    const json = JSON.parse(fs.readFileSync(path.join(out, 'web-insight-report.json'), 'utf8'));
    const xml = fs.readFileSync(path.join(out, 'web-insight-report.xml'), 'utf8');
    const page = chartDataOf(fs.readFileSync(path.join(out, 'web-insight-report.html'), 'utf8'));
    const first = iso(T0 + POINTS[0] * MINUTE);
    const last = iso(T0 + POINTS[POINTS.length - 1] * MINUTE);
    const byId = (list) => new Map((list || []).map((e) => [e.id, e]));
    const fromJson = byId(json.serverAsserts);
    const fromPage = byId(page.serverKpis);
    if (json.serverStatus !== 'FAIL') say('serverStatus is ' + json.serverStatus + ', not FAIL');
    for (const [id, , , , , status, actual] of ASSERTS) {
        const j = fromJson.get(id);
        const p = fromPage.get(id);
        if (!j) { say(id + ': not in the JSON\'s serverAsserts'); continue; }
        if (!p) { say(id + ': not in the page\'s chartData.serverKpis'); continue; }
        // The JSON says what scenario 01 says.
        if (j.status !== status) say(id + ': the JSON says ' + j.status + (j.reason ? ' (' + j.reason + ')' : '') + ', not ' + status);
        if (j.actual !== actual) say(id + ': the JSON\'s actual is ' + j.actual + ', not ' + actual);
        if (j.pointsJudged !== 3) say(id + ': the JSON\'s pointsJudged is ' + j.pointsJudged + ', not 3');
        if (j.coverage !== 1) say(id + ': the JSON\'s coverage is ' + j.coverage + ', not 1.0');
        if (j.pointSpacingSeconds !== 1200) say(id + ': the JSON\'s pointSpacingSeconds is ' + j.pointSpacingSeconds + ', not 1200');
        if (j.firstPointTime !== first) say(id + ': the JSON\'s firstPointTime is ' + j.firstPointTime + ', not ' + first);
        if (j.lastPointTime !== last) say(id + ': the JSON\'s lastPointTime is ' + j.lastPointTime + ', not ' + last);
        if (j.dataGap !== null) say(id + ': the JSON has a dataGap ' + JSON.stringify(j.dataGap) + ' on complete data');
        // The page says what the JSON says.
        if (p.status !== j.status) say(id + ': the page says ' + p.status + ', the JSON ' + j.status);
        if (p.pointsJudged !== j.pointsJudged) say(id + ': the page\'s pointsJudged is ' + p.pointsJudged + ', the JSON\'s ' + j.pointsJudged);
        if (typeof p.actual !== 'number' || Math.abs(p.actual - j.actual) > 0.00005) say(id + ': the page\'s actual is ' + p.actual + ', the JSON\'s ' + j.actual);
        const f = p.figures || {};
        if (f.points !== 3 || f.expected !== 3) say(id + ': the page\'s figures count ' + f.points + ' of ' + f.expected + ', not 3 of 3');
        if (f.spacingMillis !== j.pointSpacingSeconds * 1000) say(id + ': the page\'s spacing is ' + f.spacingMillis + ' ms, the JSON\'s ' + j.pointSpacingSeconds + ' s');
        if (f.firstPoint !== Date.parse(j.firstPointTime)) say(id + ': the page\'s first point ' + f.firstPoint + ' is not the JSON\'s ' + j.firstPointTime);
        if (f.lastPoint !== Date.parse(j.lastPointTime)) say(id + ': the page\'s last point ' + f.lastPoint + ' is not the JSON\'s ' + j.lastPointTime);
        if (f.gapFrom !== null || f.gapTo !== null) say(id + ': the page has a hole ' + f.gapFrom + '..' + f.gapTo + ' on complete data');
        // JUnit says the same: a FAIL is a failure whose body names the points, a WARN a system-out, a PASS nothing.
        const tc = testcaseOf(xml, id);
        if (tc === null) { say(id + ': no JUnit testcase'); continue; }
        if (status === 'FAIL') {
            if (tc.indexOf('<failure') < 0) say(id + ': the JUnit testcase is not a failure');
            if (tc.indexOf('points:    ' + POINTS_TEXT + '\n') < 0) say(id + ': the JUnit body has no line "points:    ' + POINTS_TEXT + '"');
            if (tc.indexOf('gap:') >= 0) say(id + ': the JUnit body names a gap on complete data');
        } else if (status === 'WARN') {
            if (tc.indexOf('<system-out>WARN: ') < 0) say(id + ': the JUnit testcase has no WARN system-out');
        } else if (/<failure|<skipped|<system-out/.test(tc)) {
            say(id + ': the JUnit testcase of a PASS has a body');
        }
    }
    if (problems.length) {
        console.log(problems.join('\n'));
        process.exit(1);
    }
}

const [mode, dir] = process.argv.slice(2);
if (mode === 'write' && dir) write(dir);
else if (mode === 'check' && dir) check(dir);
else { console.error('usage: node c48-scenario-01.js write|check DIR'); process.exit(2); }
