/**
 * scripts/list-scenarios.sh lists every scenario each runner records (F-346).
 *
 * CLAUDE.md calls its list the answer, so a row it drops is a scenario nobody knows runs. It once kept one row an id
 * across all runners, so where two runners use one id for two scenarios (the family runners' C01-C08 and E01-E07) one of
 * them was gone; it read ids of two digits only, so K1 and K2 were in no list at all; and it read a call only at the start
 * of its line, so E16 and E17 left the list the day their runner took "wanted E16 && ..." in front. It runs here over small
 * runners of its own, with those shapes, and over the project's. There a second reader, looser than the lister, looks for
 * every call that records: one the lister cannot read (its id or its name in a variable) fails the test with its line.
 *
 * Needs bash, as every runner does; no DOM, no browser, no JMeter.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { spawnSync } = require('child_process');

const ROOT = path.resolve(__dirname, '../..');
const LISTER = 'scripts/list-scenarios.sh';

/** Windows has a bash of its own in System32 that starts Linux; the runners' is the one of Git, on the rest of the PATH. */
const env = Object.assign({}, process.env);
if (process.platform === 'win32') {
    const key = Object.keys(env).find((k) => k.toUpperCase() === 'PATH');
    env[key] = env[key].split(';').filter((d) => !/\\(system32|windowsapps)\\?$/i.test(d)).join(';');
}

/** The lister's output in one mode, run in a tree (a relative path: bash reads it on every computer). */
function list(tree, mode) {
    const r = spawnSync('bash', [LISTER, mode], { cwd: tree, env, encoding: 'utf8' });
    assert.ok(!r.error, 'bash did not start: ' + (r.error && r.error.message));
    assert.strictEqual(r.status, 0, mode + ' exited ' + r.status + ': ' + r.stderr);
    return r.stdout.replace(/\r/g, '');
}
const csvRows = (tree) => list(tree, '--csv').trim().split('\n').slice(1);

const RUNNERS = {
    'run-config.sh': [
        'record C01 "Default output directory" PASS',
        'record "C02" "Custom filename" PASS',
        'settings_stage C17b "The same, by a file" x'],
    'run-family.sh': [
        '# record C03 "in a comment" PASS',
        '    record C01 "Exporter into a clean -o" PASS',
        '    record C02 "Exporter skips an existing report" PASS',
        '    record C02 "Exporter overwrites a foreign report" PASS',
        'echo C04 "is printed, not recorded"',
        'run_case T01 "$BLANK_JMX"'],
    'run-fixtures.sh': [
        'run_test E10 "Asserts that pass" plan.jmx',
        'k6_fixture K1 "A k6 run\'s report"',
        'k6_fixture K2 "A k6 run\'s report: thresholds"',
        'wanted E16 && run_docker_test E16 "In a container" plan.jmx \\',
        '# wanted E17 && run_docker_test E17 "in a comment" plan.jmx',
        "run_test 'E18' 'In single quotes, \\ and $ as they stand' plan.jmx",
        'run_test E19 \\',
        '    "On the next line" plan.jmx',
        'run_test E20 "The \\"quoted\\" word" plan.jmx',
        'run_test AB1 "An id of two letters" plan.jmx'],
};

/** Runs fn over a tree that holds the lister and the runners above. */
function withTree(fn) {
    const tree = fs.mkdtempSync(path.join(os.tmpdir(), 'list-scenarios-'));
    try {
        fs.mkdirSync(path.join(tree, 'scripts'));
        fs.mkdirSync(path.join(tree, 'test-plans', 'scripts'), { recursive: true });
        fs.copyFileSync(path.join(ROOT, LISTER), path.join(tree, LISTER));
        for (const [name, lines] of Object.entries(RUNNERS)) fs.writeFileSync(path.join(tree, 'test-plans/scripts', name), lines.join('\n') + '\n');
        fn(tree);
    } finally {
        fs.rmSync(tree, { recursive: true, force: true });
    }
}

const ID = /^[A-Z]+\d+[a-z]?$/;
/**
 * The ids a runner records, and the calls whose id nobody can tell by reading. Looser than the lister: a call may stand
 * anywhere on its line, and a loop over ids counts as a call for each. A helper that records is one whose body calls
 * record, or another that does, with an id it was handed.
 */
function recordedIn(text) {
    const lines = [];
    let joined = '', from = 0;
    text.split('\n').forEach((l, i) => {
        const comment = /^\s*#/.test(l);
        if (comment && !joined) return;
        if (!joined) from = i + 1;
        if (!comment) joined += l.replace(/\\$/, '');
        if (!comment && /\\$/.test(l)) return;
        lines.push({ text: joined, at: from, in: '' });
        joined = '';
    });
    const bodies = {};
    let within = '';
    for (const l of lines) {
        const opens = l.text.match(/^([A-Za-z_][\w-]*)\(\)\s*\{/);
        if (opens) within = opens[1];
        l.in = within;
        if (within) bodies[within] = (bodies[within] || '') + l.text + '\n';
        if (within && (/^\}/.test(l.text) || (opens && /\}\s*$/.test(l.text)))) within = '';
    }
    const calls = (names) => new RegExp('(?:^|[\\s;&|(!{])(?:' + names.join('|') + ')\\s+(?:"([^"]*)"|\'([^\']*)\'|([^\\s"\']+))', 'g');
    const recording = ['record'];
    for (let before = 0; before !== recording.length;) {
        before = recording.length;
        for (const [name, body] of Object.entries(bodies)) {
            if (!recording.includes(name) && [...body.matchAll(calls(recording))].some((m) => /^\$/.test(m[1] || m[3] || ''))) recording.push(name);
        }
    }
    const ids = new Set(), unreadable = [];
    for (const l of lines) {
        if (/^\s*(echo|printf)\b/.test(l.text)) continue;
        // A word, an id and a name in quotes, whatever the word runs
        for (const m of l.text.matchAll(/(?:^|[\s;&|(!{])[A-Za-z_][\w-]*\s+["']?([A-Z]+\d+[a-z]?)["']?\s+(?:"[^"$]|'[^'])/g)) ids.add(m[1]);
        for (const m of l.text.matchAll(calls(recording))) {
            const first = m[1] || m[2] || m[3] || '', variable = first.match(/^\$\{?(\w+)\}?$/);
            if (ID.test(first)) { ids.add(first); continue; }
            if (!variable || l.in) continue; // no id at all (a word in a text), or a helper's own parameter
            const loop = [...text.matchAll(new RegExp('\\bfor ' + variable[1] + ' in ([^;\\n]*)', 'g'))].flatMap((x) => x[1].split(/\s+/)).filter((w) => ID.test(w));
            if (loop.length) loop.forEach((id) => ids.add(id)); else unreadable.push(l.at + ': ' + l.text.trim());
        }
    }
    return { ids: [...ids].sort(), unreadable };
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('an id two runners use is a scenario of each, an id of one digit is read, and one recorded twice in a runner is one', () => {
    withTree((tree) => {
        assert.deepStrictEqual(csvRows(tree), [
            '"AB1","run-fixtures.sh","An id of two letters"',
            '"C01","run-config.sh","Default output directory"',
            '"C01","run-family.sh","Exporter into a clean -o"',
            '"C02","run-config.sh","Custom filename"',
            '"C02","run-family.sh","Exporter skips an existing report"',
            '"C17b","run-config.sh","The same, by a file"',
            '"E10","run-fixtures.sh","Asserts that pass"',
            '"E16","run-fixtures.sh","In a container"',
            '"E18","run-fixtures.sh","In single quotes, \\ and $ as they stand"',
            '"E19","run-fixtures.sh","On the next line"',
            '"E20","run-fixtures.sh","The ""quoted"" word"',
            '"K1","run-fixtures.sh","A k6 run\'s report"',
            '"K2","run-fixtures.sh","A k6 run\'s report: thresholds"',
        ]);
        assert.strictEqual(list(tree, '--count').trim(), '13');
    });
});

test('for reading, each runner stands once with all its scenarios under it', () => {
    withTree((tree) => {
        const lines = list(tree, '--text').split('\n').filter((l) => l.trim());
        assert.deepStrictEqual(lines.slice(0, 16).map((l) => l.trim().split(/\s+/)[0]),
            ['run-config.sh', 'C01', 'C02', 'C17b', 'run-family.sh', 'C01', 'C02', 'run-fixtures.sh', 'AB1', 'E10', 'E16', 'E18', 'E19', 'E20', 'K1', 'K2']);
        assert.strictEqual(lines[16].trim(), '13 scenarios across 3 runners');
    });
});

test('a call the lister cannot read is found, whatever way it is written', () => {
    const helper = 'my-case() {\n    record "$1" "$2" PASS\n}\nouter() {\n    my-case "$1" "$2"\n}\n';
    const forms = {
        'wanted X1 || record X1 "after or" PASS': ['X1'], 'if [ -f x ]; then record X2 "in an if" PASS; fi': ['X2'], 'if ! outer X3 "of a condition"; then exit 1; fi': ['X3'],
        '( record X4 "in a subshell" PASS )': ['X4'], 'my-case X5 "of a helper with a dash"': ['X5'], 'A=1 record X6 "behind a variable" PASS': ['X6'],
        'record X7 "$NAME" PASS': ['X7'], 'outer X8 $NAME': ['X8'], 'for i in X9 X10; do record "$i" "one of a loop" PASS; done': ['X10', 'X9'], 'record \\\n    X11 \\\n    "$NAME" PASS': ['X11'],
    };
    for (const [form, ids] of Object.entries(forms)) assert.deepStrictEqual(recordedIn(helper + form + '\n'), { ids, unreadable: [] }, form);
    assert.deepStrictEqual(recordedIn(helper + 'record "$WHICH" "a name" PASS\n').unreadable, ['7: record "$WHICH" "a name" PASS']);
    assert.deepStrictEqual(recordedIn(helper + '# record X1 "in a comment" PASS\necho "record X2 \'printed\'"\n'), { ids: [], unreadable: [] });
});

test('the project\'s own list: every fixture of run-all-tests.sh, and every id a runner writes before a name', () => {
    const rows = csvRows(ROOT).map((l) => l.split('","').map((c) => c.replace(/^"|"$/g, '')));
    const of = (runner) => rows.filter((r) => r[1] === runner).map((r) => r[0]);
    const common = fs.readFileSync(path.join(ROOT, 'scripts/lib/common.sh'), 'utf8');
    // The CMP fixtures have a script of their own, which is no runner
    const fixtures = common.match(/^FIXTURE_IDS="([^"]+)"/m)[1].split(' ').filter((id) => !/^CMP/.test(id));
    assert.ok(fixtures.length > 15 && fixtures.includes('K1'), 'FIXTURE_IDS read as ' + fixtures.join(' '));
    assert.deepStrictEqual(fixtures.filter((id) => !of('run-all-tests.sh').includes(id)), []);

    const dir = path.join(ROOT, 'test-plans/scripts');
    const runners = fs.readdirSync(dir).filter((f) => /^run-.*\.sh$/.test(f));
    let written = 0;
    for (const f of runners) {
        const read = recordedIn(fs.readFileSync(path.join(dir, f), 'utf8'));
        written += read.ids.length;
        assert.deepStrictEqual(of(f).sort(), read.ids, f + ': the list, and what the runner records. Write an id and its name out, in quotes, at the start of the call');
        // run-release.sh records the runners it starts by their own names, which are no scenarios
        if (f !== 'run-release.sh') assert.deepStrictEqual(read.unreadable, [], f + ': calls that record an id nobody can read');
    }
    assert.ok(written > 200, 'ids read from ' + runners.length + ' runners: ' + written);
});

let failed = 0;
for (const t of tests) {
    try { t.fn(); console.log('  ok   ' + t.name); } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name + '\n       ' + String(e.message).split('\n').slice(0, 30).join('\n       '));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
