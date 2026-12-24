/**
 * The judge of the GUI scenarios (test-plans/gui/gui-run.js, run-docker-tests.sh's E38 to E41) sees what it must.
 *
 * The scenarios need Docker and a virtual display, so only the release tier runs them. This holds their judge offline:
 * a run that is right in every way passes every check, and then one fault a line is planted in a fresh copy of it, and
 * the check it belongs to must fail. A scenario that saw nothing must not pass. (M-WIR-COMPATIBILITY-01.)
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const gui = require('../gui/gui-run.js');

const root = fs.mkdtempSync(path.join(os.tmpdir(), 'gui-run-'));
process.on('exit', () => fs.rmSync(root, { recursive: true, force: true }));

const HEAD = 'timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success';
const ROWS = Array.from({ length: 1200 }, (_, i) => `${1700000000000 + i},100,GET,200,OK,T 1-1,text,${i % 100 === 7 ? 'false' : 'true'}`);
const GOLDENS = [HEAD, ...ROWS].join('\n') + '\n';
const DIALOG = 'Verdict: FAIL\nServer data\nRead /goldens/server-metrics.csv (saved 2026-12-23 22:00, 4 KB)\nwir-collect: OK kafka/up\nWrote /results/report/gui-report.html\n';
const BUTTONS = 'Open report off [This desktop cannot open a browser from Java - open /results/report/gui-report.html yourself (Copy copies it).]\nCopy on\nClose on\n';

let made = 0;
/** What a right run of a scenario leaves in its folder. */
function run(scenario) {
    const dir = path.join(root, String(++made));
    gui.prepare(dir, scenario);
    const put = (name, text) => { const f = path.join(dir, name); fs.mkdirSync(path.dirname(f), { recursive: true }); fs.writeFileSync(f, text); };
    const edit = (name, from, to) => { const t = fs.readFileSync(path.join(dir, name), 'utf8'); assert.ok(t.includes(from), `${name} holds no "${from}"`); put(name, t.replace(from, to)); };
    const drop = (name) => { assert.ok(fs.existsSync(path.join(dir, name)), name); fs.rmSync(path.join(dir, name), { recursive: true }); };
    const n = scenario === 'E39' ? 400 : 1200, errors = ROWS.slice(0, n).filter((r) => r.endsWith('false')).length;
    const jtl = [HEAD, ...ROWS.slice(0, n)].join('\n') + '\n';
    let minute = 10;
    const report = (folder, status) => {
        const at = '2026-12-23 22:' + minute++ + ':00 UTC';
        put(folder + '/gui-report.json', JSON.stringify({ generatedAt: at, totalSamples: n, totalErrors: errors, ...(status === 'NOT_JUDGED' ? { serverData: { state: 'NOT_COLLECTED' } } : { serverAsserts: [{ status: 'WARN' }, { status: 'FAIL' }, { status }] }), pad: 'x'.repeat(100) }).replace('"generatedAt":', '"generatedAt" : '));
        put(folder + '/gui-report.html', `<p id="reportGeneratedAt" data-generated-at="${at}">Generated: ${at}</p>${status} ${'y'.repeat(100)}`);
        put(folder + '/gui-report.xml', `<testsuites>${status} ${'z'.repeat(100)}</testsuites>`);
    };
    for (const f of ['first-run', 'second-run', 'without-gui']) report(f, 'NOT_JUDGED');
    for (const f of ['rebuilt', 'dash-g']) report(f, 'PASS');
    if (scenario === 'E39') report('stopped', 'NOT_JUDGED');
    for (const f of ['first-run.jtl', 'second-run.jtl', 'stopped.jtl']) put(f, jtl);
    put('language', '');

    const labels = Object.entries(gui.FIELDS), line = 'Resolves to /goldens/server-metrics.csv · found, 4 KB';
    const panel = (name, values, junit, rebuild) => Object.assign({ step: 'panel', name }, values, { 'Generate JUnit XML': junit, ['button ' + gui.REBUILD]: rebuild,
        'line under Server data': line });
    const typed = Object.fromEntries(labels.map(([l, [, v]]) => [l, v]));
    const empty = Object.fromEntries(labels.map(([l], i) => [l, i ? '' : 'JMeter Web Insight Report']));
    const expressions = Object.fromEntries(labels.map(([l, [p]]) => [l, gui.EXPRESSIONS[p]]));
    let seen = [
        { step: 'browse', name: 'aggregate', buttons: '1', seen: '1', room: '932', window: '1280' }, { step: 'browse', name: 'listener', buttons: '5', seen: scenario === 'E41' ? '5' : '0', room: '932', window: '1280' },
        panel('opened', scenario === 'E40' ? expressions : empty, 'not ticked', 'off'), Object.assign(panel('typed', typed, 'ticked', 'off'), { 'line under Server data': `<html>${line}<br>The results file /results/results.jtl does not exist - it is written while the test runs, so run the test first.</html>` }),
        Object.assign(panel('after the run', typed, 'ticked', 'on'), { 'line under Server data': `<html>${line} · saved 22:06, before this run ended (22:45) - the previous run's export?</html>` }), panel('running', typed, 'ticked', 'off'), panel('stopped', typed, 'ticked', 'on'),
        { step: 'table', name: 'stopped', text: `Label\t# Samples\tAverage\tMedian\t90% Line\tMin\tMax\tError %\nGET\t${n}\t100\t100\t100\t100\t100\t${errors / n}\nTOTAL\t${n}\t100\t100\t100\t100\t100\t${errors / n}` },
        { step: 'dialog', name: 'rebuilt', title: 'Report rebuilt', text: DIALOG, buttons: BUTTONS },
        { step: 'clipboard', name: 'copied', text: DIALOG },
        { step: 'end', code: '0' },
    ];
    const write = () => put('seen.jsonl', seen.map((s) => JSON.stringify(s)).join('\n') + '\n');
    write();
    if (scenario === 'E38') {   // what the window saved: the fields typed
        const xml = (s) => s.replace(/&/g, '&amp;').replace(/"/g, '&quot;');
        edit('plan.jmx', '<boolProp name="ResultCollector.error_logging">false</boolProp>\n        <objProp>', '<!-- the Aggregate Report\'s -->\n        <objProp>');
        edit('plan.jmx', '<boolProp name="ResultCollector.error_logging">false</boolProp>', labels.map(([, [p, v]]) => `<stringProp name="${p}">${xml(v)}</stringProp>`).join('')
            + `<boolProp name="${gui.JUNIT}">true</boolProp>`);
    }
    if (scenario === 'E40') { edit('plan.jmx', '<hashTree/>', '<hashTree></hashTree>'); edit('plan.jmx', '${__P(junit,true)}', 'false'); }
    return { dir, put, edit, drop, see: (change) => { seen = change(seen) || seen; write(); }, step: (step, name) => seen.find((s) => s.step === step && s.name === name) };
}
const failures = (r, scenario) => gui.judge(r.dir, scenario, GOLDENS).filter((c) => !c.ok).map((c) => c.id.slice(4) + ' [' + c.actual + ']');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

for (const [scenario, count] of [['E38', 29], ['E39', 13], ['E40', 10], ['E41', 11]]) {
    test(`${scenario}: a run that is right in every way passes every check`, () => {
        const r = run(scenario);
        assert.deepStrictEqual(failures(r, scenario), []);
        assert.strictEqual(gui.judge(r.dir, scenario, GOLDENS).length, count, 'the number of checks');
    });
    if (scenario === 'E39') test('E39: the row Stop cut in the middle is counted, and is no fault', () => {
        const r = run(scenario);
        r.edit('stopped.jtl', ROWS[399] + '\n', '1700000000399,0,Row,200,OK,Replay 1-1,text,true\n');
        assert.deepStrictEqual(failures(r, scenario), []);
    });
    test(`${scenario}: a run that saw nothing and left nothing does not pass`, () => {
        const dir = path.join(root, 'empty-' + scenario);
        fs.mkdirSync(dir);
        const checks = gui.judge(dir, scenario, GOLDENS);
        assert.ok(checks.length >= count - 1 && checks.filter((c) => c.ok).length === 0, checks.filter((c) => c.ok).map((c) => c.id).join('; '));
    });
}

// The panel's line when the file was saved on another day than the run
const EARLIER_DAY = (line) => line.replace('saved 22:06', 'saved 2026-12-20 22:06').replace('(22:45)', '(2026-12-23 22:45)');
for (const [language, saved] of [['de', '2026-12-20 22:06'], ['th', '2569-12-20 22:06'], ['ar', '٢٠٢٦-١٢-٢٠ ٢٢:٠٦']]) {
    test(`E41, ${language}: a server data file saved on an earlier day than the run passes`, () => {
        const r = run('E41');
        r.put('language', language);
        r.see(() => {
            const p = r.step('panel', 'after the run');
            p['line under Server data'] = EARLIER_DAY(p['line under Server data']);
            for (const s of [r.step('dialog', 'rebuilt'), r.step('clipboard', 'copied')]) s.text = DIALOG.replace(/\(saved [^,]*,/, `(saved ${saved},`);
        });
        assert.ok(r.step('dialog', 'rebuilt').text.includes(saved));
        assert.deepStrictEqual(failures(r, 'E41'), []);
    });
}

/* scenario, the fault, how it is planted, the check that must see it */
const FAULTS = [
    ['E38', 'a step that could not be done', (r) => r.see((s) => [...s.slice(0, -1), { step: 'type', error: 'waited 20 s' }, { step: 'end', code: '3' }]), /every step was done/],
    ['E38', 'a run that ended early', (r) => r.see((s) => s.slice(0, -1)), /every step was done/],
    ['E38', 'a field shown but not saved', (r) => r.edit('plan.jmx', 'name="WebInsightReport.annotationsFile">/goldens/gate-server.client.json', 'name="WebInsightReport.annotationsFile">'), /typed Annotations File/],
    ['E38', 'a character lost on the way to the plan', (r) => r.edit('plan.jmx', '1.5% (A+B)', '1.5% (AB)'), /typed Report Title/],
    ['E38', 'the tick not saved', (r) => r.edit('plan.jmx', `${gui.JUNIT}">true`, `${gui.JUNIT}">false`), /ticked Generate JUnit XML/],
    ['E38', 'a sample more in the second run', (r) => r.put('second-run.jtl', GOLDENS + ROWS[0] + '\n'), /second Start, overwriting/],
    ['E38', 'one number that differs in the GUI run', (r) => r.edit('first-run/gui-report.json', '"totalSamples":1200', '"totalSamples":1201'), /GUI run equals the run without the GUI, \.json/],
    ['E38', 'no JUnit file', (r) => r.drop('first-run/gui-report.xml'), /GUI run equals the run without the GUI, \.xml/],
    ['E38', 'two runs added up in the second report', (r) => r.edit('second-run/gui-report.json', '"totalSamples":1200', '"totalSamples":2400'), /second Start in the same window equals the first, \.json/],
    ['E38', 'a Rebuild that is not jmeter -g\'s', (r) => r.edit('rebuilt/gui-report.html', 'PASS', 'WARN'), /Rebuild button equals jmeter -g, \.html/],
    ['E38', 'a Rebuild that judged nothing', (r) => { for (const f of ['rebuilt', 'dash-g']) r.edit(f + '/gui-report.json', '"WARN"', '"NOT_JUDGED"'); }, /rebuild judged the server asserts/],
    ['E38', 'a run that judged server data it did not have', (r) => r.edit('second-run/gui-report.json', '"serverData"', '"serverAsserts":[],"serverData"'), /rebuild judged the server asserts/],
    ['E38', 'the known difference is gone: every Browse button in the window', (r) => r.see(() => { r.step('browse', 'listener').seen = '5'; }), /Browse buttons are in the window/],
    ['E38', 'four of five Browse buttons in the window', (r) => r.see(() => { r.step('browse', 'listener').seen = '4'; }), /Browse buttons are in the window/],
    ['E38', 'no word on the missing results file', (r) => r.see(() => { r.step('panel', 'typed')['line under Server data'] = 'Resolves to /goldens/server-metrics.csv · found, 4 KB'; }), /lines under Server data before a run/],
    ['E38', 'a Rebuild button that stays off', (r) => r.see(() => { r.step('panel', 'after the run')['button ' + gui.REBUILD] = 'off'; }), /Rebuild is on after a run/],
    ['E38', 'a dialog with no verdict', (r) => r.see(() => { for (const s of ['dialog', 'clipboard']) (r.step(s, 'rebuilt') || r.step(s, 'copied')).text = DIALOG.replace('Verdict', ''); }), /the rebuild's dialog/],
    ['E38', 'a Copy that copied nothing', (r) => r.see(() => { r.step('clipboard', 'copied').text = ''; }), /clipboard/],
    ['E38', 'an Open report that is off without a reason', (r) => r.see(() => { r.step('dialog', 'rebuilt').buttons = 'Open report off\nClose on\n'; }), /Open report is off/],
    ['E39', 'a sample lost at the Stop', (r) => r.edit('stopped/gui-report.json', '"totalSamples":400', '"totalSamples":399'), /report counts them all/],
    ['E39', 'a sample the results file missed', (r) => r.edit('stopped.jtl', ROWS[200] + '\n', ''), /none missing/],
    ['E39', 'errors the report did not count', (r) => r.edit('stopped/gui-report.json', '"totalErrors":4', '"totalErrors":3'), /and the same errors/],
    ['E39', 'an Aggregate Report that counted more', (r) => r.see(() => { r.step('table', 'stopped').text = r.step('table', 'stopped').text.replace('TOTAL\t400', 'TOTAL\t401'); }), /Aggregate Report counted the same/],
    ['E39', 'a Stop that came after the end', (r) => r.put('stopped.jtl', GOLDENS), /Stop came in the middle/],
    ['E39', 'a Rebuild offered while the test runs', (r) => r.see(() => { r.step('panel', 'running')['button ' + gui.REBUILD] = 'on'; }), /Rebuild is off while/],
    ['E40', 'an expression replaced by its value', (r) => r.edit('plan.jmx', '${__P(filename,/results/results.jtl)}', '/results/results.jtl'), /expression in Results file/],
    ['E40', 'an expression in the check box replaced by its value', (r) => r.edit('plan.jmx', `${gui.JUNIT}">false`, `${gui.JUNIT}">true`), /expression in Generate JUnit XML/],
    ['E40', 'the known difference in the check box is gone', (r) => r.edit('plan.jmx', `${gui.JUNIT}">false`, `${gui.JUNIT}">\${__P(junit,true)}`), /expression in Generate JUnit XML/],
    ['E40', 'a plan that was never saved', (r) => r.put('plan.jmx', fs.readFileSync(path.join(r.dir, 'plan-before.jmx'), 'utf8')), /the plan was saved/],
    ['E41', 'a decimal comma in the GUI run', (r) => r.edit('first-run/gui-report.html', 'yyyy', '1,5y'), /equals the English run/],
    ['E41', 'a size in another alphabet\'s digits', (r) => r.see(() => { r.step('panel', 'after the run')['line under Server data'] = r.step('panel', 'after the run')['line under Server data'].replace('4 KB', '\u0e54 KB'); }), /line under Server data/],
    ['E41', 'a date beside one of the two times only', (r) => r.see(() => { const p = r.step('panel', 'after the run'); p['line under Server data'] = p['line under Server data'].replace('saved ', 'saved 2026-12-20 '); }), /line under Server data/],
    ['E41', 'a file of an earlier day said to be after the run', (r) => r.see(() => { const p = r.step('panel', 'after the run'); p['line under Server data'] = EARLIER_DAY(p['line under Server data']).replace('before', 'after'); }), /line under Server data/],
    ['E41', 'Arabic: the known difference is gone', (r) => r.put('language', 'ar'), /saved time in the dialog/],
    ['E41', 'a Browse button outside the window with the files set', (r) => r.see(() => { r.step('browse', 'listener').seen = '0'; }), /plan whose files are set/],
    ['E41', 'Thai: the known difference is gone', (r) => r.put('language', 'th'), /saved time in the dialog/],
    ['E41', 'a Buddhist year in the dialog', (r) => r.see(() => { for (const s of [r.step('dialog', 'rebuilt'), r.step('clipboard', 'copied')]) s.text = DIALOG.replace('2026-12-23', '2569-12-23'); }), /saved time in the dialog/],
];
for (const [scenario, what, plant, seenBy] of FAULTS) {
    test(`${scenario}, planted: ${what}`, () => {
        const r = run(scenario);
        plant(r);
        const f = failures(r, scenario);
        assert.ok(f.some((x) => seenBy.test(x)), 'not seen by its check; failing: ' + (f.join('; ') || 'nothing'));
    });
}

let failed = 0;
for (const t of tests) {
  try {
    t.fn();
    console.log('  ok   ' + t.name);
  } catch (e) {
    failed++;
    console.log('  FAIL ' + t.name);
    console.log('       ' + (e && e.message ? e.message.slice(0, 900) : e));
  }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
