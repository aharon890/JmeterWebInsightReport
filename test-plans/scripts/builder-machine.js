'use strict';
/*
 * The machine that builds the report: its language, its time zone and a daylight-saving change
 * (run-config-tests.sh's C52 and C53, M-WIR-COMPATIBILITY-01). The rule is FEATURES.md, "Numbers and times: the same
 * for every reader": a JVM in another language never changes a digit, and every time is in the zone of the machine
 * that built the report.
 *
 *   C52  one run built under nine languages: a decimal comma, a narrow no-break space between thousands, a dotless i,
 *        three alphabets of digits and two calendars. Every file a report writes, the page included, must be byte for
 *        byte the one built under US English, but for the moment it was built. JMeter's launcher starts JMeter in
 *        English unless the tester says otherwise, but nothing does that for `java -jar`, so the collector,
 *        build-report and print-asserts run under each language too.
 *   C53  the same run built in seven time zones, one of them a fixed offset no browser can name, and three runs that
 *        cross a daylight-saving change (the clocks go back, go forward, and move by half an hour). The files hold
 *        the same numbers in every zone, and the times Java writes into the page are read against a hand-written
 *        table of wall-clock times, not against another program's idea of the zone. A listener run in New York and
 *        the rebuild of its samples in UTC must write the same numbers.
 *
 *   node builder-machine.js prepare <stage dir> <stage>   the inputs and cases.tsv: id, command (jmeter, client, listener,
 *                                                         build-report, collect, print-asserts), language flags, zone, input
 *   node builder-machine.js inputs <dir> <change>         one run across a change, for run-all-tests.sh's E37
 *   node builder-machine.js judge <stage dir> <stage>     reads what each case wrote; one line a check, one JSON line a
 *                                                         check in checks.jsonl; exits 1 on any failure
 *
 * Every comparison has its own proof that it can fail: the control case is built twice (it must not differ from
 * itself), and js-unit/builder-machine.test.js judges files with one planted fault each.
 *
 * made with love for performance testing
 */
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const { plan } = require('../gui/replay-plan.js');

const SECOND = 1000;
const MINUTE = 60 * SECOND;
const HOUR = 60 * MINUTE;

const LANGUAGES = {
    english: { flags: '-Duser.language=en -Duser.country=US', what: 'US English' },
    again: { flags: '-Duser.language=en -Duser.country=US', what: 'US English, a second time (the control)' },
    german: { flags: '-Duser.language=de -Duser.country=DE', what: 'German: 1234,5' },
    french: { flags: '-Duser.language=fr -Duser.country=FR', what: 'French: a narrow no-break space between thousands' },
    turkish: { flags: '-Duser.language=tr -Duser.country=TR', what: 'Turkish: i and I are two letters' },
    arabic: { flags: '-Duser.language=ar -Duser.country=EG', what: 'Egyptian Arabic: its own digits' },
    persian: { flags: '-Duser.language=fa -Duser.country=IR', what: 'Persian: its own digits' },
    marathi: { flags: '-Duser.language=mr -Duser.country=IN', what: 'Marathi: its own digits' },
    thai: { flags: '-Duser.language=th -Duser.country=TH -Duser.variant=TH', what: 'Thai: its own digits, the Buddhist year' },
    japanese: { flags: '-Duser.language=ja -Duser.country=JP -Duser.variant=JP', what: 'Japanese: the imperial year' },
};

// Never the zone of the machine the test runs on: each is given to the JVM by name.
const ZONES = {
    utc: 'UTC',
    'utc-again': 'UTC',
    newyork: 'America/New_York',
    kolkata: 'Asia/Kolkata',
    chatham: 'Pacific/Chatham',
    stjohns: 'America/St_Johns',
    offset: 'GMT+03:00',
};
/* 2023-11-14 22:13:20 UTC, the ordinary run's start, on the wall clock of each zone: worked out by hand from the
   offsets of that day (New York EST -5, Kolkata +5:30, Chatham summer time +13:45, St John's NST -3:30). */
const START = Date.parse('2023-11-14T22:13:20Z');
const OFFSET_MINUTES = { utc: 0, 'utc-again': 0, newyork: -300, kolkata: 330, chatham: 825, stjohns: -210, offset: 180 };

/* The runs across a change: 4 minutes, the change in the middle. `wall` is what a clock on the wall in that zone showed
   at each second given (from the start), by hand. */
const CHANGES = {
    'clocks-back': { zone: 'America/New_York', change: Date.parse('2026-11-01T06:00:00Z'),
        wall: { 0: '01:58:00', 119: '01:59:59', 120: '01:00:00', 121: '01:00:01', 239: '01:01:59' } },
    'clocks-forward': { zone: 'America/New_York', change: Date.parse('2026-03-08T07:00:00Z'),
        wall: { 0: '01:58:00', 119: '01:59:59', 120: '03:00:00', 121: '03:00:01', 239: '03:01:59' } },
    'half-hour-back': { zone: 'Australia/Lord_Howe', change: Date.parse('2026-04-04T15:00:00Z'),
        wall: { 0: '01:58:00', 119: '01:59:59', 120: '01:30:00', 121: '01:30:01', 239: '01:31:59' } },
};

// ------------------------------------------------------------------------------------------------- the inputs
const COLUMNS = 'timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,bytes,'
    + 'sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect';
/* Four minutes, one request of each sampler a second. Names with i and I (Turkish), times over a thousand (a thousands
   separator), one failure every 20 seconds and one exactly on each second a wall time is written for. */
const SAMPLERS = ['LIST items', 'insert ITEM', 'GET /api/invoice/{id}'];
const FAILS_AT = [0, 119, 120, 121, 239];
function rows(start, slower) {
    const out = [COLUMNS];
    for (let s = 0; s < 240; s++) {
        SAMPLERS.forEach((label, i) => {
            const elapsed = 90 + ((s * 37 + i * 211) % 400) + (s % 60 === 7 ? 12000 : 0) + slower;
            const failed = i === 0 ? FAILS_AT.indexOf(s) >= 0 : i === 1 && s % 20 === 13;
            out.push([start + s * SECOND, Math.min(elapsed, failed ? 400 : elapsed), label, failed ? 500 : 200,
                failed ? 'Internal Server Error' : 'OK', 'Thread Group 1-' + (i + 1), 'text', !failed,
                failed ? 'expected invoice INV-1234.50' : '', 12345 + s, 678, 3, 3, 'http://localhost/items', 60, 0, 3].join(','));
        });
    }
    return out.join('\n') + '\n';
}
const iso = (t) => new Date(t).toISOString();
function inputs(dir, start) {
    fs.mkdirSync(dir, { recursive: true });
    const w = (name, text) => fs.writeFileSync(path.join(dir, name), text);
    w('run.jtl', rows(start, 0));
    w('baseline.jtl', rows(start - HOUR * 24, 25));
    w('annotations.json', JSON.stringify({
        version: '1.0',
        testNotes: '## Limits\n\n1. p95 under 1,234.5 ms\n2. **INFO**: invoice INV-1234.50',
        assertions: [
            { id: 'items-p95', description: 'p95 under 1234.5', target: { sampler: 'LIST items' }, metric: 'p95', warn: { gt: 300.25 }, fail: { gt: 1234.5 } },
            { id: 'insert-errors', description: 'errors under 2.5%', target: { sampler: 'insert ITEM' }, metric: 'errorRate', fail: { gt: 2.5 } },
            { id: 'run-p95', target: { scope: 'overall' }, metric: 'p95', fail: { gt: 1.25 } },
            { id: 'run-throughput', target: { scope: 'overall' }, metric: 'throughput', fail: { lt: 0.125 } },
            { id: 'missing-sampler', target: { sampler: 'inIt' }, metric: 'mean', fail: { gt: 1 } },
        ],
        timelineMarkers: [
            { timestamp: start, label: 'INITIAL', type: 'info', description: 'the first second' },
            { timestamp: start + 119 * SECOND, label: 'before', type: 'warning', description: 'the last second before' },
            { timestamp: start + 120 * SECOND, label: 'at', type: 'incident', description: 'the change' },
        ],
    }, null, 2));
    w('server.json', JSON.stringify({
        serverMetrics: {
            components: { db: { type: 'custom', description: 'INVOICE db' }, host: { type: 'custom', description: 'host' } },
            asserts: [
                { id: 'db-size-max', component: 'db', query: 'size.INDEX', reduce: { kind: 'max' }, warn: { gt: 1234.5 }, fail: { gt: 99999.75 } },
                { id: 'db-size-mean', component: 'db', query: 'size.INDEX', reduce: { kind: 'mean' }, fail: { gt: 1234.5 } },
                { id: 'host-cpu', component: 'host', query: 'cpu', reduce: { kind: 'p95' }, fail: { gt: 0.75 } },
                { id: 'host-io', component: 'host', query: 'io', reduce: { kind: 'max' }, fail: { gt: 1 } },
            ],
        },
    }, null, 2));
    const csv = ['time,component,metric,instance,value'];
    for (let s = 0; s <= 240; s += 5) {
        csv.push([iso(start + s * SECOND), 'db', 'size.INDEX', 'ID-1', (1200 + s * 1.25).toFixed(2)].join(','));
        csv.push([iso(start + s * SECOND), 'host', 'cpu', 'ID-1', (0.5 + s / 1000).toFixed(3)].join(','));
    }
    w('server.csv', csv.join('\n') + '\n');
}

function prepare(dir, stage) {
    const cases = [];
    const add = (id, command, language, zone, input) => cases.push([id, command, language, zone, input].join('\t'));
    if (stage === 'C52') {
        inputs(path.join(dir, 'inputs', 'ordinary'), START);
        // For build-report over the committed k6 run K1: a rule each way, so the page has a PASS and a FAIL badge
        fs.writeFileSync(path.join(dir, 'inputs', 'ordinary', 'k6-annotations.json'), JSON.stringify({ version: '1.0', assertions: [
            { id: 'run-p95', target: { scope: 'overall' }, metric: 'p95', fail: { gt: 1.25 } },
            { id: 'login-p95', target: { sampler: 'Login' }, metric: 'p95', fail: { gt: 0.25 } },
            { id: 'any-p95', target: { match: '*' }, metric: 'p95', fail: { gt: 60000.5 } },
        ] }, null, 2));
        for (const [name, l] of Object.entries(LANGUAGES)) {
            for (const command of ['jmeter', 'build-report', 'collect', 'print-asserts']) {
                add(name + '-' + command, command, l.flags, 'UTC', 'ordinary');
            }
        }
    } else if (stage === 'C53') {
        const english = LANGUAGES.english.flags;
        inputs(path.join(dir, 'inputs', 'ordinary'), START);
        for (const [name, zone] of Object.entries(ZONES)) add(name, 'jmeter', english, zone, 'ordinary');
        for (const [name, c] of Object.entries(CHANGES)) {
            inputs(path.join(dir, 'inputs', name), c.change - 2 * MINUTE);
            add(name, 'jmeter', english, c.zone, name);
            add(name + '-utc', 'jmeter', english, 'UTC', name);
        }
        // One run in two zones: the listener's report made in New York, and its results file rebuilt in UTC
        fs.writeFileSync(path.join(dir, 'inputs', 'ordinary', 'replay.jmx'), plan({}, SAMPLERS.length * 240));
        add('listener-newyork', 'listener', english, ZONES.newyork, 'ordinary');
        add('rebuilt-in-utc', 'client', english, 'UTC', 'ordinary');
    } else {
        throw new Error('unknown stage ' + stage);
    }
    fs.writeFileSync(path.join(dir, 'cases.tsv'), cases.join('\n') + '\n');
}

// -------------------------------------------------------------------------------------------------- reading
/* A file's text without the moment it was built and the folder it was built in: the only two things two builds of one
   run may differ by. */
function plain(text, caseDir) {
    // The folder as each program writes it: with / or \, and either escaped once for JSON or a script
    const steps = caseDir.split(/[\\/]/);
    for (const between of ['/', '\\/', '\\\\', '\\']) text = text.split(steps.join(between)).join('<folder>');
    return text
        .replace(STAMP, 'stamped-<built>')
        .replace(/("generatedAt"\s*:\s*")[^"]*"/g, '$1<built>"')
        .replace(/("collectedAt"\s*:\s*")[^"]*"/g, '$1<collected>"')
        .replace(/("collectionId"\s*:\s*")[^"]*"/g, '$1<collected>"')   // hashes collectedAt: the invocation, not the numbers
        .replace(/(data-generated-at=")[^"]*"/g, '$1<built>"')
        .replace(/(id="reportGeneratedAt"[^>]*>)[^<]*</g, '$1<built><');
}
const STAMP = /stamped-\d{8}_\d{6}/g;
function files(caseDir) {
    const found = {};
    const walk = (d) => {
        for (const f of fs.existsSync(d) ? fs.readdirSync(d, { withFileTypes: true }) : []) {
            const p = path.join(d, f.name);
            if (f.isDirectory()) { walk(p); continue; }
            if (!/web-insight|^payload\.json$|^asserts\.json$|^stamped/.test(f.name)) continue;   // JMeter's own dashboard is not ours
            const raw = fs.readFileSync(p);
            // stamped-${timestamp}.html is another name at every build: its form is checked on its own (stampedName)
            const name = path.relative(caseDir, p).replace(/\\/g, '/').replace(STAMP, 'stamped-<built>');
            if (/^stamped.*\.html$/.test(f.name)) found.stampedAs = f.name;
            found[name] = (f.name.endsWith('.gz') ? zlib.gunzipSync(raw) : raw).toString('utf8');
        }
    };
    walk(path.join(caseDir, 'out'));
    const stampedAs = found.stampedAs;
    delete found.stampedAs;
    return { found, stampedAs };
}
function firstDifference(a, b) {
    let i = 0;
    while (i < a.length && i < b.length && a[i] === b[i]) i++;
    const cut = (t) => JSON.stringify(t.slice(Math.max(0, i - 40), i + 60));
    return 'at character ' + i + ': ' + cut(a) + ' against ' + cut(b);
}
/* The zone fields of the page's data and the wall-clock times Java writes: they follow the zone, everything else may
   not. Taken out for the comparison and held to the hand table on their own. */
function withoutTimes(html) {
    return html
        .replace(/(reportTimeZone\\?"\s*:\s*\\?")[^"\\]*(?:\\\/[^"\\]*)*/g, '$1<zone>')
        .replace(/(reportTimeZoneOffsetMinutes\\?"\s*:\s*)-?\d+/g, '$1<offset>')
        .replace(/<td>\d\d:\d\d:\d\d\.\d{3}<\/td>/g, '<td><time></td>')
        .replace(/(aria-label="Details of [^"]*, )\d\d:\d\d:\d\d\.\d{3}"/g, '$1<time>"')
        .replace(/(timeline-marker-time">)\d\d:\d\d:\d\d</g, '$1<time><');
}
const javaTimes = (html) => ({
    errors: (html.match(/<td>\d\d:\d\d:\d\d\.\d{3}<\/td>/g) || []).map((t) => t.slice(4, 12)),
    buttons: (html.match(/aria-label="Details of [^"]*, \d\d:\d\d:\d\d\.\d{3}"/g) || []).map((t) => t.slice(-13, -5)),
    markers: (html.match(/timeline-marker-time">\d\d:\d\d:\d\d</g) || []).map((t) => t.slice(-9, -1)),
});
const wallAt = (instant, offsetMinutes) => new Date(instant + offsetMinutes * MINUTE).toISOString().slice(11, 19);

// -------------------------------------------------------------------------------------------------- judging
/* Each check: { id, ok, expected, actual }. */
function compareBuilds(id, reference, other, transform = (t) => t) {
    const checks = [];
    const names = Object.keys(reference.files);
    checks.push({ id: id + ' files', ok: names.length > 0 && names.join() === Object.keys(other.files).join(),
        expected: names.join(' ') || 'at least one file', actual: Object.keys(other.files).join(' ') || 'none' });
    for (const n of names) {
        if (other.files[n] === undefined) continue;
        const a = transform(plain(reference.files[n], reference.dir));
        const b = transform(plain(other.files[n], other.dir));
        checks.push({ id: id + ' ' + n, ok: a === b, expected: 'the same ' + a.length + ' characters',
            actual: a === b ? 'the same' : firstDifference(a, b) });
    }
    return checks;
}
const LATIN = /^stamped-\d{8}_\d{6}\.html$/;
function stampedName(id, n, year) {
    return { id: id + ' ${timestamp} in the file name', ok: !!n && LATIN.test(n) && n.slice(8, 12) === year,
        expected: 'stamped-' + year + 'MMdd_HHmmss.html', actual: n || 'no such file' };
}
function expectedTimes(name) {
    if (CHANGES[name]) {
        const w = CHANGES[name].wall;
        return { first: [w[0], w[119], w[120], w[121], w[239]], markers: [w[0], w[119], w[120]] };
    }
    const at = (s) => wallAt(START + s * SECOND, OFFSET_MINUTES[name]);
    return { first: FAILS_AT.map(at), markers: [at(0), at(119), at(120)] };
}
/* The template's list is newest first or oldest first, whichever: the five seconds written by hand must each be there,
   and every time in it must be one of the run's failures on that wall clock. */
function zoneTimes(id, html, want) {
    const got = javaTimes(html);
    const missing = want.first.filter((t) => got.errors.indexOf(t) < 0);
    return [
        { id: id + ' Errors tab times', ok: got.errors.length > 0 && missing.length === 0, expected: want.first.join(' '),
            actual: missing.length ? 'missing ' + missing.join(' ') + '; got ' + got.errors.slice(0, 6).join(' ') : 'all there' },
        { id: id + ' each error\'s button names its row\'s time', ok: got.buttons.length > 0 && got.buttons.join(' ') === got.errors.join(' '),
            expected: got.errors.slice(0, 6).join(' '), actual: got.buttons.slice(0, 6).join(' ') || 'none' },
        { id: id + ' marker times', ok: got.markers.join(' ') === want.markers.join(' '), expected: want.markers.join(' '),
            actual: got.markers.join(' ') || 'none' },
    ];
}
function load(dir, id) {
    const caseDir = path.join(dir, id);
    const read = (n) => { try { return fs.readFileSync(path.join(caseDir, n), 'utf8'); } catch (e) { return null; } };
    const rc = read('rc');
    const f = files(caseDir);
    return { id, dir: caseDir, rc: rc === null ? null : Number(rc.trim()), files: f.found, stampedAs: f.stampedAs };
}
const PAGE = 'out/web-insight-report.html', JSON_FILE = 'out/web-insight-report.json';

/* A known difference: it is taken out of the comparison, so nothing hides behind it, and it is its own check, which
   FAILS the day it is gone (settings-cases.js's rule), so the case is looked at again. */
const KNOWN = {
    // On a Turkish JVM the template's name().toLowerCase() writes FAIL as "fa\u0131l", so the badge loses its red
    turkish: { candidate: 'C-9010', page: /\.html$/, wrong: /assert-badge-(fa\u0131l|\u0131nval\u0131d)/g,
        right: (t) => t.replace(/assert-badge-fa\u0131l/g, 'assert-badge-fail').replace(/assert-badge-\u0131nval\u0131d/g, 'assert-badge-invalid'),
        what: 'the FAIL badge has its class', expected: 'assert-badge-fail' },
};
/* A page without its styles and scripts, which name every badge's class whether or not a badge is there. */
function markupOf(html) {
    let out = '', at = 0;
    for (;;) {
        const [from, name] = ['style', 'script'].map((n) => [html.indexOf('<' + n, at), n]).filter(([i]) => i >= 0).sort((a, b) => a[0] - b[0])[0] || [html.length];
        out += html.slice(at, from);
        const end = name ? html.indexOf('</' + name + '>', from) : -1;
        if (end < 0) return out;
        at = end + name.length + 3;
    }
}
function knownDifference(language, r) {
    const k = KNOWN[language];
    if (!k) return [];
    const found = [];
    for (const n of Object.keys(r.files).filter((x) => k.page.test(x))) {
        const wrong = r.files[n].match(k.wrong) || [];
        if (!markupOf(r.files[n]).includes('assert-badge-')) continue;   // a page with no badge
        r.files[n] = k.right(r.files[n]);
        found.push({ id: r.id + ' ' + k.what, known: k.candidate, ok: wrong.length > 0, expected: k.expected,
            actual: wrong.length ? wrong[0] + ' in ' + wrong.length + ' places' : 'the difference is gone: take it out of KNOWN' });
    }
    return found;
}

function judge(dir, stage) {
    const checks = [];
    const year = String(new Date().getUTCFullYear());
    const exits = (r, want) => checks.push({ id: r.id + ' exit code', ok: r.rc === want, expected: String(want), actual: String(r.rc) });
    if (stage === 'C52') {
        for (const command of ['jmeter', 'build-report', 'collect', 'print-asserts']) {
            const reference = load(dir, 'english-' + command);
            exits(reference, 0);
            for (const name of Object.keys(LANGUAGES)) {
                if (name === 'english') continue;
                const r = load(dir, name + '-' + command);
                exits(r, 0);
                if (command === 'jmeter') checks.push(stampedName(r.id, r.stampedAs, year));
                checks.push(...knownDifference(name, r));
                checks.push(...compareBuilds(r.id, reference, r));
            }
        }
    } else {
        const reference = load(dir, 'utc');
        exits(reference, 0);
        for (const name of Object.keys(ZONES)) {
            const r = name === 'utc' ? reference : load(dir, name);
            if (name !== 'utc') {
                exits(r, 0);
                checks.push(...compareBuilds(name, reference, r, name === 'utc-again' ? undefined : withoutTimes));
            }
            checks.push(...zoneTimes(name, r.files[PAGE] || '', expectedTimes(name)));
        }
        for (const name of Object.keys(CHANGES)) {
            const utc = load(dir, name + '-utc'), r = load(dir, name);
            exits(utc, 0);
            exits(r, 0);
            checks.push(...compareBuilds(name, utc, r, withoutTimes));
            checks.push(...zoneTimes(name, r.files[PAGE] || '', expectedTimes(name)));
        }
        const live = load(dir, 'listener-newyork'), rebuilt = load(dir, 'rebuilt-in-utc');
        exits(live, 0);
        exits(rebuilt, 0);
        const json = (r) => Object.assign({}, r, { files: { [JSON_FILE]: r.files[JSON_FILE] || r.id + ' wrote none' } });
        checks.push(...compareBuilds('a listener run in New York and its rebuild in UTC', json(rebuilt), json(live)));
        checks.push(...zoneTimes('listener-newyork', live.files[PAGE] || '', expectedTimes('newyork')));
        checks.push(...zoneTimes('rebuilt-in-utc', rebuilt.files[PAGE] || '', expectedTimes('utc')));
    }
    return checks;
}

function main(argv) {
    const [command, dir, stage] = argv;
    if (command === 'prepare') { prepare(path.resolve(dir), stage); return 0; }
    // The inputs of one run across a change, for run-all-tests.sh's E37
    if (command === 'inputs' && CHANGES[stage]) { inputs(path.resolve(dir), CHANGES[stage].change - 2 * MINUTE); return 0; }
    if (command !== 'judge') {
        console.error('usage: builder-machine.js prepare|judge <stage dir> <C52|C53>\n       builder-machine.js inputs <dir> <' + Object.keys(CHANGES).join('|') + '>');
        return 2;
    }
    const checks = judge(path.resolve(dir), stage);
    fs.writeFileSync(path.join(dir, 'checks.jsonl'), checks.map((c) => JSON.stringify(c)).join('\n') + '\n');
    for (const c of checks) {
        const word = !c.ok ? 'FAIL' : c.known ? 'KNOWN ' + c.known : 'PASS';
        console.log(`[${stage}] ${word} ${c.id}` + (word === 'PASS' ? '' : ` expected ${c.expected}; got ${c.actual}`));
    }
    const failed = checks.filter((c) => !c.ok).length;
    const known = checks.filter((c) => c.ok && c.known).length;
    console.log(`[${stage}] ${checks.length} checks: ${checks.length - failed - known} pass, ${known} known, ${failed} fail`);
    return failed ? 1 : 0;
}
module.exports = { plain, knownDifference, compareBuilds, withoutTimes, zoneTimes, stampedName, expectedTimes, javaTimes, rows, inputs, prepare, judge, CHANGES, START };
if (require.main === module) process.exit(main(process.argv.slice(2)));
