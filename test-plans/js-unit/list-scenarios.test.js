/**
 * scripts/list-scenarios.sh lists every scenario each runner records (F-346).
 *
 * CLAUDE.md calls its list the answer, so a row it drops is a scenario nobody knows runs. It once kept one row an id
 * across all runners, so where two runners use one id for two scenarios (the family runners' C01-C08 and E01-E07) one of
 * them was gone; it read ids of two digits only, so K1 and K2 were in no list at all; and it read a call only at the start
 * of its line, so E16 and E17 left the list the day their runner took "wanted E16 && ..." in front. It runs here over small
 * runners of its own, with those shapes, and over the project's.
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
        '# wanted E17 && run_docker_test E17 "in a comment" plan.jmx'],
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

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('an id two runners use is a scenario of each, an id of one digit is read, and one recorded twice in a runner is one', () => {
    withTree((tree) => {
        assert.deepStrictEqual(csvRows(tree), [
            '"C01","run-config.sh","Default output directory"',
            '"C01","run-family.sh","Exporter into a clean -o"',
            '"C02","run-config.sh","Custom filename"',
            '"C02","run-family.sh","Exporter skips an existing report"',
            '"C17b","run-config.sh","The same, by a file"',
            '"E10","run-fixtures.sh","Asserts that pass"',
            '"E16","run-fixtures.sh","In a container"',
            '"K1","run-fixtures.sh","A k6 run\'s report"',
            '"K2","run-fixtures.sh","A k6 run\'s report: thresholds"',
        ]);
        assert.strictEqual(list(tree, '--count').trim(), '9');
    });
});

test('for reading, each runner stands once with all its scenarios under it', () => {
    withTree((tree) => {
        const lines = list(tree, '--text').split('\n').filter((l) => l.trim());
        assert.deepStrictEqual(lines.slice(0, 12).map((l) => l.trim().split(/\s+/)[0]),
            ['run-config.sh', 'C01', 'C02', 'C17b', 'run-family.sh', 'C01', 'C02', 'run-fixtures.sh', 'E10', 'E16', 'K1', 'K2']);
        assert.strictEqual(lines[12].trim(), '9 scenarios across 3 runners');
    });
});

test('the project\'s own list: every fixture of run-all-tests.sh, and every id a runner writes before a name', () => {
    const rows = csvRows(ROOT).map((l) => l.split('","').map((c) => c.replace(/^"|"$/g, '')));
    const of = (runner) => rows.filter((r) => r[1] === runner).map((r) => r[0]);
    const common = fs.readFileSync(path.join(ROOT, 'scripts/lib/common.sh'), 'utf8');
    // The CMP fixtures have a script of their own, which is no runner
    const fixtures = common.match(/^FIXTURE_IDS="([^"]+)"/m)[1].split(' ').filter((id) => !/^CMP/.test(id));
    assert.ok(fixtures.length > 15 && fixtures.includes('K1'), 'FIXTURE_IDS read as ' + fixtures.join(' '));
    assert.deepStrictEqual(fixtures.filter((id) => !of('run-all-tests.sh').includes(id)), []);

    // Read more loosely than the lister reads: an id and a name in quotes anywhere on a line that runs something
    const dir = path.join(ROOT, 'test-plans/scripts');
    const runners = fs.readdirSync(dir).filter((f) => /^run-.*\.sh$/.test(f));
    let written = 0;
    for (const f of runners) {
        const ids = new Set();
        for (const line of fs.readFileSync(path.join(dir, f), 'utf8').split('\n')) {
            if (/^\s*(#|echo\b|printf\b)/.test(line)) continue;
            for (const m of line.matchAll(/(?:^|\s)"?([A-Z]\d+[a-z]?)"?\s+"[^"$]/g)) ids.add(m[1]);
        }
        written += ids.size;
        assert.deepStrictEqual(of(f).sort(), [...ids].sort(), f);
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
