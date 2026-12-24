'use strict';
/*
 * The GUI scenarios of run-docker-tests.sh (E38 to E41, M-WIR-COMPATIBILITY-01): writes what each one opens, types and
 * clicks (steps.txt, for GuiDriver.java) and judges what it saw (seen.jsonl) and the files the runs left.
 *
 *   E38  the panel's fields typed and saved, Start, a second Start, the Rebuild button and its dialog. The same saved
 *        plan run without the GUI, and `jmeter -g` over the same results file, are what the GUI's files must equal
 *   E39  Stop in the middle: the report against the results file and JMeter's own Aggregate Report table
 *   E40  a plan whose fields are expressions, opened and saved with nothing changed: every field as it was
 *   E41  JMeter in German, Thai and Egyptian Arabic: the same files, and a dialog that can be read
 *
 *   node gui-run.js prepare <dir> <scenario>    dir is /results in the container, test-plans/goldens is /goldens
 *   node gui-run.js judge <dir> <scenario>      one line a check, checks.jsonl beside; exit 1 on any failure
 *
 * js-unit/gui-run.test.js judges a right run and then one planted fault a check. A known difference names its candidate
 * and fails the day it is gone (the rule of settings-cases.js).
 *
 * made with love for performance testing
 */
const fs = require('fs');
const path = require('path');
const { plan } = require('./replay-plan.js');

const T = 'WebInsightReport.';
const FIELDS = {   // label on the panel -> [property in the plan, what E38 types]
    'Report Title:': [T + 'reportTitle', 'GUI replay 1.5% (A+B) & "C"'],
    'Report Filename:': [T + 'reportFilename', 'gui-report.html'],
    'Output Directory:': [T + 'outputDirectory', '/results/report'],
    'Annotations File:': [T + 'annotationsFile', '/goldens/gate-server.client.json'],
    'Server Asserts File:': [T + 'serverAssertsFile', '/goldens/gate-server.server.json'],
    'Results file (JTL):': ['filename', '/results/results.jtl'],
    'Server data (CSV):': [T + 'serverDataFile', '/goldens/server-metrics.csv'],
};
const JUNIT = T + 'generateJunitXml';
const LISTENER = 'Web Insight Report', AGGREGATE = 'Aggregate Report', REBUILD = 'Rebuild report with server data';
const typed = () => Object.fromEntries(Object.values(FIELDS));
const EXPRESSIONS = Object.assign(Object.fromEntries(Object.values(FIELDS).map(([p, v]) => [p, '${__P(' + p.replace(/.*\./, '') + ',' + v.replace(/[,"&]/g, '') + ')}'])),
    { [JUNIT]: '${__P(junit,true)}' });

const rebuildSteps = [['button', REBUILD], ['dialog', 'rebuilt'], ['button', 'Copy'], ['clipboard', 'copied'], ['button', 'Close'], ['copy', 'report', 'rebuilt']];
const STEPS = {
    E38: [['open-element', AGGREGATE], ['browse', 'aggregate'], ['open-element', LISTENER], ['panel', 'opened'], ['browse', 'listener'],
        ...Object.entries(FIELDS).map(([label, [, v]]) => ['type', label, v]), ['tick', 'Generate JUnit XML'],
        ['wait-text', 'found,', '15'], ['panel', 'typed'], ['screenshot', 'panel'], ['press', 'save'],
        ['press', 'start'], ['wait-end', '120'], ['copy', 'report', 'first-run'], ['copy', 'results.jtl', 'first-run.jtl'],
        ['press', 'start'], ['answer', 'Overwrite'], ['wait-end', '120'], ['copy', 'report', 'second-run'], ['copy', 'results.jtl', 'second-run.jtl'],
        ['wait-on', REBUILD, '5'], ['panel', 'after the run'], ...rebuildSteps, ['panel', 'after the rebuild']],
    E39: [['open-element', AGGREGATE], ['press', 'start'], ['wait-rows', '300'], ['open-element', LISTENER], ['panel', 'running'], ['press', 'stop'],
        ['wait-end', '60'], ['copy', 'report', 'stopped'], ['copy', 'results.jtl', 'stopped.jtl'], ['open-element', AGGREGATE], ['table', 'stopped'],
        ['open-element', LISTENER], ['wait-on', REBUILD, '5'], ['panel', 'stopped'], ...rebuildSteps],
    E40: [['open-element', LISTENER], ['panel', 'opened'], ['open-element', 'Replay'], ['press', 'save'], ['screenshot', 'saved'], ['open-element', LISTENER], ['panel', 'reopened']],
    E41: [['open-element', LISTENER], ['browse', 'listener'], ['press', 'start'], ['wait-end', '120'], ['copy', 'report', 'first-run'], ['copy', 'results.jtl', 'first-run.jtl'], ['wait-on', REBUILD, '5'], ['panel', 'after the run'], ...rebuildSteps],
};

function prepare(dir, scenario) {
    fs.mkdirSync(dir, { recursive: true });
    const fields = scenario === 'E38' ? {} : scenario === 'E40' ? EXPRESSIONS : typed();
    fs.writeFileSync(path.join(dir, 'plan.jmx'), plan(fields));
    fs.copyFileSync(path.join(dir, 'plan.jmx'), path.join(dir, 'plan-before.jmx'));
    // What `jmeter -g` is given to build the report the Rebuild button builds
    const g = typed();
    const properties = { title: g[T + 'reportTitle'], filename: g[T + 'reportFilename'], annotations: g[T + 'annotationsFile'],
        serverasserts: g[T + 'serverAssertsFile'], servermetrics: g[T + 'serverDataFile'], junit: scenario === 'E38' };
    fs.writeFileSync(path.join(dir, 'dash-g.properties'), Object.entries(properties).map(([k, v]) => 'webinsight.report.' + k + '=' + v).join('\n') + '\n');
    fs.writeFileSync(path.join(dir, 'steps.txt'), STEPS[scenario].map((s) => s.join('\t')).join('\n') + '\n');
}

// -------------------------------------------------------------------------------------------------- reading
const read = (dir, f) => { try { return fs.readFileSync(path.join(dir, f), 'utf8'); } catch (e) { return null; } };
const unxml = (s) => s.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&#x?[0-9a-f]+;/gi, (m) =>
    String.fromCodePoint(m[2] === 'x' ? parseInt(m.slice(3), 16) : parseInt(m.slice(2), 10))).replace(/&amp;/g, '&');
/** The listener's own properties in a plan: name -> value. */
function listenerProperties(jmx) {
    const block = /<com\.jmeterwebinsightreport\.report\.listener\.WebInsightReportListener [\s\S]*?<\/com\.jmeterwebinsightreport\.report\.listener\.WebInsightReportListener>/.exec(jmx || '');
    const out = {};
    if (!block) return out;
    const text = block[0].replace(/<objProp>[\s\S]*?<\/objProp>/g, '');
    for (const m of text.matchAll(/<(\w+Prop) name="([^"]*)"(?:\/>|>([^<]*)<\/\1>)/g)) out[m[2]] = unxml(m[3] || '');
    return out;
}
/** A built file without the moment it was built. The folder is the same in every run here. */
const timeless = (t) => t && t.replace(/("generatedAt"\s*:\s*")[^"]*"/g, '$1<built>"').replace(/(data-generated-at=")[^"]*"/g, '$1<built>"')
    .replace(/(id="reportGeneratedAt"[^>]*>)[^<]*</g, '$1<built><');
function difference(a, b) {
    if (a === null || b === null) return (a === null ? 'the first' : 'the second') + ' was not written';
    let i = 0;
    while (i < a.length && i < b.length && a[i] === b[i]) i++;
    return 'at character ' + i + ': ' + JSON.stringify(a.slice(Math.max(0, i - 40), i + 50)) + ' against ' + JSON.stringify(b.slice(Math.max(0, i - 40), i + 50));
}
const jtlRows = (t) => (t || '').split(/\r?\n/).slice(1).filter(Boolean).map((r) => r.split(','));

// -------------------------------------------------------------------------------------------------- judging
function judge(dir, scenario, goldens) {
    const checks = [];
    const add = (id, ok, expected, actual, known) => checks.push(Object.assign({ id: scenario + ' ' + id, ok: !!ok, expected: String(expected), actual: String(actual) }, known ? { known } : {}));
    /** A difference a candidate describes: KNOWN while it is exactly as described, FAIL when it is gone (take the
     *  candidate's name out here) or is another one. */
    const known = (id, candidate, right, asDescribed, expected, actual) =>
        add(id, !right && asDescribed, right ? candidate + ' to be there still; it is gone, so make this a plain check' : expected, actual, candidate);
    const seen = (read(dir, 'seen.jsonl') || '').split('\n').filter(Boolean).map((l) => JSON.parse(l));
    const one = (step, name) => seen.find((s) => s.step === step && s.name === name) || {};
    const errors = seen.filter((s) => s.error);
    add('every step was done', !errors.length && (seen[seen.length - 1] || {}).code === '0' && seen.length > 3,
        'exit code 0, no error', errors.length ? errors.map((e) => e.step + ': ' + e.error).join('; ') : 'the last line is ' + JSON.stringify(seen[seen.length - 1] || null));
    const same = (id, a, b) => {
        const x = timeless(read(dir, a)), y = timeless(read(dir, b));
        add(id, x !== null && x.length > 100 && x === y, 'the same as ' + b, x === y && x !== null ? 'the same ' + x.length + ' characters' : difference(x, y));
    };
    const kindsHere = scenario === 'E38' ? ['json', 'xml', 'html'] : ['json', 'html'];   // JUnit is ticked in E38
    const artifacts = (id, a, b, kinds = kindsHere) => { for (const k of kinds) same(id + ', .' + k, a + '/gui-report.' + k, b + '/gui-report.' + k); };
    const rows = (id, a, b) => add(id, read(dir, a) !== null && read(dir, a) === b, 'the ' + jtlRows(b).length + ' rows of the replayed file', jtlRows(read(dir, a)).length + ' rows' + (read(dir, a) === b ? '' : ', not the same'));
    const j = (f) => { try { return JSON.parse(read(dir, f)) || {}; } catch (e) { return {}; } };

    const dialog = (language) => {
        const d = one('dialog', 'rebuilt'), text = d.text || '';
        add('the rebuild\'s dialog', d.title === 'Report rebuilt' && /Verdict/.test(text) && /wir-collect: /.test(text) && /\/results\/report\/gui-report\.html/.test(text),
            'title "Report rebuilt", the verdict, the collector\'s lines and the report\'s path (FEATURES, "GUI Configuration")', d.title + ': ' + text.slice(0, 200).replace(/\n/g, ' | '));
        add('Copy put the dialog\'s text on the clipboard', text && one('clipboard', 'copied').text === text, text.length + ' characters', (one('clipboard', 'copied').text || '').length + ' characters');
        add('Open report is off, and says why, where no browser can be opened', /^Open report off \[This desktop cannot open a browser/m.test(d.buttons || '') && /^Close on/m.test(d.buttons || ''), 'Open report off [This desktop cannot open a browser ...]', (d.buttons || '').replace(/\n/g, ' | '));
        const saved = (/\(saved ([^,]*), /.exec(text) || [])[1];
        const right = /^20\d\d-\d\d-\d\d \d\d:\d\d$/.test(saved || '');
        // C-9017: the date in the language's own calendar (Thai) or digits (Arabic)
        const wrong = { th: /^25\d\d-\d\d-\d\d \d\d:\d\d$/, ar: /^٢٠[٠-٩]{2}-[٠-٩]{2}-[٠-٩]{2} [٠-٩]{2}:[٠-٩]{2}$/ }[language];
        if (wrong) known('the saved time in the dialog', 'C-9017', right, wrong.test(saved || ''), '20yy-MM-dd HH:mm', saved);
        else add('the saved time in the dialog', right, '20yy-MM-dd HH:mm', saved);
        return d;
    };

    if (scenario === 'E38') {
        const opened = one('panel', 'opened'), shown = one('panel', 'typed'), saved = listenerProperties(read(dir, 'plan.jmx'));
        add('a new listener\'s panel', opened['Report Title:'] === 'JMeter Web Insight Report' && Object.keys(FIELDS).slice(1).every((l) => opened[l] === '') && opened['Generate JUnit XML'] === 'not ticked',
            'the default title, the other fields empty, JUnit not ticked', JSON.stringify(opened));
        for (const [label, [property, text]] of Object.entries(FIELDS)) {
            add('typed ' + label, shown[label] === text && saved[property] === text, text, 'the field ' + shown[label] + ', the saved plan ' + saved[property]);
        }
        add('ticked Generate JUnit XML', shown['Generate JUnit XML'] === 'ticked' && saved[JUNIT] === 'true', 'ticked, true', shown['Generate JUnit XML'] + ', ' + saved[JUNIT]);
        const lines = (p) => (p['line under Server data'] || '').replace(/<\/?html>/g, '').split('<br>');
        add('the lines under Server data before a run', /^Resolves to \/goldens\/server-metrics\.csv · found, [\d.]+ (bytes|KB|MB)$/.test(lines(shown)[0]) && /^The results file \/results\/results\.jtl does not exist - .*so run the test first\.$/.test(lines(shown)[1] || ''),
            'Resolves to /goldens/server-metrics.csv · found, <size>; then that the results file does not exist yet', lines(shown).join(' | '));
        // JMeter's own listener in the same window is the measure of what fits in it
        const own = one('browse', 'aggregate'), ours = one('browse', 'listener');
        known('the Browse buttons are in the window as JMeter opens it, as the Aggregate Report\'s is', 'C-9016', own.seen === '1' && ours.buttons === '5' && ours.seen === '5', own.seen === '1' && ours.buttons === '5' && ours.seen === '0',
            'every one seen without scrolling', 'the Aggregate Report\'s: ' + own.seen + ' of ' + own.buttons + '; the Web Insight Report\'s: ' + ours.seen + ' of ' + ours.buttons + ', in ' + ours.room + ' px of a window ' + ours.window + ' px wide');
        rows('the first Start wrote every sample', 'first-run.jtl', goldens);
        artifacts('the GUI run equals the run without the GUI', 'first-run', 'without-gui');
        rows('the second Start, overwriting, wrote every sample once', 'second-run.jtl', goldens);
        artifacts('the second Start in the same window equals the first', 'second-run', 'first-run');
        add('Rebuild is on after a run', one('panel', 'after the run')['button ' + REBUILD] === 'on', 'on', one('panel', 'after the run')['button ' + REBUILD]);
        dialog('en');
        artifacts('the Rebuild button equals jmeter -g', 'rebuilt', 'dash-g');
        // A run's own report is an interim one: it names the server data it waits for and writes no verdict on it
        const interim = j('second-run/gui-report.json'), judged = (j('rebuilt/gui-report.json').serverAsserts || []).map((a) => a.status);
        add('the rebuild judged the server asserts the run could not', (interim.serverData || {}).state === 'NOT_COLLECTED' && !('serverAsserts' in interim) && ['PASS', 'WARN', 'FAIL'].every((s) => judged.includes(s)),
            'the run: NOT_COLLECTED, no server assert; the rebuild: some PASS, WARN and FAIL', 'the run: ' + (interim.serverData || {}).state + ', ' + (interim.serverAsserts || []).length + ' server asserts; the rebuild: ' + judged.join(' '));
    }
    if (scenario === 'E39') {
        const [head, ...table] = (one('table', 'stopped').text || '').split('\n').map((r) => r.split('\t')), written = jtlRows(read(dir, 'stopped.jtl'));
        const n = written.length, json = j('stopped/gui-report.json'), last = table[table.length - 1] || [];
        // Stop interrupts the sampler: its last row can be one the plan had not yet given its recorded values
        const cut = n && written[n - 1][2] === 'Row' ? 1 : 0, whole = (read(dir, 'stopped.jtl') || 'x').trimEnd().split('\n').slice(0, n + 1 - cut).join('\n') + '\n';
        add('Stop came in the middle', n >= 300 && n < 1200, '300 to 1199 rows', n);
        add('the rows are the first of the replayed file, none missing', n > 0 && goldens.startsWith(whole), 'the replayed file up to row ' + (n - cut) + (cut ? ', and the one Stop cut' : ''), 'its last row is ' + (written[n - 1] || []).slice(0, 3).join(','));
        add('the report counts them all', json.totalSamples === n, n, json.totalSamples);
        add('JMeter\'s Aggregate Report counted the same', Number(last[1]) === n && Number(last[1]) === json.totalSamples, n, last[1]);
        const failed = written.filter((r) => r[7] === 'false').length, share = parseFloat(last[head.indexOf('Error %')]);
        add('and the same errors', failed > 0 && json.totalErrors === failed && Math.round(share * n) === failed, failed, json.totalErrors + ' in the report, ' + share + ' of all in the Aggregate Report');
        const off = one('panel', 'running')['button ' + REBUILD], on = one('panel', 'stopped')['button ' + REBUILD];
        add('Rebuild is off while the test runs and on after it', off === 'off' && on === 'on', 'off, then on', off + ', then ' + on);
        dialog('en');
        artifacts('the Rebuild of a stopped run equals jmeter -g', 'rebuilt', 'dash-g');
    }
    if (scenario === 'E40') {
        const after = listenerProperties(read(dir, 'plan.jmx'));
        const opened = one('panel', 'opened');
        add('the plan was saved', read(dir, 'plan.jmx') !== read(dir, 'plan-before.jmx') && Object.keys(after).length > 0, 'JMeter wrote its own form of the plan', 'the file ' + (read(dir, 'plan.jmx') === read(dir, 'plan-before.jmx') ? 'is as it was' : 'was written'));
        for (const [label, [property]] of Object.entries(FIELDS)) {
            add('an expression in ' + label, opened[label] === EXPRESSIONS[property] && after[property] === EXPRESSIONS[property], EXPRESSIONS[property], 'shown ' + opened[label] + ', saved ' + after[property]);
        }
        known('an expression in Generate JUnit XML', 'C-9015', after[JUNIT] === EXPRESSIONS[JUNIT], after[JUNIT] === 'false', EXPRESSIONS[JUNIT], after[JUNIT]);
    }
    if (scenario === 'E41') {
        artifacts('the GUI run equals the English run without the GUI', 'first-run', 'without-gui');
        const line = (one('panel', 'after the run')['line under Server data'] || '').replace(/<\/?html>/g, '');
        // The two moments carry their dates when the days differ, and neither does on one day (RebuildRequest.time)
        const day = '20\\d\\d-\\d\\d-\\d\\d ', time = '\\d\\d:\\d\\d', times = (d) => 'saved ' + d + time + ', before this run ended \\(' + d + time + '\\)';
        add('the line under Server data', new RegExp('^Resolves to /goldens/server-metrics\\.csv · found, [\\d.]+ (bytes|KB|MB) · (' + times('') + '|' + times(day) + ") - the previous run's export\\?$").test(line),
            'the size and both times in Latin digits, both with their dates or neither, and that the file is older than the run', line);
        const files = one('browse', 'listener');
        add('the Browse buttons of a plan whose files are set are in the window as JMeter opens it', files.buttons === '5' && files.seen === '5', '5 of 5', files.seen + ' of ' + files.buttons);
        dialog(read(dir, 'language') || 'en');
        artifacts('the Rebuild button equals the English jmeter -g', 'rebuilt', 'dash-g');
    }
    return checks;
}

function main([command, dir, scenario]) {
    if (!STEPS[scenario] || (command !== 'prepare' && command !== 'judge')) { console.error('usage: gui-run.js prepare|judge <dir> <' + Object.keys(STEPS).join('|') + '>'); return 2; }
    if (command === 'prepare') { prepare(dir, scenario); return 0; }
    const checks = judge(dir, scenario, fs.readFileSync(path.join(__dirname, '..', 'goldens', 'plain.jtl'), 'utf8'));
    fs.writeFileSync(path.join(dir, 'checks.jsonl'), checks.map((c) => JSON.stringify(c)).join('\n') + '\n');
    for (const c of checks) {
        const word = !c.ok ? 'FAIL' : c.known ? 'KNOWN ' + c.known : 'PASS';
        console.log(`${word} ${c.id}` + (word === 'PASS' ? '' : `: expected ${c.expected}; got ${c.actual}`).slice(0, 700));
    }
    const failed = checks.filter((c) => !c.ok).length, known = checks.filter((c) => c.ok && c.known).length;
    console.log(`${checks.length} checks: ${checks.length - failed - known} pass, ${known} known, ${failed} fail`);
    return failed ? 1 : 0;
}
module.exports = { prepare, judge, listenerProperties, FIELDS, EXPRESSIONS, JUNIT, REBUILD, STEPS };
if (require.main === module) process.exit(main(process.argv.slice(2)));
