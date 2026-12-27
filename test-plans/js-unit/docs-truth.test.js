/**
 * What the documentation names is what the plugin reads (WIR-W27, M-WIR-DOCUMENTATION-01).
 *
 *  W27-001  every `webinsight.*` property the docs name is one the plugin reads. A renamed or
 *           retired property left in a page sends a reader to a setting that does nothing, which
 *           the run says only as a WARNING among its console lines.
 *  W27-002  every property the plugin reads is named somewhere in the docs. PropertyCheck.KNOWN
 *           is the list the run itself checks names against, and a name only the code knows is a
 *           setting no reader can find.
 *  W27-003  every `jq -e '…'` the docs print is a line of test-plans/goldens/jq-gate.txt, byte
 *           for byte. That file is the one copy the goldens run (verify_jq_idioms, jq-gate.test.js);
 *           a copy retyped in a page is run by nothing.
 *  W27-004  the property tables of the README and FEATURES have a row for every property the plugin reads, and
 *           their row of the server data options names every one: "named somewhere" (W27-002) let the README
 *           leave out webinsight.report.rundata while a tutorial had it (F-323).
 *  W27-005  the marker tables of the README, FEATURES and Tutorial 11 have a row for every WEB-INSIGHT-REPORT
 *           line the plugin prints: SKIPPED was in none (F-323).
 *  W27-006  a printed command runs as printed: a jq string reads a field with \(.name), never (.name),
 *           which jq prints as it stands (F-318), and no line break is written as the characters \n
 *           before the next line's options (F-283).
 *  W27-007  every list of a command's options holds the options the command takes, all of them and no other: the
 *           usage line and the --help of wir-collect, build-report and print-asserts, and the tables and usage lines of
 *           Tutorials 16 and 17 and of spec 001's contract. Seven of them had fallen behind (F-838).
 *
 * The plugin's names are read from its sources: PropertyCheck.KNOWN, the constants it names
 * (NonZeroExit, ServerKpiEvaluator.MINIMUM_POINTS_PROPERTY) and ReportRebuild.CSV_OPTIONS, the
 * server data reader's options. The docs are README.md, CONTRIBUTING.md, docs/ and examples/,
 * less the two records docs/TEST-COVERAGE-GAPS.md and docs/todo.md, which say they are no longer
 * kept up to date. No DOM, no fixture, no network.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '../..');
const SRC = 'jmeter-web-insight-report/src/main/java/com/jmeterwebinsightreport/report';
const read = rel => fs.readFileSync(path.join(ROOT, rel), 'utf8');

// ---------------------------------------------------------------- the names the plugin reads

function constant(file, name) {
    const m = read(file).match(new RegExp('\\b' + name + '\\s*=\\s*"([^"]+)"'));
    assert.ok(m, `${file} no longer defines ${name} as a string - this check cannot read the name`);
    return m[1];
}

const propertyCheck = read(SRC + '/generator/PropertyCheck.java');
const knownAt = propertyCheck.indexOf('KNOWN = ');
assert.ok(knownAt > 0, 'PropertyCheck.java has no KNOWN set - this check cannot read the names the plugin reads');
const knownBlock = propertyCheck.slice(knownAt, propertyCheck.indexOf('));', knownAt));
const known = new Set([...knownBlock.matchAll(/"(webinsight\.[^"]+)"/g)].map(m => m[1]));
const CONSTANTS = {
    'NonZeroExit.FAIL_ON_ASSERT': [SRC + '/generator/NonZeroExit.java', 'FAIL_ON_ASSERT'],
    'NonZeroExit.FAIL_ON_ERROR': [SRC + '/generator/NonZeroExit.java', 'FAIL_ON_ERROR'],
    'NonZeroExit.FAIL_ON_SERVER_ERROR': [SRC + '/generator/NonZeroExit.java', 'FAIL_ON_SERVER_ERROR'],
    'MinimumPoints.PROPERTY': ['jmeter-report-core/src/main/java/com/jmeterwebinsightreport/core/servermetrics/ServerKpiEvaluator.java',
        'MINIMUM_POINTS_PROPERTY'],
};
for (const ref of knownBlock.match(/\b[A-Z][A-Za-z]+\.[A-Z_]+\b/g) || []) {
    assert.ok(CONSTANTS[ref], `PropertyCheck.KNOWN names ${ref}, which this check does not know how to read - add it to CONSTANTS`);
    known.add(constant(...CONSTANTS[ref]));
}
const rebuild = read(SRC + '/exporter/ReportRebuild.java');
const optionsAt = rebuild.indexOf('CSV_OPTIONS = {');
assert.ok(optionsAt > 0, 'ReportRebuild.java has no CSV_OPTIONS table');
const csvOptions = [...rebuild.slice(optionsAt, rebuild.indexOf('};', optionsAt)).matchAll(/\{"([a-z]+)", "--/g)].map(m => m[1]);
for (const o of csvOptions) known.add('webinsight.report.servermetrics.' + o);
// A source this check could not parse would pass on nothing.
assert.ok(known.size >= 30, `only ${known.size} property names read from the sources - the parse broke`);
assert.ok(csvOptions.length >= 9, `only ${csvOptions.length} server data options read from CSV_OPTIONS - the parse broke`);

/** Names the plugin writes for itself and nobody sets: the listener's resolved values. */
const internal = name => name.includes('.resolved.');

// ---------------------------------------------------------------- the names the docs print

/** Mentions that are not a property a reader sets, each with the page's reason. */
const NOT_A_PROPERTY = {
    'webinsight.runId': 'a <property> name inside the JUnit XML, not a JMeter property',
    'webinsight.version': 'a <property> name inside the JUnit XML, not a JMeter property',
    'webinsight.report.x': 'the placeholder in "-Jwebinsight.report.x=y", PowerShell\'s split',
    'webinsight.report.servermetrics.time-zone': 'the flag\'s spelling the page warns does nothing',
};
const RECORDS = new Set(['docs/TEST-COVERAGE-GAPS.md', 'docs/todo.md']);

function mdFiles(dir) {
    const out = [];
    for (const e of fs.readdirSync(path.join(ROOT, dir), { withFileTypes: true })) {
        const rel = dir + '/' + e.name;
        if (e.isDirectory()) out.push(...mdFiles(rel));
        else if (e.name.endsWith('.md') && !RECORDS.has(rel)) out.push(rel);
    }
    return out;
}
const pages = ['README.md', 'CONTRIBUTING.md', ...mdFiles('docs'), ...mdFiles('examples')];

const documented = new Map();          // name -> first place
const problems = { 'W27-001': [], 'W27-002': [], 'W27-003': [], 'W27-004': [], 'W27-005': [], 'W27-006': [], 'W27-007': [] };
let mentions = 0, jqCopies = 0, jqStrings = 0;
const gate = read('test-plans/goldens/jq-gate.txt').split('\n')
    .map(l => l.match(/^(DEFAULT|STRICT)\s+(?:(?:true|false)\s+)+(.*\S)\s*$/)).filter(Boolean)
    .reduce((o, m) => (o[m[1]] = m[2], o), {});
assert.ok(gate.DEFAULT && gate.STRICT, 'jq-gate.txt no longer has a DEFAULT and a STRICT line');

for (const page of pages) {
    read(page).split('\n').forEach((line, i) => {
        const where = `${page}:${i + 1}`;
        // After -J or anything but a word, dot or dash: jmeter.reportgenerator.exporter.webinsight.classname is JMeter's.
        for (const m of line.matchAll(/(?<=^|-J|[^\w.-])webinsight\.[A-Za-z0-9_.-]*[A-Za-z0-9_]/g)) {
            const name = m[0], after = line.slice(m.index + name.length);
            mentions++;
            if (!documented.has(name)) documented.set(name, where);
            if (known.has(name) || NOT_A_PROPERTY[name]) continue;
            // a family: webinsight.compare.* or webinsight.report.servermetrics.<option>
            if (/^\.[*<]/.test(after) && [...known].some(k => k.startsWith(name + '.'))) continue;
            problems['W27-001'].push(`${where} names ${name}, which the plugin does not read`);
        }
        // the list form of the server data options: `webinsight.report.servermetrics.*` ... `step`, `clockoffset`
        if (/webinsight\.report\.servermetrics\.\*/.test(line)) {
            for (const m of line.matchAll(/`([a-z]+)`/g)) {
                const name = 'webinsight.report.servermetrics.' + m[1];
                if (!documented.has(name)) documented.set(name, where);
                if (!known.has(name)) problems['W27-001'].push(`${where} lists the option ${m[1]}, which the plugin does not read`);
            }
        }
        for (const m of line.matchAll(/jq -e '([^']*)'/g)) {
            jqCopies++;
            const expr = m[1].trim();
            if (expr !== gate.DEFAULT && expr !== gate.STRICT) {
                problems['W27-003'].push(`${where} prints a jq gate that is neither line of jq-gate.txt: ${expr.slice(0, 120)}`);
            }
        }
        // jq's own program is in single quotes, its strings in double ones
        for (const m of line.matchAll(/jq (?:-\w+ )*'([^']*)'/g)) {
            for (const s of m[1].matchAll(/"((?:[^"\\]|\\.)*)"/g)) {
                jqStrings++;
                if (/(^|[^\\])\(\./.test(s[1])) problems['W27-006'].push(`${where} has a jq string that reads no field, for want of a backslash: "${s[1]}"`);
            }
        }
        if (/\\n\s+-/.test(line)) problems['W27-006'].push(`${where} has a line break written as the characters \\n in a command`);
    });
}

// ---------------------------------------------------------------- the tables that say they are the list

/** The first cells of a page's table rows, each without its backticks. */
const firstCells = page => read(page).split('\n').filter(l => /^\| `/.test(l)).map(l => l.match(/^\| `([^`]*)`/)[1]);

for (const page of ['README.md', 'docs/FEATURES.md']) {
    const rows = new Set(firstCells(page));
    for (const name of [...known].sort()) {
        if (internal(name) || name.startsWith('webinsight.report.servermetrics.')) continue;
        if (!rows.has(name)) problems['W27-004'].push(`${page}'s property table has no row for ${name}`);
    }
    const optionsRow = read(page).split('\n').find(l => l.startsWith('| `webinsight.report.servermetrics.*`')) || '';
    for (const o of csvOptions) {
        if (!optionsRow.includes('`' + o + '`')) problems['W27-004'].push(`${page}'s row of the server data options leaves out ${o}`);
    }
}

function javaFiles(dir) {
    return fs.readdirSync(path.join(ROOT, dir), { withFileTypes: true }).flatMap(e =>
        e.isDirectory() ? javaFiles(dir + '/' + e.name) : e.name.endsWith('.java') ? [dir + '/' + e.name] : []);
}
const markers = new Set();
for (const file of javaFiles('jmeter-web-insight-report/src/main/java')) {
    // A string literal's marker, not one a comment names: up to the dash, the path or the end of the literal.
    for (const m of read(file).matchAll(/"WEB-INSIGHT-REPORT: ([A-Za-z]+(?: [A-Z]+)*)/g)) markers.add(m[1]);
}
for (const page of ['README.md', 'docs/FEATURES.md', 'docs/Tutorial/11-Export-Integration.md']) {
    const rows = firstCells(page).filter(c => c.startsWith('WEB-INSIGHT-REPORT: '));
    for (const marker of [...markers].sort()) {
        if (!rows.some(c => c.startsWith('WEB-INSIGHT-REPORT: ' + marker))) {
            problems['W27-005'].push(`${page}'s marker table has no row for WEB-INSIGHT-REPORT: ${marker}`);
        }
    }
}
for (const name of [...known].sort()) {
    if (!internal(name) && !documented.has(name)) problems['W27-002'].push(`${name} is read by the plugin and named in no page`);
}

// ---------------------------------------------------------------- the lists of the commands' options

const JAVA = 'jmeter-web-insight-report/src/main/java/com/jmeterwebinsightreport/';
/** What stands between `from` and `to` in a file; a list that moved is a failure, never an empty one. */
function between(file, from, to) {
    const text = read(file), at = text.indexOf(from), end = text.indexOf(to, at + from.length);
    assert.ok(at >= 0 && end > at, `${file} has no "${from}" up to "${to.trim()}" - this check cannot read its options`);
    return text.slice(at, end);
}
const optionsIn = text => new Set([...text.matchAll(/--([a-z][a-z0-9-]*)/g)].map(m => m[1]).filter(o => o !== 'help'));
/** The options a table's first cells or a help text's rows name. */
const named = (text, row) => new Set(text.split('\n').filter(l => row.test(l)).flatMap(l => [...optionsIn(l.match(row)[1])]));
const usageOf = cls => [...between(JAVA + cls + '.java', 'String USAGE = ', ';\n').matchAll(/"((?:[^"\\]|\\.)*)"/g)].map(m => m[1]).join('');
const literals = (text, re) => new Set([...text.matchAll(re)].map(m => m[1]));

const T16 = 'docs/Tutorial/16-Server-Reference.md', T17 = 'docs/Tutorial/17-Other-Load-Tools.md';
const CONTRACT = 'specs/001-report-for-every-load-tool/contracts/build-report-cli.md';
const HELP_ROW = /^\s*\+ "  (--[a-z0-9-]+)/, TABLE_ROW = /^\| ([^|]*(?:\\\|[^|]*)*) \|/;
const parse = between(JAVA + 'BuildReport.java', 'static Options parse', 'default:');
const COMMANDS = {
    'wir-collect': {
        takes: literals(between(JAVA + 'WirCollect.java', 'Set<String> OPTIONS = ', '));'), /"([a-z0-9-]+)"/g),
        lists: {
            'its usage line': optionsIn(usageOf('WirCollect')),
            'its --help': named(between(JAVA + 'WirCollect.java', 'static String help(', 'Exit codes:'), HELP_ROW),
            [T16 + ', the usage line']: optionsIn(between(T16, 'usage: wir-collect', '```')),
            [T16 + ', the table']: named(between(T16, '| Option | |', '\n\n'), TABLE_ROW),
        }
    },
    'build-report': {
        takes: new Set([...literals(parse, /case "([a-z0-9-]+)":/g), ...literals(parse, /"([a-z0-9-]+)"\.equals\(key\)/g)]),
        lists: {
            'its usage line': optionsIn(usageOf('BuildReport')),
            'its --help': named(between(JAVA + 'BuildReport.java', 'static String help(', 'Exit codes'), HELP_ROW),
            [T17 + ', the table']: named(between(T17, '| Option | What it does |', '\n\n'), TABLE_ROW),
            [CONTRACT + ', the usage']: optionsIn(between(CONTRACT, 'build-report\n     (', '```')),
            [CONTRACT + ', the table']: named(between(CONTRACT, '| Option | Meaning |', '\n\n'), TABLE_ROW),
        }
    },
    'print-asserts': {
        takes: literals(read(JAVA + 'PrintAsserts.java'), /"--([a-z0-9-]+)"/g),
        lists: {
            'its usage line': optionsIn(usageOf('PrintAsserts')),
            'its --help': named(between(JAVA + 'PrintAsserts.java', 'static String help(', 'Exit codes'), HELP_ROW),
        }
    },
};
let optionLists = 0;
for (const [command, { takes, lists }] of Object.entries(COMMANDS)) {
    takes.delete('help');
    for (const [where, list] of Object.entries(lists)) {
        optionLists++;
        for (const o of takes) if (!list.has(o)) problems['W27-007'].push(`${command}: ${where} leaves out --${o}`);
        for (const o of list) if (!takes.has(o)) problems['W27-007'].push(`${command}: ${where} names --${o}, which the command does not take`);
    }
}
if (between(T16, 'usage: wir-collect', '\n') !== usageOf('WirCollect')) {
    problems['W27-007'].push(`${T16}'s usage line is not the one wir-collect prints:\n    ${usageOf('WirCollect')}`);
}
// k6 is no tool of the catalogue: wir-collect reads k6's files with --k6-results, and refuses --from k6
if (/wir-collect --from k6/.test(read(CONTRACT)) || /--from k6/.test(read(CONTRACT).split('## wir-collect')[1])) {
    problems['W27-007'].push(`${CONTRACT} names wir-collect --from k6, which the command refuses`);
}
// The two examples of the command itself are copied as they stand (F-838, F-870); "(or ...)" under one is another way, not part of it
const EXAMPLES = {
    "scripts/wir-collect.sh's example": between('scripts/wir-collect.sh', '#   wir-collect.sh --jtl', '#   wir-collect.sh --help'),
    'step 2 of its --help': between(JAVA + 'WirCollect.java', '"  2. wir-collect --jtl', '\\n'),
};
for (const [where, example] of Object.entries(EXAMPLES)) {
    if (!/--(prometheus-url|recording|csv) [^\s"]/.test(example.replace(/\(or [^)]*\)/, ''))) {
        problems['W27-007'].push(`wir-collect: ${where} names no source of the numbers, and the command asks for one`);
    }
}

// A docs tree this check could not see would pass on nothing.
assert.ok(COMMANDS['wir-collect'].takes.size >= 25 && COMMANDS['build-report'].takes.size >= 12 && COMMANDS['print-asserts'].takes.size >= 2,
    'fewer options read from the commands than they take - the parse broke');
assert.ok(pages.length >= 20, `only ${pages.length} pages found - the docs moved`);
assert.ok(mentions >= 300, `only ${mentions} property mentions found - the docs moved or the pattern broke`);
assert.ok(jqCopies >= 5, `only ${jqCopies} jq gate lines found in the docs - the docs moved or the pattern broke`);
assert.ok(jqStrings >= 4, `only ${jqStrings} strings found in the docs' jq commands - the docs moved or the pattern broke`);
assert.ok(markers.size >= 9, `only ${markers.size} console markers read from the sources - the parse broke`);

let failed = 0;
for (const [id, list] of Object.entries(problems)) {
    if (list.length) {
        failed += list.length;
        console.error(`[docs-truth] ${id} FAIL: ${list.length}`);
        for (const p of list) console.error('  ' + p);
    }
}
if (failed) process.exit(1);
console.log(`[docs-truth] PASS: ${known.size} names the plugin reads, ${documented.size} names in ${pages.length} pages `
    + `(${mentions} mentions), ${jqCopies} jq gate lines, ${markers.size} console markers, ${jqStrings} strings in jq commands, `
    + `${optionLists} lists of options`);
