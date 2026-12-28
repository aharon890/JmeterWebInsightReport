'use strict';
/*
 * The settings in a real JMeter: run-config-tests.sh's C49, C50 and C51. Each case gives one property one value on
 * a real `jmeter -g` or a real listener run (`jmeter -n -t`), and holds what came out to the rule the docs write for
 * that property, with answers worked out here from the inputs, never read from WIR:
 *
 *   C49  the eleven reader options of webinsight.report.servermetrics (step, clockoffset, timezone, from, layout,
 *        columns, csvcolumns, component, env, scrapeinterval, ratewindow) and the ramp-up, through -J on -g, each
 *        over two results files (the goldens' plain.jtl and compare-known-answers/current.jtl): a value that does
 *        what Tutorial 16 says, the default, and a value that is refused or warned about
 *   C50  the other properties a tester sets: externaldata and its threshold, rundata, the Apdex T and F, the error body
 *        size (a listener run), the minimum points, the comparison limits, an unknown name, a -q file of Windows
 *        paths, a switch set to another word, folders with spaces on both paths, the listener and
 *        webinsight.report.servermetrics, JMeter's own result-file properties on both paths, and annotation files
 *        holding only notes or only markers
 *   C51  JMeter's own side: the exporter line missing from reportgenerator.properties (in a copy of JMeter's bin
 *        folder, given with -d, so the JMeter under test is never changed), a wrong class name, -J arguments
 *        through PowerShell, unquoted (split at the first dot) and in either quotes, and a -q file in UTF-16 or with a mark
 *
 *   node settings-cases.js prepare <stage dir> <test-plans dir> <JMETER_HOME> <stage id>
 *       writes each case's inputs under <stage dir>/<case>/, its arguments one a line in args.txt, and the list of
 *       cases in <stage dir>/cases.tsv: id, phase, mode (jmeter or powershell)
 *   node settings-cases.js judge <stage dir> <stage id>
 *       reads each case's run (rc, console.txt, runtime.log, out/) and holds it to the case's expectations. Writes
 *       checks.jsonl, one line a case, prints one line a case and exits 1 on any failure
 *
 * Two rules make a case worth its run:
 *   - A case with a control is judged twice: on its own run, where every expectation must hold, and on the run of
 *     the same inputs without the property (the planted fault: a plugin that ignored the setting), where at least one
 *     must fail. A check the control also passes cannot tell the setting from its absence, and is a failure.
 *   - A known difference names its candidate (known: 'C-nnnn'): it reads KNOWN while it is there, and FAILS the day it
 *     is gone, so the case is looked at again rather than going on passing over a changed behaviour.
 */
const fs = require('fs');
const path = require('path');

const SECOND = 1000;
const HOUR = 3600 * SECOND;
const NAME = 'web-insight-report';

// ---------------------------------------------------------------------------------------------------- reading
function read(file) {
    try { return fs.readFileSync(file, 'utf8'); } catch (e) { return null; }
}
function readJson(file) {
    const t = read(file);
    if (t === null) return null;
    try { return JSON.parse(t); } catch (e) { return null; }
}
function csvRows(text) {
    const rows = [];
    let row = [], cell = '', quoted = false;
    for (let i = 0; i < text.length; i++) {
        const c = text[i];
        if (quoted) {
            if (c === '"' && text[i + 1] === '"') { cell += '"'; i++; } else if (c === '"') quoted = false; else cell += c;
        } else if (c === '"') quoted = true;
        else if (c === ',') { row.push(cell); cell = ''; }
        else if (c === '\n' || c === '\r') {
            if (c === '\r' && text[i + 1] === '\n') i++;
            row.push(cell); cell = '';
            if (row.length > 1 || row[0] !== '') rows.push(row);
            row = [];
        } else cell += c;
    }
    if (cell !== '' || row.length) { row.push(cell); rows.push(row); }
    return rows;
}
// A JMeter results file as JMeter 5.6.3 writes it by default (sampleresult.timestamp.start=true): each row's
// timeStamp is its start, so the run is the first start to the last end.
function readJtl(file) {
    const rows = csvRows(fs.readFileSync(file, 'utf8'));
    const head = rows.shift();
    const col = (n) => head.indexOf(n);
    const ts = col('timeStamp'), el = col('elapsed'), lb = col('label'), ok = col('success');
    const samples = rows.map((r) => ({ start: Number(r[ts]), elapsed: Number(r[el]), label: r[lb], success: r[ok] === 'true' }));
    let start = Infinity, end = -Infinity;
    for (const s of samples) { start = Math.min(start, s.start); end = Math.max(end, s.start + s.elapsed); }
    return { samples, start, end };
}
// The page's chart data: the string literal after `var chartData = `, or the sidecar's object.
function chartData(html, dir) {
    if (!html) return null;
    const m = /var chartData = (["'])/.exec(html);
    if (m) {
        const q = m[1];
        let i = m.index + m[0].length, out = '';
        const simple = { n: '\n', r: '\r', t: '\t', b: '\b', f: '\f', v: '\v', '0': '\0' };
        while (i < html.length) {
            const c = html[i];
            if (c === q) { try { return JSON.parse(out); } catch (e) { return null; } }
            if (c === '\\') {
                const n = html[i + 1];
                if (n === 'u') { out += String.fromCharCode(parseInt(html.substr(i + 2, 4), 16)); i += 6; continue; }
                if (n === 'x') { out += String.fromCharCode(parseInt(html.substr(i + 2, 2), 16)); i += 4; continue; }
                out += Object.prototype.hasOwnProperty.call(simple, n) ? simple[n] : n; i += 2; continue;
            }
            out += c; i++;
        }
        return null;
    }
    const src = /<script src="([^"]+-data\.js)"/.exec(html);
    if (src) {
        const js = read(path.join(dir, src[1]));
        if (js === null) return null;
        try { return JSON.parse(js.slice(js.indexOf('{'), js.lastIndexOf('}') + 1)); } catch (e) { return null; }
    }
    return null;
}
function loadRun(dir, name = NAME) {
    const out = path.join(dir, 'out');
    let files = [];
    try { files = fs.readdirSync(out); } catch (e) { files = []; }
    const html = read(path.join(out, name + '.html'));
    const rcText = read(path.join(dir, 'rc'));
    return {
        dir, out, files,
        rc: rcText === null ? null : Number(rcText.trim()),
        skipped: read(path.join(dir, 'skipped')),
        console: read(path.join(dir, 'console.txt')) || '',
        log: read(path.join(dir, 'runtime.log')) || '',
        json: readJson(path.join(out, name + '.json')),
        html,
        cd: chartData(html, out),
    };
}

// ---------------------------------------------------------------------------------------------- expectations
// Each is { what, test(run) -> { ok, actual } , expected } ; known: 'C-nnnn' marks a known difference.
const e = {
    exit: (n) => ({ what: 'exit code', expected: String(n), test: (r) => ({ ok: r.rc === n, actual: String(r.rc) }) }),
    report: () => ({ what: 'the Web Insight report', expected: 'written', test: (r) => ({ ok: !!r.html, actual: r.html ? 'written' : 'none in ' + r.files.join(' ') }) }),
    noReport: () => ({ what: 'the Web Insight report', expected: 'not written', test: (r) => ({ ok: !r.html, actual: r.html ? 'written' : 'not written' }) }),
    file: (name, want = true) => ({ what: 'file ' + name, expected: want ? 'present' : 'absent',
        test: (r) => { const has = r.files.indexOf(name) >= 0; return { ok: has === want, actual: has ? 'present' : 'absent' }; } }),
    console: (re, label) => ({ what: 'console line ' + (label || re), expected: 'present',
        test: (r) => { const m = r.console.match(re); return { ok: !!m, actual: m ? m[0].slice(0, 200) : 'absent' }; } }),
    noConsole: (re, label) => ({ what: 'console line ' + (label || re), expected: 'absent',
        test: (r) => { const m = r.console.match(re); return { ok: !m, actual: m ? m[0].slice(0, 200) : 'absent' }; } }),
    // A warning naming the property. On -g it must reach the console: the exporter reports on stderr (WIR's CLAUDE.md,
    // "ExitPolicy": a logger on the listener, stderr on the exporter), and the operator of jmeter -g reads the console.
    // On a listener run jmeter.log is the listener's reporter, so either counts there.
    warned: (property) => ({ what: 'a warning naming ' + property, expected: 'on the console (-g), or in jmeter.log (a listener run)',
        test: (r) => {
            const isG = (r.args || []).indexOf('-g') >= 0;
            const named = (text) => text.split(/\r?\n/).filter((l) => l.indexOf(property) >= 0 && /WARN/.test(l) && !/Setting JMeter property/.test(l));
            const onConsole = named(r.console), inLog = named(r.log);
            const ok = onConsole.length > 0 || (!isG && inLog.length > 0);
            const actual = onConsole.length ? 'console: ' + onConsole[0].slice(0, 220)
                : inLog.length ? 'only in jmeter.log: ' + inLog[0].replace(/^.*?(WARN)/, '$1').slice(0, 220) : 'no warning names it';
            return { ok, actual };
        } }),
    json: (label, get, want) => ({ what: label, expected: JSON.stringify(want),
        test: (r) => { let v; try { v = get(r); } catch (x) { v = undefined; } return { ok: same(v, want), actual: JSON.stringify(v === undefined ? null : v) }; } }),
    near: (label, get, want, tol) => ({ what: label, expected: String(want) + ' (within ' + tol + ')',
        test: (r) => { let v; try { v = get(r); } catch (x) { v = undefined; } return { ok: typeof v === 'number' && Math.abs(v - want) <= tol, actual: JSON.stringify(v === undefined ? null : v) }; } }),
    pred: (label, expected, fn) => ({ what: label, expected, test: (r) => { try { return fn(r); } catch (x) { return { ok: false, actual: 'error: ' + x.message }; } } }),
};
function same(a, b) {
    if (typeof a === 'number' && typeof b === 'number') return Math.abs(a - b) < 1e-9;
    return JSON.stringify(a) === JSON.stringify(b);
}
// The known differences, by the candidate that names each (M-WIR-SETTINGS-01).
const KNOWN = {
    refusal: 'C-0141', // on -g, a refused reader option prints wir-collect's usage text; the four durations name no value
    //                      (the flag in the sentence is by design: Tutorial 16, "The reader options as properties")
    rampup: 'C-0140',  // a ramp-up below 0 falls back to its default without a word
    query: 'C-0139',   // the CI/CD JSON's serverAsserts[].query keeps ${env.*} unresolved
};
const resolvedQuery = (want) => Object.assign(e.json('up-max query in the CI/CD JSON, resolved (Tutorial 13: "the resolved query stays ... in the CI/CD JSON\'s serverAsserts[]")',
    (r) => assertOf(r, 'up-max').query, want), { known: KNOWN.query });
const assertOf = (r, id) => (r.json && r.json.serverAsserts || []).find((a) => a.id === id);
const sourceOf = (r) => r.cd && r.cd.serverMetrics && (r.cd.serverMetrics.sources || [])[0];

// A server assert judged to the hand answer: status, the actual, the points it was judged on, its first and last.
function judged(ans, id = 'up-max', status = 'PASS') {
    return [
        e.json(id + ' status', (r) => assertOf(r, id).status, status),
        e.json(id + ' actual', (r) => assertOf(r, id).actual, ans.actual),
        e.json(id + ' pointsJudged', (r) => assertOf(r, id).pointsJudged, ans.points),
        e.json(id + ' firstPointTime', (r) => Date.parse(assertOf(r, id).firstPointTime), ans.first),
        e.json(id + ' lastPointTime', (r) => Date.parse(assertOf(r, id).lastPointTime), ans.last),
    ];
}
function notJudged(reasons, id = 'up-max', reasonRe) {
    const list = [].concat(reasons);
    const out = [e.pred(id + ' not judged', 'NOT_JUDGED / ' + list.join(' or '), (r) => {
        const a = assertOf(r, id);
        return { ok: !!a && a.status === 'NOT_JUDGED' && list.indexOf(a.notJudged) >= 0, actual: a ? a.status + ' / ' + a.notJudged : 'no such assert' };
    })];
    if (reasonRe) out.push(e.pred(id + ' reason', String(reasonRe), (r) => {
        const a = assertOf(r, id); const t = a && a.reason || '';
        return { ok: reasonRe.test(t), actual: t.slice(0, 300) || 'none' };
    }));
    return out;
}
// The CSV refused as a whole (the collector's refusal): the report is written, the server side says SERVER NOT
// JUDGED, nothing on it is judged, the exit code stays 0 (webinsight.report.server.failonerror is false), and the
// console names the value refused.
// A text as a regular expression that matches it literally (every special character escaped, the backslash included).
const literal = (text) => String(text).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
function refused(value, flagRe, known = {}) {
    return [
        e.exit(0), e.report(),
        e.console(/SERVER NOT JUDGED/, 'SERVER NOT JUDGED'),
        e.pred('no server assert judged', 'none PASS, WARN or FAIL', (r) => {
            const a = (r.json && r.json.serverAsserts || []).filter((x) => ['PASS', 'WARN', 'FAIL'].indexOf(x.status) >= 0);
            return { ok: a.length === 0, actual: a.length ? a.map((x) => x.id + '=' + x.status).join(' ') : 'none' };
        }),
        Object.assign(e.pred('the refusal names the value', 'a console line naming ' + JSON.stringify(value) + ' (quoted) and ' + flagRe, (r) => {
            const quoted = new RegExp('[\'"]' + literal(value) + '[\'"]');
            const l =r.console.split(/\r?\n/).find((x) => quoted.test(x) && flagRe.test(x));
            const said = r.console.split(/\r?\n/).find((x) => /SERVER NOT JUDGED -/.test(x));
            return { ok: !!l, actual: l ? l.slice(0, 260) : 'not named: ' + (said || 'no SERVER NOT JUDGED line').replace(/^.*could not be collected: /, '').slice(0, 200) };
        }), known.value ? { known: known.value } : {}),
        Object.assign(e.noConsole(/^usage: wir-collect.*/m, "no wir-collect usage text on a jmeter -g run"), known.usage ? { known: known.usage } : {}),
    ];
}

// ------------------------------------------------------------------------------------------------- the inputs
// Server rows every second at an offset no run edge falls on, valued 1, 2, 3 ... so the max over any window is the
// value of the last row in it and the count of rows is the count of points.
function grid(ds) {
    for (const offset of [500, 250, 750]) {
        const t0 = Math.floor(ds.start / SECOND) * SECOND - SECOND + offset;
        const times = [];
        for (let t = t0; t <= ds.end + 2 * SECOND; t += SECOND) times.push(t);
        if (times.every((t) => t !== ds.start && t !== ds.end)) return times;
    }
    throw new Error('no offset clear of the run edges');
}
function answer(ds, { rampup = 0, step = 0 } = {}) {
    const times = grid(ds);
    const inWindow = [];
    times.forEach((t, k) => { if (t >= ds.start + rampup && t <= ds.end) inWindow.push({ t, v: k + 1 }); });
    const first = inWindow[0], last = inWindow[inWindow.length - 1];
    const points = step ? Math.floor((last.t - first.t) / step) + 1 : inWindow.length;
    return { actual: last.v, points, first: first.t, last: last.t };
}
const iso = (t) => new Date(t).toISOString();
const isoLocal = (t, offsetMs) => new Date(t + offsetMs).toISOString().replace('Z', '');

function annotations(extra) {
    return Object.assign({
        version: '1.0',
        serverMetrics: {
            components: { db: { type: 'custom', description: 'Settings DB' } },
            asserts: [{ id: 'up-max', component: 'db', query: 'up', reduce: { kind: 'max' }, fail: { gt: 1000000 } }],
        },
    }, extra || {});
}

function jmx(file, { loops, bodyChars, fields = {} }) {
    const xml = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
    const sampler = (name, script) => `
        <JSR223Sampler guiclass="TestBeanGUI" testclass="JSR223Sampler" testname="${name}" enabled="true">
          <stringProp name="scriptLanguage">groovy</stringProp>
          <stringProp name="script">${xml(script)}</stringProp>
          <stringProp name="cacheKey">true</stringProp>
          <stringProp name="parameters"></stringProp>
          <stringProp name="filename"></stringProp>
        </JSR223Sampler>
        <hashTree/>`;
    const ok = "Thread.sleep(15)\nSampleResult.setSuccessful(true)\nSampleResult.setResponseCode('200')\n"
        + "SampleResult.setResponseMessage('OK')\nSampleResult.setResponseData('{\"ok\":true}', 'UTF-8')";
    // A body no shorter part of repeats: 0001,0002,... five characters a number
    const fail = `Thread.sleep(10)\ndef body = (1..${bodyChars / 5}).collect { String.format('%04d,', it) }.join('')\n`
        + "SampleResult.setSuccessful(false)\nSampleResult.setResponseCode('500')\n"
        + "SampleResult.setResponseMessage('Internal Server Error')\nSampleResult.setResponseData(body, 'UTF-8')";
    fs.writeFileSync(file, `<?xml version="1.0" encoding="UTF-8"?>
<jmeterTestPlan version="1.2" properties="5.0" jmeter="5.6.3">
  <hashTree>
    <TestPlan guiclass="TestPlanGui" testclass="TestPlan" testname="Settings in a real JMeter">
      <elementProp name="TestPlan.user_defined_variables" elementType="Arguments" guiclass="ArgumentsPanel" testclass="Arguments">
        <collectionProp name="Arguments.arguments"/>
      </elementProp>
    </TestPlan>
    <hashTree>
      <ThreadGroup guiclass="ThreadGroupGui" testclass="ThreadGroup" testname="Settings users">
        <stringProp name="ThreadGroup.num_threads">1</stringProp>
        <stringProp name="ThreadGroup.ramp_time">0</stringProp>
        <boolProp name="ThreadGroup.same_user_on_next_iteration">true</boolProp>
        <boolProp name="ThreadGroup.scheduler">false</boolProp>
        <stringProp name="ThreadGroup.on_sample_error">continue</stringProp>
        <elementProp name="ThreadGroup.main_controller" elementType="LoopController" guiclass="LoopControlPanel" testclass="LoopController">
          <stringProp name="LoopController.loops">${loops}</stringProp>
          <boolProp name="LoopController.continue_forever">false</boolProp>
        </elementProp>
      </ThreadGroup>
      <hashTree>${sampler('GET /settings/ok', ok)}${sampler('POST /settings/fails', fail)}
      </hashTree>
      <com.jmeterwebinsightreport.report.listener.WebInsightReportListener guiclass="com.jmeterwebinsightreport.report.listener.WebInsightReportListenerGui" testclass="com.jmeterwebinsightreport.report.listener.WebInsightReportListener" testname="Web Insight Report">
        <boolProp name="ResultCollector.error_logging">false</boolProp>${Object.keys(fields).map((k) => `
        <stringProp name="${k}">${xml(fields[k])}</stringProp>`).join('')}
        <objProp>
          <name>saveConfig</name>
          <value class="SampleSaveConfiguration">
            <time>true</time><latency>true</latency><timestamp>true</timestamp><success>true</success><label>true</label>
            <code>true</code><message>true</message><threadName>true</threadName><dataType>true</dataType>
            <encoding>false</encoding><assertions>true</assertions><subresults>true</subresults>
            <responseData>false</responseData><samplerData>false</samplerData><xml>false</xml><fieldNames>true</fieldNames>
            <responseHeaders>false</responseHeaders><requestHeaders>false</requestHeaders>
            <responseDataOnError>false</responseDataOnError><saveAssertionResultsFailureMessage>true</saveAssertionResultsFailureMessage>
            <assertionsResultsToSave>0</assertionsResultsToSave><bytes>true</bytes><sentBytes>true</sentBytes><url>true</url>
            <threadCounts>true</threadCounts><idleTime>true</idleTime><connectTime>true</connectTime>
          </value>
        </objProp>
      </com.jmeterwebinsightreport.report.listener.WebInsightReportListener>
      <hashTree/>
    </hashTree>
  </hashTree>
</jmeterTestPlan>
`);
}

// Apdex as FEATURES "Apdex Score" defines it, JMeter's own: satisfied a success within T, tolerating a success
// within F (1500 ms unless given), the rest frustrated; (S + T/2) / N per sampler.
function apdex(ds, label, t, f = 1500) {
    let n = 0, s = 0, tol = 0;
    for (const x of ds.samples) {
        if (x.label !== label) continue;
        n++;
        if (x.success && x.elapsed <= t) s++;
        else if (x.success && x.elapsed <= f) tol++;
    }
    return (s + tol / 2) / n;
}

// ------------------------------------------------------------------------------------------------- the cases
function defineCases(ctx) {
    const { dir, plans, home } = ctx;
    const cases = [];
    const add = (c) => { c.phase = c.phase || 1; c.mode = c.mode || 'jmeter'; cases.push(c); return c; };
    const caseDir = (id) => path.join(dir, id);
    const w = (id, name, text) => { fs.mkdirSync(caseDir(id), { recursive: true }); const f = path.join(caseDir(id), name); fs.writeFileSync(f, text); return f; };
    const g = (id, jtl, props) => ['-g', jtl, '-o', path.join(caseDir(id), 'out')].concat(props.map(([k, v]) => '-J' + k + '=' + v));
    const SM = 'webinsight.report.servermetrics';

    const sets = [
        { id: 'DS1', jtl: path.join(plans, 'goldens', 'plain.jtl') },
        { id: 'DS2', jtl: path.join(plans, 'compare-known-answers', 'current.jtl') },
    ].map((s) => Object.assign(s, readJtl(s.jtl)));
    const DS1 = sets[0];
    const plain = DS1.jtl;
    // Only the stage asked for writes its inputs (prepare) and is rebuilt (judge).
    const want = (stage) => !ctx.stage || ctx.stage === stage;

    // ---------------------------------------------------------------- C49: the reader options, on two data sets
    for (const ds of want('C49') ? sets : []) {
        const T = grid(ds);
        const long = (shift = 0, metric = 'up', component = 'db') => 'time,component,metric,instance,value\n'
            + T.map((t, k) => `${iso(t + shift)},${component},${metric},a,${k + 1}`).join('\n') + '\n';
        const base = answer(ds);
        const one = (key, value, rows, opts) => {
            // A case over one CSV and one annotations file: -J<servermetrics>=<csv> and the property under test.
            const id = `C49-${key}-${ds.id}`;
            const csv = w(id, 'server data.csv', rows);
            const ann = w(id, 'annotations.json', JSON.stringify(opts && opts.annotations || annotations(), null, 2));
            const props = [['webinsight.report.annotations', ann], [SM, csv]].concat(value);
            return { id, stage: 'C49', dataSet: ds.id, args: g(id, ds.jtl, props) };
        };
        const P = (name) => SM + '.' + name;

        // The default every other C49 case is the planted fault of: no reader option at all.
        add(Object.assign(one('base', [], long()), { row: 'WIR-P-014', property: '(none)', value: '(none)',
            expect: [e.exit(0), e.report()].concat(judged(base), [
                e.console(/step 1s, measured from the file's rows/, "step 1s, measured from the file's rows"),
                e.json('the run window (the results file: first start to last end)', (r) => [r.json.window.startMillis, r.json.window.endMillis], [ds.start, ds.end]),
            ]) }));
        const ctl = `C49-base-${ds.id}`;

        // step: given, it is the spacing points are counted on (stepFrom given); empty is unset; refused otherwise.
        add(Object.assign(one('step-given', [[P('step'), '2s']], long()), { row: 'WIR-P-014', property: P('step'), value: '2s', control: ctl,
            expect: [e.exit(0)].concat(judged(answer(ds, { step: 2 * SECOND })), [
                e.json('pointSpacingSeconds', (r) => assertOf(r, 'up-max').pointSpacingSeconds, 2),
                e.noConsole(/measured from the file's rows/, 'no measured-step line'),
            ]) }));
        add(Object.assign(one('step-empty', [[P('step'), '']], long()), { row: 'WIR-P-014', property: P('step'), value: '(empty)',
            expect: [e.exit(0)].concat(judged(base), [e.console(/step 1s, measured from the file's rows/, "step 1s, measured from the file's rows")]) }));
        add(Object.assign(one('step-bad', [[P('step'), 'fortnight']], long()), { row: 'WIR-P-014', property: P('step'), value: 'fortnight', control: ctl,
            expect: refused('fortnight', /step/, { value: KNOWN.refusal, usage: KNOWN.refusal }) }));
        add(Object.assign(one('step-zero', [[P('step'), '0s']], long()), { row: 'WIR-P-014', property: P('step'), value: '0s', control: ctl,
            expect: refused('0s', /step/, { value: KNOWN.refusal, usage: KNOWN.refusal }) }));

        // clockoffset: rows 95 s late are clock skew, named; -95s lines them up; a value that is no duration is refused.
        const late = long(95 * SECOND);
        add(Object.assign(one('clockoffset-none', [], late), { row: 'WIR-P-015', property: P('clockoffset'), value: '(none, rows 95 s late)',
            expect: [e.exit(0)].concat(notJudged('SOURCE_FAILED', 'up-max', /clock-offset -95s|clockoffset=-95s/)) }));
        add(Object.assign(one('clockoffset-given', [[P('clockoffset'), '-95s']], late), { row: 'WIR-P-015', property: P('clockoffset'), value: '-95s', control: `C49-clockoffset-none-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base)) }));
        add(Object.assign(one('clockoffset-bad', [[P('clockoffset'), 'soon']], late), { row: 'WIR-P-015', property: P('clockoffset'), value: 'soon', control: `C49-clockoffset-given-${ds.id}`,
            expect: refused('soon', /clock-offset|clockoffset/, { value: KNOWN.refusal, usage: KNOWN.refusal }) }));

        // timezone: times written with no zone, in UTC+3 wall-clock time.
        const local = 'time,component,metric,instance,value\n' + T.map((t, k) => `${isoLocal(t, 3 * HOUR)},db,up,a,${k + 1}`).join('\n') + '\n';
        add(Object.assign(one('timezone-none', [], local), { row: 'WIR-P-016', property: P('timezone'), value: '(none, times with no zone)',
            expect: [e.exit(0)].concat(notJudged('SOURCE_FAILED', 'up-max', /no time zone/)) }));
        add(Object.assign(one('timezone-offset', [[P('timezone'), '+03:00']], local), { row: 'WIR-P-016', property: P('timezone'), value: '+03:00', control: `C49-timezone-none-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base)) }));
        add(Object.assign(one('timezone-iana', [[P('timezone'), 'Europe/Moscow']], local), { row: 'WIR-P-016', property: P('timezone'), value: 'Europe/Moscow', control: `C49-timezone-none-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base)) }));
        add(Object.assign(one('timezone-wrong-zone', [[P('timezone'), 'UTC']], local), { row: 'WIR-P-016', property: P('timezone'), value: 'UTC (the file is UTC+3)', control: `C49-timezone-offset-${ds.id}`,
            expect: [e.exit(0)].concat(notJudged('SOURCE_FAILED', 'up-max', /time.?zone|-3h/)) }));
        add(Object.assign(one('timezone-bad', [[P('timezone'), 'Mars/Olympus']], local), { row: 'WIR-P-016', property: P('timezone'), value: 'Mars/Olympus', control: `C49-timezone-offset-${ds.id}`,
            expect: refused('Mars/Olympus', /time-zone|timezone|zone/, { usage: KNOWN.refusal }) }));

        // from: a Datadog export, by Datadog's name, a 0-1 gauge the catalogue scales by 100.
        const dd = 'time,component,metric,instance,value\n' + T.map((t, k) => `${iso(t)},pg,postgresql.percent_usage_connections,a,${(k + 1) / 100}`).join('\n') + '\n';
        const pgAnn = annotations({ serverMetrics: {
            components: { pg: { type: 'postgres', description: 'Settings Postgres' } },
            asserts: [{ id: 'pg-connections', component: 'pg', metric: 'connections.used.pct', fail: { gt: 99 } }],
        } });
        add(Object.assign(one('from-none', [], dd, { annotations: pgAnn }), { row: 'WIR-P-017', property: P('from'), value: '(none, a Datadog export)',
            expect: [e.exit(0)].concat(notJudged(['NO_MATCH', 'SOURCE_FAILED'], 'pg-connections')) }));
        add(Object.assign(one('from-datadog', [[P('from'), 'datadog']], dd, { annotations: pgAnn }), { row: 'WIR-P-017', property: P('from'), value: 'datadog', control: `C49-from-none-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base, 'pg-connections'), [e.json('sources[0].from', (r) => sourceOf(r).from, 'datadog')]) }));
        add(Object.assign(one('from-bad', [[P('from'), 'splunk']], dd, { annotations: pgAnn }), { row: 'WIR-P-017', property: P('from'), value: 'splunk', control: `C49-from-datadog-${ds.id}`,
            expect: refused('splunk', /from|tool/, { usage: KNOWN.refusal }) }));

        // layout: Grafana's wide download is read off its header; long reads it otherwise; another word is refused.
        const wide = 'Time,db/up\n' + T.map((t, k) => `${iso(t)},${k + 1}`).join('\n') + '\n';
        add(Object.assign(one('layout-auto', [], wide), { row: 'WIR-P-018', property: P('layout'), value: '(none, a wide header)',
            expect: [e.exit(0)].concat(judged(base), [e.console(/layout wide, read from the header/, 'layout wide, read from the header')]) }));
        add(Object.assign(one('layout-long', [[P('layout'), 'long']], wide), { row: 'WIR-P-018', property: P('layout'), value: 'long', control: `C49-layout-auto-${ds.id}`,
            expect: refused('', /column|component|metric|layout/).filter((x) => x.what !== 'the refusal names the value').concat(
                [e.noConsole(/layout wide, read from the header/, 'no layout-wide line')]) }));
        add(Object.assign(one('layout-bad', [[P('layout'), 'tall']], wide), { row: 'WIR-P-018', property: P('layout'), value: 'tall', control: `C49-layout-auto-${ds.id}`,
            expect: refused('tall', /layout/, { usage: KNOWN.refusal }) }));

        // columns: a wide file whose header names no series, mapped by its exact header text.
        const legend = 'Time,Settings DB uptime\n' + T.map((t, k) => `${iso(t)},${k + 1}`).join('\n') + '\n';
        const mapId = `C49-columns-given-${ds.id}`;
        const map = w(mapId, 'columns map.csv', 'column,component,metric,instance\nSettings DB uptime,db,up,a\n');
        add(Object.assign(one('columns-given', [[P('layout'), 'wide'], [P('columns'), map]], legend), { row: 'WIR-P-019', property: P('columns'), value: 'a map naming "Settings DB uptime" db/up/a', control: `C49-columns-nomap-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base)) }));
        add(Object.assign(one('columns-nomap', [[P('layout'), 'wide']], legend), { row: 'WIR-P-019', property: P('columns'), value: '(none, layout wide)',
            expect: [e.exit(0)].concat([e.pred('up-max not judged', 'not PASS', (r) => { const a = assertOf(r, 'up-max'); return { ok: !a || a.status !== 'PASS', actual: a ? a.status + ' / ' + a.notJudged : 'no such assert' }; })]) }));
        add(Object.assign(one('columns-without-layout', [[P('columns'), map]], legend), { row: 'WIR-P-019', property: P('columns'), value: 'a map, no layout', control: mapId,
            expect: refused('columns', /layout/, { usage: KNOWN.refusal }).filter((x) => x.what !== 'the refusal names the value').concat([e.console(/columns.*layout|layout.*columns/i, 'a line naming columns and layout')]) }));

        // csvcolumns: another tool's long file, its columns named by key=column pairs.
        const influx = '_time,_value,_measurement,host,comp\n' + T.map((t, k) => `${iso(t)},${k + 1},up,a,db`).join('\n') + '\n';
        add(Object.assign(one('csvcolumns-given', [[P('csvcolumns'), 'time=_time,value=_value,metric=_measurement,instance=host,component=comp']], influx), { row: 'WIR-P-020', property: P('csvcolumns'), value: 'time=_time,value=_value,metric=_measurement,instance=host,component=comp', control: `C49-csvcolumns-none-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base)) }));
        add(Object.assign(one('csvcolumns-none', [], influx), { row: 'WIR-P-020', property: P('csvcolumns'), value: '(none)',
            expect: refused('', /column/).filter((x) => x.what !== 'the refusal names the value') }));
        add(Object.assign(one('csvcolumns-bad', [[P('csvcolumns'), 'colour=_value']], influx), { row: 'WIR-P-020', property: P('csvcolumns'), value: 'colour=_value', control: `C49-csvcolumns-given-${ds.id}`,
            expect: refused('colour', /csv-columns|csvcolumns|key/, { usage: KNOWN.refusal }) }));

        // component: a long file with no component column, every row the named component's.
        const noComp = 'time,metric,instance,value\n' + T.map((t, k) => `${iso(t)},up,a,${k + 1}`).join('\n') + '\n';
        add(Object.assign(one('component-given', [[P('component'), 'db']], noComp), { row: 'WIR-P-021', property: P('component'), value: 'db', control: `C49-component-none-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base)) }));
        add(Object.assign(one('component-none', [], noComp), { row: 'WIR-P-021', property: P('component'), value: '(none)',
            expect: refused('component', /component/).filter((x) => x.what !== 'the refusal names the value') }));
        add(Object.assign(one('component-undeclared', [[P('component'), 'cache']], noComp), { row: 'WIR-P-021', property: P('component'), value: 'cache (not declared)', control: `C49-component-given-${ds.id}`,
            expect: refused('cache', /component/) }));

        // env: ${env.m} resolves from the environment named, else defaultEnv; an undeclared one is refused.
        const envAnn = annotations({ serverMetrics: {
            environments: { TEST: { vars: { m: 'up_test' } }, STAGING: { vars: { m: 'up' } } },
            defaultEnv: 'TEST',
            components: { db: { type: 'custom', description: 'Settings DB' } },
            asserts: [{ id: 'up-max', component: 'db', query: '${env.m}', reduce: { kind: 'max' }, fail: { gt: 1000000 } }],
        } });
        add(Object.assign(one('env-default', [], long(), { annotations: envAnn }), { row: 'WIR-P-022', property: P('env'), value: '(none, defaultEnv TEST)',
            expect: [e.exit(0)].concat(notJudged(['NO_MATCH'], 'up-max', /names component db, metric up_test$/), [resolvedQuery('up_test')]) }));
        add(Object.assign(one('env-given', [[P('env'), 'STAGING']], long(), { annotations: envAnn }), { row: 'WIR-P-022', property: P('env'), value: 'STAGING', control: `C49-env-default-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base), [resolvedQuery('up')]) }));
        add(Object.assign(one('env-undeclared', [[P('env'), 'PROD']], long(), { annotations: envAnn }), { row: 'WIR-P-022', property: P('env'), value: 'PROD (not declared)', control: `C49-env-given-${ds.id}`,
            expect: refused('PROD', /env/) }));

        // scrapeinterval and ratewindow: ${rateWindow} is four scrape intervals unless given; the rate window wins.
        const rateAnn = annotations({ serverMetrics: {
            components: { db: { type: 'custom', description: 'Settings DB' } },
            asserts: [{ id: 'up-max', component: 'db', query: 'rate(req[${rateWindow}])', reduce: { kind: 'max' }, fail: { gt: 1000000 } }],
        } });
        const rate = long(0, 'rate(req[2m])');
        add(Object.assign(one('rate-default', [], rate, { annotations: rateAnn }), { row: 'WIR-P-023', property: P('scrapeinterval'), value: '(none: 4 x 15s = 1m)',
            expect: [e.exit(0)].concat(notJudged(['NO_MATCH'], 'up-max'), [e.json('up-max query', (r) => assertOf(r, 'up-max').query, 'rate(req[1m])')]) }));
        add(Object.assign(one('scrapeinterval-given', [[P('scrapeinterval'), '30s']], rate, { annotations: rateAnn }), { row: 'WIR-P-023', property: P('scrapeinterval'), value: '30s', control: `C49-rate-default-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base), [e.json('up-max query', (r) => assertOf(r, 'up-max').query, 'rate(req[2m])')]) }));
        add(Object.assign(one('scrapeinterval-bad', [[P('scrapeinterval'), 'often']], rate, { annotations: rateAnn }), { row: 'WIR-P-023', property: P('scrapeinterval'), value: 'often', control: `C49-scrapeinterval-given-${ds.id}`,
            expect: refused('often', /scrape/, { value: KNOWN.refusal, usage: KNOWN.refusal }) }));
        add(Object.assign(one('ratewindow-given', [[P('ratewindow'), '2m']], rate, { annotations: rateAnn }), { row: 'WIR-P-024', property: P('ratewindow'), value: '2m', control: `C49-rate-default-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base), [e.json('up-max query', (r) => assertOf(r, 'up-max').query, 'rate(req[2m])'),
                e.console(/rate window \[?2m\]?.*given|given.*2m/, 'rate window 2m (given)')]) }));
        add(Object.assign(one('ratewindow-wins', [[P('ratewindow'), '2m'], [P('scrapeinterval'), '5m']], rate, { annotations: rateAnn }), { row: 'WIR-P-024', property: P('ratewindow'), value: '2m beside scrapeinterval 5m', control: `C49-ratewindow-scrape-only-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base), [e.json('up-max query', (r) => assertOf(r, 'up-max').query, 'rate(req[2m])')]) }));
        add(Object.assign(one('ratewindow-scrape-only', [[P('scrapeinterval'), '5m']], rate, { annotations: rateAnn }), { row: 'WIR-P-024', property: P('scrapeinterval'), value: '5m (rate window 20m)',
            expect: [e.exit(0)].concat(notJudged(['NO_MATCH'], 'up-max'), [e.json('up-max query', (r) => assertOf(r, 'up-max').query, 'rate(req[20m])')]) }));
        add(Object.assign(one('ratewindow-bad', [[P('ratewindow'), 'a while']], rate, { annotations: rateAnn }), { row: 'WIR-P-024', property: P('ratewindow'), value: 'a while', control: `C49-ratewindow-given-${ds.id}`,
            expect: refused('a while', /rate-window|ratewindow/, { value: KNOWN.refusal, usage: KNOWN.refusal }) }));

        // F-837: the first report, with no server data yet, names the rows as a rebuild under the same setting looks for
        // them, on the console and in the JSON (the cases above are those rebuilds).
        const first = (key, value) => {
            const c = one(key, value, rate, { annotations: rateAnn });
            return Object.assign(c, { args: c.args.filter((a) => a.indexOf('-J' + SM + '=') !== 0) });
        };
        const names = (metric) => [e.exit(0), e.json('serverData.series[0].metric', (r) => r.json.serverData.series[0].metric, metric),
            e.pred('the NEXT line', 'names db/' + metric, (r) => { const l = (r.console.match(/^WEB-INSIGHT-REPORT: NEXT .*$/m) || ['none'])[0]; return { ok: l.indexOf('names: db/' + metric + '.') > 0, actual: l.slice(0, 400) }; })];
        add(Object.assign(first('first-report', []), { row: 'WIR-P-024', property: P('ratewindow'), value: '(none, no server data yet)', expect: names('rate(req[1m])') }));
        add(Object.assign(first('first-report-ratewindow', [[P('ratewindow'), '2m']]), { row: 'WIR-P-024', property: P('ratewindow'), value: '2m, no server data yet', control: `C49-first-report-${ds.id}`,
            expect: names('rate(req[2m])') }));
        add(Object.assign(first('first-report-scrapeinterval', [[P('scrapeinterval'), '30s']]), { row: 'WIR-P-023', property: P('scrapeinterval'), value: '30s, no server data yet', control: `C49-first-report-${ds.id}`,
            expect: names('rate(req[2m])') }));

        // rampup: the judged window starts that many ms into the run (excludeRampUp is on by default).
        const RP = 'webinsight.report.rampup';
        add(Object.assign(one('rampup-given', [[RP, '5000']], long()), { row: 'WIR-P-007', property: RP, value: '5000', control: ctl,
            expect: [e.exit(0)].concat(judged(answer(ds, { rampup: 5000 }))) }));
        add(Object.assign(one('rampup-negative', [[RP, '-5000']], long()), { row: 'WIR-P-007', property: RP, value: '-5000', control: `C49-rampup-given-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base), [Object.assign(e.warned(RP), { known: KNOWN.rampup })]) }));
        add(Object.assign(one('rampup-bad', [[RP, 'ten seconds']], long()), { row: 'WIR-P-007', property: RP, value: 'ten seconds', control: `C49-rampup-given-${ds.id}`,
            expect: [e.exit(0)].concat(judged(base), [e.warned(RP)]) }));
    }

    // ---------------------------------------------------------------- C50: the other properties a tester sets
    if (want('C50')) {
        const c50 = (key, props, extra) => {
            const id = `C50-${key}`;
            fs.mkdirSync(caseDir(id), { recursive: true });
            const ds = extra && extra.ds || DS1;
            return Object.assign({ id, stage: 'C50', dataSet: ds.id, args: g(id, ds.jtl, props) }, extra);
        };
        // The client settings, on two data sets: the goldens' plain.jtl (DS1, the ids without a suffix) and the
        // compare-known-answers current.jtl (DS2, 2138 rows, 25 samplers; the ids end in -DS2).
        for (const [ds, sfx] of [[DS1, ''], [sets[1], '-DS2']]) {
            // The default every client case is the planted fault of.
            add(c50('base' + sfx, [], { ds, row: 'WIR-P-025', property: '(none)', value: '(none)',
                expect: [e.exit(0), e.report(), e.file('web-insight-data.js', false), e.file(NAME + '-run-data.jsonl.gz', false),
                    e.near((ds === DS1 ? 'GET /api/products' : 'unchanged') + ' apdex at T 500', (r) => r.json.samplers.find((s) => s.name === (ds === DS1 ? 'GET /api/products' : 'unchanged')).apdex, apdex(ds, ds === DS1 ? 'GET /api/products' : 'unchanged', 500), 0.005)] }));

            // externaldata: true writes the sidecar and the page loads it; another word warns and is unset (inline).
            const ED = 'webinsight.report.externaldata';
            const sidecar = [e.file('web-insight-data.js'), e.pred('the page loads the sidecar', '<script src="web-insight-data.js">', (r) => ({ ok: !!r.html && r.html.indexOf('<script src="web-insight-data.js"') >= 0, actual: r.html && r.html.indexOf('<script src="web-insight-data.js"') >= 0 ? 'present' : 'absent' }))];
            add(c50('externaldata-true' + sfx, [[ED, 'true']], { ds, row: 'WIR-P-025', property: ED, value: 'true', control: 'C50-base' + sfx, expect: [e.exit(0)].concat(sidecar) }));
            add(c50('externaldata-upper' + sfx, [[ED, 'TRUE']], { ds, row: 'WIR-P-025', property: ED, value: 'TRUE', control: 'C50-base' + sfx, expect: [e.exit(0)].concat(sidecar) }));
            add(c50('externaldata-word' + sfx, [[ED, 'yes']], { ds, row: 'WIR-P-025', property: ED, value: 'yes', control: 'C50-externaldata-true' + sfx,
                expect: [e.exit(0), e.file('web-insight-data.js', false), e.warned(ED)] }));
            // threshold: 1 character is exceeded by any payload; a value that is no number warns and keeps the default.
            const TH = 'webinsight.report.externaldata.threshold';
            add(c50('threshold-one' + sfx, [[TH, '1']], { ds, row: 'WIR-P-026', property: TH, value: '1', control: 'C50-base' + sfx, expect: [e.exit(0)].concat(sidecar) }));
            add(c50('threshold-bad' + sfx, [[TH, 'big']], { ds, row: 'WIR-P-026', property: TH, value: 'big', control: 'C50-threshold-one' + sfx,
                expect: [e.exit(0), e.file('web-insight-data.js', false), e.warned(TH)] }));
            // rundata: true writes <name>-run-data.jsonl.gz beside the report; another word warns and is off.
            const RD = 'webinsight.report.rundata';
            add(c50('rundata-true' + sfx, [[RD, 'true']], { ds, row: 'WIR-P-027', property: RD, value: 'true', control: 'C50-base' + sfx,
                expect: [e.exit(0), e.file(NAME + '-run-data.jsonl.gz')] }));
            add(c50('rundata-word' + sfx, [[RD, 'yes']], { ds, row: 'WIR-P-027', property: RD, value: 'yes', control: 'C50-rundata-true' + sfx,
                expect: [e.exit(0), e.file(NAME + '-run-data.jsonl.gz', false), e.warned(RD)] }));
            // Apdex: each sampler's score by FEATURES' rule at the T and F given, JMeter's two properties and the
            // plugin's own over T; a T that is no positive number, or above F, warns and gives way to JMeter's.
            const AP = 'webinsight.apdex.threshold';
            const JT = 'jmeter.reportgenerator.apdex_satisfied_threshold';
            const JF = 'jmeter.reportgenerator.apdex_tolerated_threshold';
            const apdexAt = (t, f = 1500) => [...new Set(ds.samples.map((x) => x.label))].map((s) =>
                e.near(s + ' apdex at T ' + t + ' and F ' + f, (r) => (r.json.samplers.find((x) => x.name === s) || {}).apdex, apdex(ds, s, t, f), 0.0006));
            add(c50('apdex-given' + sfx, [[AP, '100']], { ds, row: 'WIR-P-028', property: AP, value: '100', control: 'C50-base' + sfx, expect: [e.exit(0)].concat(apdexAt(100)) }));
            add(c50('apdex-jmeter' + sfx, [[JT, '300'], [JF, '1200']], { ds, row: 'WIR-P-028', property: JT, value: '300, F 1200', control: 'C50-base' + sfx, expect: [e.exit(0)].concat(apdexAt(300, 1200)) }));
            add(c50('apdex-over-jmeter' + sfx, [[AP, '250'], [JT, '300'], [JF, '400']], { ds, row: 'WIR-P-028', property: AP, value: '250 over JMeter 300, F 400', control: 'C50-apdex-jmeter' + sfx, expect: [e.exit(0)].concat(apdexAt(250, 400)) }));
            for (const [k, v] of [['zero', '0'], ['negative', '-5'], ['bad', 'fast'], ['above-tolerated', '2000']]) {
                add(c50('apdex-' + k + sfx, [[AP, v]], { ds, row: 'WIR-P-028', property: AP, value: v, control: 'C50-apdex-given' + sfx, expect: [e.exit(0)].concat(apdexAt(500), [e.warned(AP)]) }));
            }
        }
        // minimum points: documented "not a whole number of 1 or more: warned about and ignored"; above the points the
        // run has, every assert is TOO_FEW_POINTS.
        const MP = 'webinsight.report.server.minimumpoints';
        const mpDir = caseDir('C50-minimumpoints-inputs');
        fs.mkdirSync(mpDir, { recursive: true });
        const mpCsv = path.join(mpDir, 'server data.csv');
        fs.writeFileSync(mpCsv, 'time,component,metric,instance,value\n' + grid(DS1).map((t, k) => `${iso(t)},db,up,a,${k + 1}`).join('\n') + '\n');
        const mpAnn = path.join(mpDir, 'annotations.json');
        fs.writeFileSync(mpAnn, JSON.stringify(annotations(), null, 2));
        const mpProps = (v) => [['webinsight.report.annotations', mpAnn], [SM, mpCsv]].concat(v === null ? [] : [[MP, v]]);
        const base1 = answer(DS1);
        add(c50('minimumpoints-none', mpProps(null), { row: 'WIR-P-012', property: MP, value: '(none)', expect: [e.exit(0)].concat(judged(base1)) }));
        add(c50('minimumpoints-above', mpProps('1000'), { row: 'WIR-P-012', property: MP, value: '1000', control: 'C50-minimumpoints-none',
            expect: [e.exit(0)].concat(notJudged('TOO_FEW_POINTS', 'up-max', new RegExp(base1.points + ' points.*minimumpoints asks for 1000'))) }));
        for (const [k, v] of [['zero', '0'], ['fraction', '1.5'], ['word', 'many']]) {
            add(c50('minimumpoints-' + k, mpProps(v), { row: 'WIR-P-012', property: MP, value: v, control: 'C50-minimumpoints-above',
                expect: [e.exit(0)].concat(judged(base1), [e.warned(MP)]) }));
        }
        // the comparison limits: over the known-answer pair, a value that is no number warns and keeps the default (-1).
        const KN = path.join(plans, 'compare-known-answers');
        const cmp = (key, prop, v) => {
            const id = `C50-${key}`;
            fs.mkdirSync(caseDir(id), { recursive: true });
            return { id, stage: 'C50', dataSet: 'compare-known-answers', args: ['-g', path.join(KN, 'current.jtl'), '-o', path.join(caseDir(id), 'out'),
                '-Jwebinsight.report.baseline=' + path.join(KN, 'baseline.jtl')].concat(prop ? ['-J' + prop + '=' + v] : []) };
        };
        const thresholds = (want) => e.json('comparisonThresholds', (r) => r.cd.comparisonThresholds, want);
        const DEFAULT_LIMITS = { p95PctChange: 10, errorRateChange: 2, meanPctChange: -1, p99PctChange: -1, throughputPctChange: -1 };
        add(Object.assign(cmp('compare-p99-given', 'webinsight.compare.p99.threshold', '10'), { row: 'WIR-P-033', property: 'webinsight.compare.p99.threshold', value: '10',
            expect: [e.exit(0), thresholds(Object.assign({}, DEFAULT_LIMITS, { p99PctChange: 10 }))] }));
        add(Object.assign(cmp('compare-p99-bad', 'webinsight.compare.p99.threshold', 'abc'), { row: 'WIR-P-033', property: 'webinsight.compare.p99.threshold', value: 'abc', control: 'C50-compare-p99-given',
            expect: [e.exit(0), thresholds(DEFAULT_LIMITS), e.warned('webinsight.compare.p99.threshold')] }));
        add(Object.assign(cmp('compare-throughput-given', 'webinsight.compare.throughput.threshold', '10'), { row: 'WIR-P-034', property: 'webinsight.compare.throughput.threshold', value: '10',
            expect: [e.exit(0), thresholds(Object.assign({}, DEFAULT_LIMITS, { throughputPctChange: 10 }))] }));
        add(Object.assign(cmp('compare-throughput-infinite', 'webinsight.compare.throughput.threshold', 'Infinity'), { row: 'WIR-P-034', property: 'webinsight.compare.throughput.threshold', value: 'Infinity', control: 'C50-compare-throughput-given',
            expect: [e.exit(0), thresholds(DEFAULT_LIMITS), e.warned('webinsight.compare.throughput.threshold')] }));
        // the other three limits, and the file's comparisonThresholds under -J (defaults, then the file, then -J:
        // FEATURES "Configuration precedence", ComparisonThresholdResolver).
        for (const [key, prop, field, v] of [['p95', 'webinsight.compare.p95.threshold', 'p95PctChange', '4'], ['errorrate', 'webinsight.compare.errorrate.threshold', 'errorRateChange', '1'],
            ['mean', 'webinsight.compare.mean.threshold', 'meanPctChange', '7']]) {
            add(Object.assign(cmp('compare-' + key + '-given', prop, v), { row: { p95: 'WIR-P-030', errorrate: 'WIR-P-031', mean: 'WIR-P-032' }[key], property: prop, value: v, control: 'C50-compare-p99-given',
                expect: [e.exit(0), thresholds(Object.assign({}, DEFAULT_LIMITS, { [field]: Number(v) }))] }));
        }
        {
            const c = cmp('compare-file-and-j', 'webinsight.compare.p95.threshold', '4');
            const ann = w(c.id, 'annotations.json', JSON.stringify({ version: '1.0', comparisonThresholds: { p95PctChange: 25, meanPctChange: 3, throughputPctChange: 12 } }, null, 2));
            c.args.push('-Jwebinsight.report.annotations=' + ann);
            add(Object.assign(c, { row: 'WIR-P-059', property: 'comparisonThresholds in the annotations file, beside -Jwebinsight.compare.p95.threshold=4', value: 'p95 25, mean 3, throughput 12',
                control: 'C50-compare-p99-given',
                expect: [e.exit(0), thresholds(Object.assign({}, DEFAULT_LIMITS, { p95PctChange: 4, meanPctChange: 3, throughputPctChange: 12 }))] }));
        }
        // an unknown name: a warning with the nearest known one, and nothing else changes.
        add(c50('unknown-name', [['webinsight.report.titel', 'Settings']], { row: 'WIR-P-037', property: 'webinsight.report.titel', value: 'Settings', control: 'C50-base',
            expect: [e.exit(0), e.report(), e.console(/WARNING.*webinsight\.report\.titel.*did you mean webinsight\.report\.title\?/, 'WARNING ... did you mean webinsight.report.title?'),
                e.json('testName', (r) => r.json.testName, 'JMeter Web Insight Report')] }));
        // a -q file of Windows paths with single backslashes: \t, \n, \r and \f read as control characters, one warning
        // a path property.
        {
            const id = 'C50-backslash-paths';
            const q = w(id, 'run.properties', [
                'webinsight.report.annotations=C:\\tests\\annotations.json',
                'webinsight.report.baseline=C:\\runs\\baseline.jtl',
                'webinsight.report.output=C:\\new\\reports',
                'webinsight.report.serverasserts=C:\\files\\server.json',
                'webinsight.report.servermetrics=C:\\runs\\server.csv',
            ].join('\n') + '\n');
            add({ id, stage: 'C50', dataSet: 'DS1', args: ['-g', plain, '-o', path.join(caseDir(id), 'out'), '-q', q], row: 'WIR-P-038',
                property: 'the five path properties', value: 'C:\\t..., C:\\r..., C:\\n..., C:\\f..., C:\\r... in a -q file', control: 'C50-base',
                expect: ['webinsight.report.annotations', 'webinsight.report.baseline', 'webinsight.report.output', 'webinsight.report.serverasserts', 'webinsight.report.servermetrics']
                    .map((p) => e.console(new RegExp('WARNING.*' + literal(p) + ' holds a control character.*forward slashes'), p + ' holds a control character ... forward slashes')) });
        }
        // a switch set to another word: warned about, and the default stands.
        for (const [ds, sfx] of [[DS1, ''], [sets[1], '-DS2']]) {
        add(c50('junit-word' + sfx, [['webinsight.report.junit', 'yes']], { ds, row: 'WIR-P-039', property: 'webinsight.report.junit', value: 'yes', control: 'C50-junit-true' + sfx,
            expect: [e.exit(0), e.file(NAME + '.xml', false), e.warned('webinsight.report.junit')] }));
        add(c50('junit-true' + sfx, [['webinsight.report.junit', 'true']], { ds, row: 'WIR-P-008', property: 'webinsight.report.junit', value: 'true', control: 'C50-base' + sfx,
            expect: [e.exit(0), e.file(NAME + '.xml')] }));
        }

        // folders with spaces, on -g: every input path and the output path hold spaces.
        {
            const id = 'C50-spaces-g';
            const inDir = path.join(caseDir(id), 'in put', 'folder with spaces');
            fs.mkdirSync(inDir, { recursive: true });
            const ann = path.join(inDir, 'report annotations.json');
            fs.writeFileSync(ann, JSON.stringify({ version: '1.0', assertions: [{ id: 'products-p95', target: { sampler: 'GET /api/products' }, metric: 'p95', fail: { gt: 100000 } }] }, null, 2));
            const sa = path.join(inDir, 'server asserts.json');
            fs.writeFileSync(sa, JSON.stringify({ serverMetrics: annotations().serverMetrics }, null, 2));
            const csv = path.join(inDir, 'server data.csv');
            fs.writeFileSync(csv, fs.readFileSync(mpCsv));
            const base = path.join(inDir, 'base line.jtl');
            fs.copyFileSync(path.join(plans, 'goldens', 'baseline.jtl'), base);
            // JMeter's -o creates the report folder only: its parent must exist ("as folder does not exist and parent
            // folder is not writable"), so the parent with a space is made here.
            fs.mkdirSync(path.join(caseDir(id), 'out dir'), { recursive: true });
            const out = path.join(caseDir(id), 'out dir', 'report with spaces');
            add({ id, stage: 'C50', dataSet: 'DS1', row: 'WIR-P-001', property: '-o and the four input paths', value: 'each with spaces',
                args: ['-g', plain, '-o', out, '-Jwebinsight.report.annotations=' + ann, '-Jwebinsight.report.serverasserts=' + sa,
                    '-Jwebinsight.report.servermetrics=' + csv, '-Jwebinsight.report.baseline=' + base],
                outDir: out,
                expect: [e.exit(0), e.report(), e.json('assertsEvaluated', (r) => r.json.assertsEvaluated, true),
                    e.json('the client verdict (products-p95)', (r) => r.json.status, 'PASS'),
                    e.json('the baseline read', (r) => r.cd.hasComparison, true)].concat(judged(base1)) });
        }
        // folders with spaces, on a listener run: the output folder and the annotations file.
        const listenerJmx = path.join(dir, 'settings-listener.jmx');
        jmx(listenerJmx, { loops: 3, bodyChars: 300 });
        const listener = (key, props, extra) => {
            const id = `C50-${key}`;
            fs.mkdirSync(caseDir(id), { recursive: true });
            const out = extra && extra.outDir || path.join(caseDir(id), 'out');
            return Object.assign({ id, stage: 'C50', dataSet: 'a listener run', outDir: out,
                args: ['-n', '-t', listenerJmx, '-l', path.join(caseDir(id), 'results.jtl'), '-Jwebinsight.report.output=' + out]
                    .concat(props.map(([k, v]) => '-J' + k + '=' + v)) }, extra);
        };
        {
            const id = 'C50-spaces-listener';
            const inDir = path.join(caseDir(id), 'in put');
            fs.mkdirSync(inDir, { recursive: true });
            const ann = path.join(inDir, 'report annotations.json');
            fs.writeFileSync(ann, JSON.stringify({ version: '1.0', assertions: [{ id: 'ok-p95', target: { sampler: 'GET /settings/ok' }, metric: 'p95', fail: { gt: 100000 } }] }, null, 2));
            add(listener('spaces-listener', [['webinsight.report.annotations', ann]], { row: 'WIR-P-001', property: 'webinsight.report.output and .annotations', value: 'folders with spaces',
                outDir: path.join(caseDir(id), 'listener out', 'with spaces'),
                expect: [e.exit(0), e.report(), e.json('assertsEvaluated', (r) => r.json.assertsEvaluated, true), e.json('totalSamples', (r) => r.json.totalSamples, 6)] }));
        }
        // the panel's fields, saved in the JMX, on a non-GUI run; and -J over a field ("-J properties override GUI fields").
        {
            const fieldsJmx = path.join(dir, 'settings-listener-fields.jmx');
            jmx(fieldsJmx, { loops: 3, bodyChars: 300, fields: { 'WebInsightReport.reportTitle': 'Title From The Panel', 'WebInsightReport.reportFilename': 'panel report.html' } });
            const viaPanel = (key, props, extra) => Object.assign(listener(key, props, extra), { reportName: 'panel report' }, extra, {
                args: listener(key, props, extra).args.map((a) => a === listenerJmx ? fieldsJmx : a) });
            add(viaPanel('panel-fields', [], { row: 'WIR-P-050', property: 'the panel\'s Report Title and Report Filename (WebInsightReport.reportTitle, .reportFilename in the JMX)',
                value: 'Title From The Panel, panel report.html', control: 'C50-spaces-listener',
                expect: [e.exit(0), e.file('panel report.html'), e.file('panel report.json'), e.json('testName', (r) => r.json && r.json.testName, 'Title From The Panel')] }));
            add(viaPanel('panel-fields-under-j', [['webinsight.report.title', 'Title From J']], { row: 'WIR-P-050', property: 'webinsight.report.title over the panel\'s Report Title',
                value: 'Title From J', control: 'C50-panel-fields',
                expect: [e.exit(0), e.file('panel report.html'), e.json('testName', (r) => r.json && r.json.testName, 'Title From J')] }));
        }
        // the error body: a listener run whose failing sampler answers 300 characters.
        const BODY = []; for (let i = 1; i <= 60; i++) BODY.push(String(i).padStart(4, '0') + ',');
        const FULL = BODY.join('');
        const bodyOf = (r) => { const x = (r.cd && r.cd.errorRecords || []).find((q) => q.sampler === 'POST /settings/fails'); return x ? (x.body || x.responseBody || '') : null; };
        const EB = 'webinsight.error.body.maxsize';
        add(listener('error-body-default', [], { row: 'WIR-P-029', property: EB, value: '(none: 16384)',
            expect: [e.exit(0), e.json('the error body', bodyOf, FULL)] }));
        add(listener('error-body-given', [[EB, '100']], { row: 'WIR-P-029', property: EB, value: '100', control: 'C50-error-body-default',
            expect: [e.exit(0), e.pred('the error body cut to its first 100 characters', FULL.slice(0, 100) + ' and nothing after it', (r) => {
                const b = bodyOf(r); return { ok: b !== null && b.indexOf(FULL.slice(0, 100)) === 0 && b.indexOf(FULL.slice(100, 105)) < 0, actual: b === null ? 'no error record' : JSON.stringify(b.slice(0, 140)) + ' (' + b.length + ' characters)' };
            })] }));
        add(listener('error-body-zero', [[EB, '0']], { row: 'WIR-P-029', property: EB, value: '0', control: 'C50-error-body-default',
            expect: [e.exit(0), e.pred('the error body cut to no character', 'nothing of the body, only the mark of a cut body ("...", as after the 100 characters of C50-error-body-given)', (r) => { const b = bodyOf(r); return { ok: b === '...' || b === '', actual: b === null ? 'no error record' : JSON.stringify(b.slice(0, 60)) }; })] }));
        for (const [k, v] of [['negative', '-1'], ['word', 'large']]) {
            add(listener('error-body-' + k, [[EB, v]], { row: 'WIR-P-029', property: EB, value: v, control: 'C50-error-body-given',
                expect: [e.exit(0), e.json('the error body (the default kept)', bodyOf, FULL), e.warned(EB)] }));
        }
        // the listener and webinsight.report.servermetrics: ignored at the end of a run (an INFO line), the interim
        // report reads NOT_COLLECTED, and the NEXT line names the file.
        {
            const id = 'C50-listener-servermetrics';
            fs.mkdirSync(caseDir(id), { recursive: true });
            const ann = path.join(caseDir(id), 'annotations.json');
            fs.writeFileSync(ann, JSON.stringify(annotations(), null, 2));
            const csv = path.join(caseDir(id), 'server data.csv');
            fs.writeFileSync(csv, 'time,component,metric,instance,value\n');
            add(listener('listener-servermetrics', [['webinsight.report.annotations', ann], [SM, csv]], { row: 'WIR-P-013', property: SM, value: 'a CSV, on a listener run',
                expect: [e.exit(0), e.report(), e.json('serverData.state', (r) => r.json.serverData.state, 'NOT_COLLECTED'),
                    e.pred('the NEXT line names the file', 'WEB-INSIGHT-REPORT: NEXT ... server data.csv', (r) => { const l = r.console.split(/\r?\n/).find((x) => /WEB-INSIGHT-REPORT: NEXT/.test(x)); return { ok: !!l && l.indexOf('server data.csv') >= 0, actual: l ? l.slice(0, 260) : 'no NEXT line' }; }),
                    e.pred('an INFO line says the listener does not read it', 'INFO ... ' + SM, (r) => { const l = r.log.split(/\r?\n/).find((x) => /INFO/.test(x) && x.indexOf(SM) >= 0 && !/Setting JMeter property/.test(x)); return { ok: !!l, actual: l ? l.replace(/^.*?INFO/, 'INFO').slice(0, 240) : 'none' }; })] }));
        }
        // JMeter's own result-file properties: a listener run with columns off and end-time stamps, then -g over the
        // file it wrote with the same properties. The two reports must count the same run.
        // Only the columns JMeter's own dashboard can do without are off: -g runs it beside this exporter, and it stops
        // on a file without bytes, Latency, thread counts or Connect ("No column <bytes> found in sample metadata ...
        // check #jmeter.save.saveservice.* properties", then the same for <Latency>; JMeter's "Generating Report
        // Dashboard" lists the columns it needs). IdleTime is not one of them, and the end-time stamps are the point.
        const jm = [['jmeter.save.saveservice.idle_time', 'false'], ['sampleresult.timestamp.start', 'false']];
        add(listener('saveservice-listener', jm, { row: 'WIR-P-052', property: 'jmeter.save.saveservice.* and sampleresult.timestamp.start', value: 'IdleTime off, end-time stamps',
            expect: [e.exit(0), e.report(), e.json('totalSamples', (r) => r.json.totalSamples, 6)] }));
        {
            const id = 'C50-saveservice-g';
            fs.mkdirSync(caseDir(id), { recursive: true });
            const theirs = path.join(caseDir('C50-saveservice-listener'), 'out', NAME + '.json');
            add({ id, stage: 'C50', dataSet: 'the listener run of C50-saveservice-listener', phase: 2, row: 'WIR-P-052',
                property: 'jmeter.save.saveservice.* and sampleresult.timestamp.start', value: 'the same, on -g over the listener\'s file',
                args: ['-g', path.join(caseDir('C50-saveservice-listener'), 'results.jtl'), '-o', path.join(caseDir(id), 'out')].concat(jm.map(([k, v]) => '-J' + k + '=' + v)),
                expect: [e.exit(0), e.pred('the same run as the listener counted', 'window, totals and every sampler\'s count, errors, min, max and mean equal to ' + path.basename(path.dirname(path.dirname(theirs))), (r) => {
                    const l = readJson(theirs);
                    if (!l || !r.json) return { ok: false, actual: 'a report is missing' };
                    const pick = (j) => ({ window: [j.window.startMillis, j.window.endMillis], totals: [j.totalSamples, j.totalErrors],
                        samplers: j.samplers.map((s) => [s.name, s.sampleCount, s.errorCount, s.min, s.max, s.mean]).sort() });
                    const a = JSON.stringify(pick(r.json)), b = JSON.stringify(pick(l));
                    return { ok: a === b, actual: a === b ? 'equal' : '-g ' + a.slice(0, 200) + ' / listener ' + b.slice(0, 200) };
                })] });
        }
        // annotation files that hold only notes, or only markers.
        {
            const notes = w('C50-notes-only', 'notes only.json', JSON.stringify({ testNotes: 'Only notes in this file, 7Q4.' }));
            add(c50('notes-only', [['webinsight.report.annotations', notes]], { row: 'WIR-P-060', property: 'webinsight.report.annotations', value: 'a file with only testNotes',
                expect: [e.exit(0), e.report(), e.json('assertsEvaluated', (r) => r.json.assertsEvaluated, false),
                    e.pred('the notes on the page', 'Only notes in this file, 7Q4.', (r) => ({ ok: !!r.html && r.html.indexOf('Only notes in this file, 7Q4.') >= 0, actual: r.html && r.html.indexOf('Only notes in this file, 7Q4.') >= 0 ? 'present' : 'absent' })),
                    e.noConsole(/WEB-INSIGHT-REPORT: (WARNING|CONFIG ERROR)/, 'no WARNING or CONFIG ERROR')] }));
            const marks = w('C50-markers-only', 'markers only.json', JSON.stringify({ timelineMarkers: [{ timestamp: DS1.start + 5000, label: 'Only marker 7Q4' }] }));
            add(c50('markers-only', [['webinsight.report.annotations', marks]], { row: 'WIR-P-058', property: 'webinsight.report.annotations', value: 'a file with only timelineMarkers',
                expect: [e.exit(0), e.report(), e.json('assertsEvaluated', (r) => r.json.assertsEvaluated, false),
                    e.json('the marker in the chart data', (r) => (r.cd.timelineMarkers || []).map((m) => [m.label, m.timestamp]), [['Only marker 7Q4', DS1.start + 5000]]),
                    e.noConsole(/WEB-INSIGHT-REPORT: (WARNING|CONFIG ERROR)/, 'no WARNING or CONFIG ERROR')] }));
        }
    }

    // ---------------------------------------------------------------- C51: JMeter's own side
    // A copy of JMeter's bin folder, given with -d: JMeter reads its property files there and its classes from the
    // install, so reportgenerator.properties is changed in the copy only.
    if (want('C51')) {
        const copyBin = (id, drop) => {
            const h = path.join(caseDir(id), 'jmeter home');
            fs.cpSync(path.join(home, 'bin'), path.join(h, 'bin'), { recursive: true });
            const rg = path.join(h, 'bin', 'reportgenerator.properties');
            if (drop) fs.writeFileSync(rg, fs.readFileSync(rg, 'utf8').split(/\r?\n/).filter((l) => l.indexOf('exporter.webinsight') < 0).join('\n'));
            return h;
        };
        {
            const keep = copyBin('C51-exporter-line-kept', false);
            add({ id: 'C51-exporter-line-kept', stage: 'C51', dataSet: 'DS1', row: 'WIR-P-051', property: 'jmeter.reportgenerator.exporter.webinsight.classname', value: 'as installed (a copy of bin, -d)',
                args: ['-d', keep, '-g', plain, '-o', path.join(caseDir('C51-exporter-line-kept'), 'out')],
                expect: [e.exit(0), e.report(), e.file('index.html')] });
            const drop = copyBin('C51-exporter-line-missing', true);
            add({ id: 'C51-exporter-line-missing', stage: 'C51', dataSet: 'DS1', row: 'WIR-P-051', property: 'jmeter.reportgenerator.exporter.webinsight.classname', value: 'missing (Tutorial 14: only JMeter\'s own dashboard)',
                control: 'C51-exporter-line-kept', args: ['-d', drop, '-g', plain, '-o', path.join(caseDir('C51-exporter-line-missing'), 'out')],
                expect: [e.exit(0), e.noReport(), e.file('index.html'), e.noConsole(/WEB-INSIGHT-REPORT/, 'no WEB-INSIGHT-REPORT line')] });
            fs.mkdirSync(caseDir('C51-exporter-class-wrong'), { recursive: true });
            add({ id: 'C51-exporter-class-wrong', stage: 'C51', dataSet: 'DS1', row: 'WIR-P-051', property: 'jmeter.reportgenerator.exporter.webinsight.classname', value: 'com.example.NoSuchExporter',
                control: 'C51-exporter-line-kept', args: ['-g', plain, '-o', path.join(caseDir('C51-exporter-class-wrong'), 'out'), '-Jjmeter.reportgenerator.exporter.webinsight.classname=com.example.NoSuchExporter'],
                expect: [e.exit(1), e.noReport(), e.console(/Class name "com\.example\.NoSuchExporter" is not valid/, 'Class name "com.example.NoSuchExporter" is not valid')] });
        }
        // PowerShell: an unquoted -Jwebinsight.report.title=... is split at the first dot by Windows PowerShell 5.1.
        // Where the shell does not split it (pwsh may not), the title must arrive; never a silent loss.
        const ps = (id, title, quote) => {
            const arg = `${quote}-Jwebinsight.report.title=${title}${quote}`;
            const script = w(id, 'run.ps1', 'param([string]$JMeter, [string]$Jtl, [string]$Out)\n'
                + `& $JMeter -g $Jtl -o $Out ${arg}\nexit $LASTEXITCODE\n`);
            return { id, stage: 'C51', dataSet: 'DS1', mode: 'powershell', args: [script, plain, path.join(caseDir(id), 'out')], title };
        };
        add(Object.assign(ps('C51-powershell-unquoted', 'SplitByPowerShell', ''), { row: 'WIR-P-036', property: 'a property named exactly webinsight', value: '-Jwebinsight.report.title=SplitByPowerShell, unquoted',
            expect: [e.pred('split and refused, or not split and applied', 'Windows PowerShell 5.1: CONFIG ERROR naming PowerShell, JMeter exit 1 (jmeter.bat errorlevel=1, then 0, Tutorial 14); a shell that does not split: the title, exit 0', (r) => {
                const split = /CONFIG ERROR - JMeter received a property named "webinsight"\. .*PowerShell.*-Jwebinsight\.report\.title=\.\.\..*in single quotes \('-Jwebinsight.*-q run\.properties/.test(r.console)
                    && !/CONFIG ERROR[^\n]*SplitByPowerShell/.test(r.console);
                const shell = (read(path.join(r.dir, 'shell')) || '').trim();
                const applied = r.json && r.json.testName === 'SplitByPowerShell';
                // Windows PowerShell runs jmeter.bat, which "returns 0 even when the run failed" (Tutorial 14, "Exit codes on
            // Windows"): JMeter's own exit 1 is the errorlevel=1 the batch file prints before its pause.
            const jm1 = /exiting 1 because webinsight\.report\.failonerror=true/.test(r.console) && /^errorlevel=1\s*$/m.test(r.console);
            if (/^powershell/.test(shell)) return { ok: split && jm1 && r.rc === 0, actual: shell + ': ' + (split ? 'CONFIG ERROR naming PowerShell' : 'no CONFIG ERROR') + (jm1 ? ', JMeter exit 1 (errorlevel=1)' : ', no errorlevel=1') + ', jmeter.bat exit ' + r.rc };
                return { ok: (split && r.rc === 1) || (applied && r.rc === 0), actual: shell + ': ' + (split ? 'split, CONFIG ERROR' : applied ? 'not split, title applied' : 'neither: the setting was lost') + ', exit ' + r.rc };
            })] }));
        add(Object.assign(ps('C51-powershell-quoted', 'QuotedForPowerShell', '"'), { row: 'WIR-P-036', property: 'webinsight.report.title', value: '"-Jwebinsight.report.title=QuotedForPowerShell", quoted', control: 'C51-powershell-unquoted',
            expect: [e.exit(0), e.json('testName', (r) => r.json.testName, 'QuotedForPowerShell'), e.noConsole(/CONFIG ERROR/, 'no CONFIG ERROR')] }));
        // F-834: the quotes the refusal advises. In double quotes PowerShell empties ${timestamp} and every other $ name.
        add(Object.assign(ps('C51-powershell-single-quoted', 'Over $100', "'"), { row: 'WIR-P-036', property: 'webinsight.report.title', value: "'-Jwebinsight.report.title=Over $100', in single quotes", control: 'C51-powershell-quoted',
            expect: [e.exit(0), e.json('testName', (r) => r.json.testName, 'Over $100'), e.noConsole(/CONFIG ERROR/, 'no CONFIG ERROR')] }));

        // F-839: a -q file in an encoding JMeter's Properties.load does not read. Windows PowerShell's > and Out-File
        // write UTF-16, whose settings are all lost; -Encoding UTF8 writes a mark that costs the first one.
        const settings = 'webinsight.report.title=FromTheFile\r\nwebinsight.report.junit=true\r\n';
        const qFile = (id, value, bytes, more, ...beside) => add(Object.assign({ id, stage: 'C51', dataSet: 'DS1', row: 'WIR-P-036',
            property: 'webinsight.report.title and .junit in a -q file', value,
            args: ['-g', plain, '-o', path.join(caseDir(id), 'out'), '-q', w(id, 'run.properties', bytes), ...beside] }, more));
        qFile('C51-q-file-plain', 'plain text', settings, {
            expect: [e.exit(0), e.json('testName', (r) => r.json.testName, 'FromTheFile'), e.file(NAME + '.xml'), e.noConsole(/CONFIG ERROR/, 'no CONFIG ERROR')] });
        qFile('C51-q-file-utf16', 'UTF-16 LE, as Out-File writes it', Buffer.from('\ufeff' + settings, 'utf16le'), { control: 'C51-q-file-plain',
            expect: [e.exit(1), e.report(), e.file(NAME + '.xml', false),
                e.console(/^WEB-INSIGHT-REPORT: CONFIG ERROR - 2 settings never reached the plugin: webinsight\.report\.junit, webinsight\.report\.title\. Their properties file holds text saved as UTF-16.*$/m, 'CONFIG ERROR naming both settings and UTF-16')] });
        qFile('C51-q-file-utf8-mark', 'UTF-8 with a byte order mark', '\ufeff' + settings, { control: 'C51-q-file-plain',
            expect: [e.exit(1), e.report(), e.file(NAME + '.xml'),
                e.console(/^WEB-INSIGHT-REPORT: CONFIG ERROR - 1 setting never reached the plugin: webinsight\.report\.title\. Its properties file is saved as UTF-8 with a byte order mark.*$/m, 'CONFIG ERROR naming the first setting and the mark')] });
        // The review of F-839: >> onto a line with no line end puts the lost name into that line's value. A setting the
        // run has with the same value is not lost; with another value nobody can tell which one was meant, -J's included,
        // because JMeter merges -J and the files into one set.
        qFile('C51-q-file-utf16-added', 'UTF-16 added by >> to a last line with no line end',
            Buffer.concat([Buffer.from('webinsight.report.title=FromTheFile'), Buffer.from('webinsight.report.junit=true\r\n', 'utf16le')]), { control: 'C51-q-file-plain',
                expect: [e.exit(1), e.report(), e.file(NAME + '.xml', false),
                    e.console(/^WEB-INSIGHT-REPORT: CONFIG ERROR - 1 setting never reached the plugin: webinsight\.report\.junit\. Its properties file holds text saved as UTF-16.*$/m, 'CONFIG ERROR naming the setting that was added'),
                    e.console(/^WEB-INSIGHT-REPORT: CONFIG ERROR - webinsight\.report\.title has a wrong value: .*$/m, 'CONFIG ERROR naming the setting it was added to')] });
        qFile('C51-q-file-utf16-behind', 'junit=false, then junit=true added in UTF-16 by >>',
            Buffer.concat([Buffer.from('webinsight.report.title=FromTheFile\r\nwebinsight.report.junit=false\r\n'), Buffer.from('webinsight.report.junit=true\r\n', 'utf16le')]), { control: 'C51-q-file-plain',
                expect: [e.exit(1), e.json('testName', (r) => r.json.testName, 'FromTheFile'), e.file(NAME + '.xml', false),
                    e.console(/^WEB-INSIGHT-REPORT: CONFIG ERROR - webinsight\.report\.junit stands twice with different values, and nobody can tell which one was meant: the run uses "false"\. .*$/m, 'CONFIG ERROR naming the setting and the value in use')] });
        qFile('C51-q-file-utf16-other', 'UTF-16, the title with -J and another value', Buffer.from('\ufeff' + settings, 'utf16le'), { control: 'C51-q-file-utf16',
            expect: [e.exit(1), e.json('testName', (r) => r.json.testName, 'FromTheCommand'),
                e.console(/^WEB-INSIGHT-REPORT: CONFIG ERROR - 1 setting never reached the plugin: webinsight\.report\.junit\. .*$/m, 'CONFIG ERROR naming the lost setting'),
                e.console(/^WEB-INSIGHT-REPORT: CONFIG ERROR - webinsight\.report\.title stands twice with different values, and nobody can tell which one was meant: the run uses "FromTheCommand"\. .*$/m, 'CONFIG ERROR naming the setting with two values')] },
            '-Jwebinsight.report.title=FromTheCommand');
        qFile('C51-q-file-utf16-copy', 'UTF-16, and both settings with -J and the same values', Buffer.from('\ufeff' + settings, 'utf16le'), { control: 'C51-q-file-utf16',
            expect: [e.exit(0), e.json('testName', (r) => r.json.testName, 'FromTheFile'), e.file(NAME + '.xml'), e.noConsole(/CONFIG ERROR/, 'no CONFIG ERROR'),
                e.console(/^WEB-INSIGHT-REPORT: WARNING - webinsight\.report\.junit, webinsight\.report\.title have the same values in the run.*$/m, 'WARNING naming both settings')] },
            '-Jwebinsight.report.title=FromTheFile', '-Jwebinsight.report.junit=true');
        // Of indented lines in UTF-16 Java's reader keeps nothing, so WIR reads the file again, by its path on JMeter's
        // command line: here one with a blank. Without a setting of WIR in it the same file is only a WARNING.
        const indented = (id, value, lines, expect) => add({ id, stage: 'C51', dataSet: 'DS1', row: 'WIR-P-036', control: 'C51-q-file-plain',
            property: 'webinsight.report.title and .junit in a -q file', value,
            args: ['-q', w(id, 'run one.properties', Buffer.from('\ufeff' + lines.join('\r\n') + '\r\n', 'utf16le')), '-g', plain, '-o', path.join(caseDir(id), 'out')], expect });
        indented('C51-q-file-utf16-indented', 'UTF-16, both settings on indented lines below another one',
            ['summariser.name=nightly', '  webinsight.report.title=FromTheFile', '\twebinsight.report.junit=true'],
            [e.exit(1), e.report(), e.file(NAME + '.xml', false),
                e.console(/^WEB-INSIGHT-REPORT: CONFIG ERROR - 2 settings never reached the plugin: webinsight\.report\.junit, webinsight\.report\.title\. Their properties file holds text saved as UTF-16.*$/m, 'CONFIG ERROR naming both settings and UTF-16')]);
        indented('C51-q-file-utf16-not-ours', 'UTF-16, with no setting of WIR in it', ['summariser.name=nightly', '  summariser.interval=30'],
            [e.exit(0), e.report(), e.noConsole(/CONFIG ERROR/, 'no CONFIG ERROR'),
                e.console(/^WEB-INSIGHT-REPORT: WARNING - a properties file of this run holds text saved as UTF-16.*$/m, 'WARNING naming UTF-16')]);
        // The way to write a letter that the message and the documents give: right in every encoding
        qFile('C51-q-file-letter-by-number', 'a letter written as \\u00DC', 'webinsight.report.title=\\u00DCbersicht \\u20AC \\u4E2D\r\n', { control: 'C51-q-file-plain',
            expect: [e.exit(0), e.json('testName', (r) => r.json.testName, '\u00DCbersicht \u20AC \u4E2D'), e.noConsole(/CONFIG ERROR/, 'no CONFIG ERROR')] });
    }
    return cases;
}

// ------------------------------------------------------------------------------------------------- the commands
function prepare(dir, plans, home, stage) {
    fs.mkdirSync(dir, { recursive: true });
    const cases = defineCases({ dir, plans, home, stage });
    fs.writeFileSync(path.join(dir, 'cases.json'), JSON.stringify(cases.map((c) => ({ id: c.id, outDir: c.outDir || null })), null, 1));
    const tsv = [];
    for (const c of cases) {
        fs.mkdirSync(path.join(dir, c.id), { recursive: true });
        fs.writeFileSync(path.join(dir, c.id, 'args.txt'), c.args.join('\n') + '\n');
        tsv.push([c.id, c.phase, c.mode].join('\t'));
    }
    fs.writeFileSync(path.join(dir, 'cases.tsv'), tsv.join('\n') + '\n');
    console.log(`[${stage}] ${cases.length} cases written`);
}

function judgeOne(c, run) {
    const lines = [];
    let failed = 0, known = 0, gone = 0;
    for (const x of c.expect) {
        const res = x.test(run);
        if (x.known) {
            if (res.ok) { gone++; lines.push({ what: x.what, expected: x.expected, actual: res.actual, status: 'fail', note: 'the known difference ' + x.known + ' is gone: look at the case again' }); }
            else { known++; lines.push({ what: x.what, expected: x.expected, actual: res.actual, status: 'known', note: x.known }); }
        } else {
            if (!res.ok) failed++;
            lines.push({ what: x.what, expected: x.expected, actual: res.actual, status: res.ok ? 'pass' : 'fail' });
        }
    }
    return { lines, failed: failed + gone, known };
}

function judge(dir, stage) {
    const ids = JSON.parse(fs.readFileSync(path.join(dir, 'cases.json'), 'utf8'));
    const all = defineCasesForJudge(dir, stage);
    const byId = new Map(all.map((c) => [c.id, c]));
    const out = [];
    const cache = new Map();
    const load = (id) => {
        if (!cache.has(id)) { const k = byId.get(id); const r = loadRunAt(path.join(dir, id), k && k.outDir, k && k.reportName || NAME); r.args = k && k.args; cache.set(id, r); }
        return cache.get(id);
    };
    let failures = 0, knownCount = 0, skipped = 0;
    for (const { id, outDir } of ids) {
        const c = byId.get(id);
        const run = load(id);
        let result;
        if (run.skipped) {
            skipped++;
            result = { status: 'skip', lines: [], note: run.skipped.trim() };
        } else {
            const own = judgeOne(c, run);
            let controlNote = '';
            let status = own.failed ? 'fail' : own.known ? 'known' : 'pass';
            if (c.control) {
                const crun = load(c.control);
                if (crun.skipped) controlNote = 'control ' + c.control + ' skipped';
                else {
                    const plain = c.expect.filter((x) => !x.known);
                    const caught = plain.map((x) => ({ x, res: x.test(crun) })).filter((y) => !y.res.ok);
                    if (caught.length) controlNote = 'control ' + c.control + ' (the setting left out) fails it, as it must: ' + caught[0].x.what + ' reads ' + caught[0].res.actual;
                    else { controlNote = 'control ' + c.control + ' passes it too: the check cannot tell the setting from its absence'; status = 'fail'; }
                }
            }
            result = { status, lines: own.lines, note: controlNote };
        }
        if (result.status === 'fail') failures++;
        if (result.status === 'known') knownCount++;
        const firstBad = result.lines.find((l) => l.status === 'fail') || result.lines.find((l) => l.status === 'known');
        console.log(`[${stage}] ${result.status.toUpperCase().padEnd(5)} ${id} (${c.row}, ${c.property} = ${c.value})`
            + (firstBad ? ` -- ${firstBad.what}: expected ${firstBad.expected}, got ${firstBad.actual}${firstBad.note ? ' [' + firstBad.note + ']' : ''}` : '')
            + (result.status === 'skip' ? ' -- ' + result.note : ''));
        out.push(JSON.stringify({ case: id, stage, row: c.row, property: c.property, value: c.value, dataSet: c.dataSet,
            args: c.args.map((a) => a.split(dir).join('<stage>')), status: result.status, checks: result.lines, control: result.note || null }));
    }
    fs.writeFileSync(path.join(dir, 'checks.jsonl'), out.join('\n') + '\n');
    console.log(`[${stage}] ${ids.length} cases: ${ids.length - failures - knownCount - skipped} pass, ${knownCount} known, ${failures} fail, ${skipped} skipped`);
    return failures;
}
function loadRunAt(caseDir, outDir, name = NAME) {
    const r = loadRun(caseDir, name);
    if (outDir && outDir !== path.join(caseDir, 'out')) {
        let files = []; try { files = fs.readdirSync(outDir); } catch (x) { files = []; }
        const html = read(path.join(outDir, name + '.html'));
        Object.assign(r, { out: outDir, files, html, json: readJson(path.join(outDir, name + '.json')), cd: chartData(html, outDir) });
    }
    return r;
}
// The judge rebuilds the case list from the same definitions, over the inputs prepare wrote (it reads only).
function defineCasesForJudge(dir, stage) {
    const ctx = JSON.parse(fs.readFileSync(path.join(dir, 'context.json'), 'utf8'));
    const realMkdir = fs.mkdirSync, realWrite = fs.writeFileSync, realCopy = fs.copyFileSync, realCp = fs.cpSync;
    fs.mkdirSync = () => undefined; fs.writeFileSync = () => undefined; fs.copyFileSync = () => undefined; fs.cpSync = () => undefined;
    try { return defineCases(Object.assign(ctx, { dir, stage })); }
    finally { fs.mkdirSync = realMkdir; fs.writeFileSync = realWrite; fs.copyFileSync = realCopy; fs.cpSync = realCp; }
}

const [cmd, a1, a2, a3, a4] = process.argv.slice(2);
if (cmd === 'prepare') {
    fs.mkdirSync(a1, { recursive: true });
    fs.writeFileSync(path.join(a1, 'context.json'), JSON.stringify({ plans: a2, home: a3 }));
    prepare(a1, a2, a3, a4);
} else if (cmd === 'judge') {
    process.exit(judge(a1, a2) ? 1 : 0);
} else {
    console.error('usage: settings-cases.js prepare <stage dir> <test-plans dir> <JMETER_HOME> <stage> | judge <stage dir> <stage>');
    process.exit(2);
}
