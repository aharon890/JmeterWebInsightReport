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
const problems = { 'W27-001': [], 'W27-002': [], 'W27-003': [] };
let mentions = 0, jqCopies = 0;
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
    });
}
for (const name of [...known].sort()) {
    if (!internal(name) && !documented.has(name)) problems['W27-002'].push(`${name} is read by the plugin and named in no page`);
}

// A docs tree this check could not see would pass on nothing.
assert.ok(pages.length >= 20, `only ${pages.length} pages found - the docs moved`);
assert.ok(mentions >= 300, `only ${mentions} property mentions found - the docs moved or the pattern broke`);
assert.ok(jqCopies >= 5, `only ${jqCopies} jq gate lines found in the docs - the docs moved or the pattern broke`);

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
    + `(${mentions} mentions), ${jqCopies} jq gate lines`);
