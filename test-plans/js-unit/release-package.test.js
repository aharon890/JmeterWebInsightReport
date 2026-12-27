/**
 * The judge of a published release sees what it must (WIR-W90, M-WIR-INSTALL-01).
 *
 * test-plans/scripts/check-release-package.sh needs the network and a published release, so no suite runs it. This
 * holds its judge, release-package.js, offline: a small release that is right in every way passes every check, and
 * then one fault a line below is planted in a fresh copy of it - the check it belongs to must fail, and no other.
 * A check whose input is gone or empty must say checker-error, never pass.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const R = require('../scripts/release-package.js');

const VERSION = '9.8.7', TAG = 'v' + VERSION, JAR = `jmeter-web-insight-report-${VERSION}.jar`;
const SLF4J = 'slf4j-api-1.7.36.jar';
const SCHEMAS = 'jmeter-web-insight-report/src/main/resources/static/schema/';
const root = fs.mkdtempSync(path.join(os.tmpdir(), 'release-package-'));
process.on('exit', () => fs.rmSync(root, { recursive: true, force: true }));

// The licence's shape, not its text: over 1000 words that end where the terms end
const TERMS = Array.from({ length: 1200 }, (_, i) => 'word' + i).join(' ') + '\nEND OF TERMS AND CONDITIONS\n';
const NOTICE = 'A plugin\nCopyright 2026 someone\n\n  Apache ECharts 5.5.0      Apache License 2.0\n  Thymeleaf 3.1.7          Apache License 2.0\n';
const D3 = 'Copyright 2010-2016 Mike Bostock\n* Redistributions in binary form must reproduce the above copyright notice,\n  this list\n';
const ZRENDER = 'BSD 3-Clause License\n\nCopyright (c) 2017, Baidu Inc.\n* Redistributions in binary form must reproduce the above copyright notice,\n  this list\n';
// What the bundled file itself says of ZRender: its name, a copyright line and a link, no conditions
const ZRENDER_HEADER = '/*!\n* ZRender, a high performance 2d drawing library.\n*\n* Copyright (c) 2013, Baidu Inc.\n* All rights reserved.\n*\n* LICENSE\n* https://github.com/ecomfe/zrender/blob/master/LICENSE.txt\n*/';
const MIT = 'Copyright (c) 2004-2022 QOS.ch\nThe above copyright notice and this permission notice shall be\nincluded\n';
const report = extra => JSON.stringify({ generator: { version: VERSION }, ...extra });
const ASSERTS = { serverAsserts: [{ id: 'app-cpu-max', status: 'PASS' }, { id: 'app-mem-max', status: 'WARN' }, { id: 'db-connections-p95', status: 'FAIL' }] };
const PAGE = 'x'.repeat(100001);

let made = 0;
/** A release that is right in every way, as check-release-package.sh leaves it on disk. */
function release() {
    const dir = path.join(root, String(++made));
    const put = (name, text) => { const f = path.join(dir, name); fs.mkdirSync(path.dirname(f), { recursive: true }); fs.writeFileSync(f, text); };
    const jar = { 'META-INF/LICENSE': TERMS, 'META-INF/NOTICE': NOTICE, 'META-INF/LICENSE-d3': D3, 'META-INF/LICENSE-zrender': ZRENDER,
        'static/js/echarts.min.js': 'x.version="5.5.0"' + ZRENDER_HEADER,
        'com/jmeterwebinsightreport/shaded/thymeleaf/A.class': 'class' };
    for (const [name, text] of Object.entries(jar)) { put('released-jar/' + name, text); put('built-jar/' + name, text); }
    const pom = 'META-INF/maven/com.jmeterwebinsightreport/jmeter-report-core/pom.xml';
    put('released-jar/' + pom, '<a>\r\n</a>\r\n');
    put('built-jar/' + pom, '<a>\n</a>\n');

    const tag = { 'scripts/wir-collect.sh': 'sh', 'scripts/wir-collect.bat': 'bat\r\n', [SCHEMAS + 'report-annotations.schema.json']: '{"a":1}',
        [SCHEMAS + 'run-data.schema.json']: '{"r":1}', 'examples/server-data/README.md': '[plan](plan.jmx) [web](https://example.org)', 'examples/server-data/plan.jmx': 'plan' };
    for (const [name, text] of Object.entries(tag)) { put('tag/' + name, text); put('source/' + name, text); }
    for (const f of ['README.md', 'plan.jmx']) put('released-example/server-data/' + f, tag['examples/server-data/' + f]);
    for (const f of ['report-annotations.schema.json', 'run-data.schema.json']) { put('assets/' + f, tag[SCHEMAS + f]); put('site/' + f, tag[SCHEMAS + f]); }
    put('assets/wir-collect.sh', 'sh');
    put('assets/wir-collect.bat', 'bat\r\n');
    put('assets/' + JAR, 'jar');
    put(`assets/jmeter-web-insight-report-${VERSION}-standalone.zip`, 'zip');
    put(`assets/server-data-example-${VERSION}.zip`, 'zip2');
    put('release.json', JSON.stringify({ assets: fs.readdirSync(path.join(dir, 'assets')).map(name =>
        ({ name, digest: 'sha256:' + R.sha('sha256', fs.readFileSync(path.join(dir, 'assets', name))) })) }));

    for (const [name, text] of Object.entries({ [JAR]: 'jar', ['lib/' + SLF4J]: 'slf4j', LICENSE: TERMS, NOTICE, 'licenses/SLF4J.txt': MIT })) put('standalone/' + name, text);
    put('central.sha1', `${R.sha('sha1', Buffer.from('slf4j'))} ${SLF4J}\n`);
    put('jmeter/LICENSE', TERMS.replace(/ word/g, '\n  word'));
    put('jmeter/lib/' + SLF4J, 'slf4j');
    put('runtime-libraries.txt', '   org.thymeleaf:thymeleaf:jar:3.1.7.RELEASE:compile\n   org.slf4j:slf4j-api:jar:1.7.36:provided\n');

    for (const run of ['before', 'after', 'listener', 'example-run', 'example-csv', 'example-report', 'example-hook', 'help', 'collect-wrapper', 'collect-jar',
        'standalone', 'source-1', 'source-2', 'docker']) put(`runs/${run}.exit`, '0\n');
    put('runs/two-jars.exit', '1\n');
    put('runs/before/report/index.html', 'dashboard');
    for (const at of ['runs/after/report', 'runs/listener', 'runs/docker']) { put(at + '/web-insight-report.json', report()); put(at + '/web-insight-report.html', PAGE); }
    for (const at of ['report', 'report-hook']) put(`example/server-data/${at}/web-insight-report.json`, report(ASSERTS));
    put('runs/help.txt', `Options:\nExit codes:\n<JMETER_HOME>/lib/ext/${JAR}\n`);
    put('runs/two-jars.txt', `2 plugin JARs (jmeter-web-insight-report-0.0.1.jar, ${JAR})`);
    for (const [f, id] of [['wrapper', 'a'], ['jar', 'b']]) put(`runs/collect/${f}.json`, JSON.stringify({ collectionId: id, collectedAt: id, series: [1] }));
    put('runs/standalone/report/web-insight-report.json', report({ status: 'PASS', tool: { name: 'k6' } }));
    for (const n of [1, 2]) put(`runs/source-${n}.state`, `${JAR}\nexporter lines: 1\n`);
    put('runs/docker-host.txt', 'linux/arm64\n');
    put('runs/docker-image.txt', 'linux/arm64; jmeter; 5.6.3; 21\n');
    for (const run of ['after', 'listener', 'standalone', 'docker']) { put(`counts/${run}.csv`, 'head\nrow\n'); put(`counts/${run}.log`, 'ok\n'); put(`counts/${run}.exit`, '0\n'); }
    return { dir, put, edit: (name, from, to) => { const f = path.join(dir, name), t = fs.readFileSync(f, 'utf8'); assert.ok(t.includes(from), `${name} holds no "${from}"`); fs.writeFileSync(f, t.replace(from, to)); },
        drop: name => { assert.ok(fs.existsSync(path.join(dir, name)), `${name} is not there to drop`); fs.rmSync(path.join(dir, name), { recursive: true }); } };
}
const run = (r, known = {}) => R.judge({ out: r.dir, tag: TAG, known });
const id = n => 'WIR-W90-' + String(n).padStart(3, '0');
const say = lines => lines.filter(l => l.status !== 'pass').map(l => `${l.checkId} ${l.status}: ${l.where}: ${l.actual}`).join('\n');

// ---------------------------------------------------------------- the right release passes, every check having run

const CHECKS = 25;
{
    const lines = run(release());
    assert.strictEqual(say(lines), '', 'the release that is right in every way');
    assert.deepStrictEqual([...new Set(lines.map(l => l.checkId))].sort(), Array.from({ length: CHECKS }, (_, i) => id(i + 1)), 'every check has a line');
    const without = R.judge({ out: release().dir, tag: TAG, docker: false, known: {} });
    assert.deepStrictEqual([...new Set(without.map(l => l.checkId))].slice(-1), [id(23)], '--no-docker leaves the two container checks out');
}

// ---------------------------------------------------------------- a page whose links all go to the web leads nowhere wrong

const EXAMPLES = ['released-example/server-data', 'tag/examples/server-data', 'source/examples/server-data'];
{
    const r = release();
    for (const at of EXAMPLES) r.put(at + '/README.md', '[web](https://example.org) [part](#part)');
    const lines = run(r);
    assert.strictEqual(say(lines), '', 'an example page that holds web links only');
    assert.deepStrictEqual(lines.filter(l => l.checkId === id(18)).map(l => l.status), ['pass'], 'the page has a line of its own');
}

// ---------------------------------------------------------------- one planted fault each

const FAULTS = [
    [1, 'a file missing from the release page', r => { const j = JSON.parse(fs.readFileSync(path.join(r.dir, 'release.json'))); j.assets.pop(); r.put('release.json', JSON.stringify(j)); }],
    [1, 'a download that is not the file GitHub recorded', r => r.put(`assets/server-data-example-${VERSION}.zip`, 'cut sho')],
    [2, 'a wrapper of another commit', r => { r.put('tag/scripts/wir-collect.sh', 'sh2'); r.put('source/scripts/wir-collect.sh', 'sh2'); }],
    [3, 'an example zip with an old file', r => r.put('released-example/server-data/plan.jmx', 'old plan')],
    [3, 'an example zip with a file too many', r => r.put('released-example/server-data/results.jtl', 'left behind')],
    [4, 'one class that is not the tag\'s', r => r.put('released-jar/com/jmeterwebinsightreport/shaded/thymeleaf/A.class', 'classs')],
    [4, 'a JAR entry missing', r => r.put('built-jar/static/new.js', 'new')],
    [4, 'line ends that differ in a file Maven does not write', r => { r.put('released-jar/static/a.js', 'a\r\n'); r.put('built-jar/static/a.js', 'a\n'); }],
    [4, 'a module pom that differs by more than its line ends', r => r.put('built-jar/META-INF/maven/com.jmeterwebinsightreport/jmeter-report-core/pom.xml', '<b>\n</b>\n')],
    [5, 'another JAR inside the standalone zip', r => r.put('standalone/' + JAR, 'jar2')],
    [5, 'a library too many in the standalone zip', r => r.put('standalone/lib/extra-1.0.jar', 'extra')],
    [5, 'a library that is not Maven Central\'s', r => r.put('central.sha1', `${'0'.repeat(40)} ${SLF4J}\n`)],
    [5, 'a library that is not the one JMeter ships', r => r.put('jmeter/lib/' + SLF4J, 'other slf4j')],
    [6, 'a source archive without the wrapper', r => r.drop('source/scripts/wir-collect.sh')],
    [7, 'an old schema on the docs site', r => r.put('site/run-data.schema.json', '{"r":0}')],
    [8, 'NOTICE with an old version', r => { for (const d of ['released-jar', 'built-jar']) r.edit(d + '/META-INF/NOTICE', 'Thymeleaf 3.1.7', 'Thymeleaf 3.1.5'); }],
    [8, 'NOTICE without a bundled library', r => { for (const d of ['released-jar', 'built-jar']) r.put(d + '/com/jmeterwebinsightreport/shaded/ognl/O.class', 'o'); }],
    [8, 'NOTICE with a library no longer bundled', r => { for (const d of ['released-jar', 'built-jar']) r.put(d + '/META-INF/NOTICE', NOTICE + '  t-digest 3.3          Apache License 2.0\n'); }],
    [9, 'LICENSE with one word too many', r => { for (const d of ['released-jar', 'built-jar']) r.edit(d + '/META-INF/LICENSE', 'word500 ', 'word500 the '); }],
    [10, 'a standalone zip without a NOTICE', r => r.drop('standalone/NOTICE')],
    [11, 'no text of the d3 licence in the JAR', r => { for (const d of ['released-jar', 'built-jar']) r.drop(d + '/META-INF/LICENSE-d3'); }],
    // d3's text and the header inside echarts.min.js stay: neither of them is ZRender's licence (the retest of C-9002)
    [11, 'no text of the ZRender licence in the JAR', r => { for (const d of ['released-jar', 'built-jar']) r.drop(d + '/META-INF/LICENSE-zrender'); }],
    [11, 'the ZRender copyright line without its conditions', r => { for (const d of ['released-jar', 'built-jar']) r.put(d + '/META-INF/LICENSE-zrender', 'Copyright (c) 2017, Baidu Inc.'); }],
    [11, 'the SLF4J copyright line without its conditions', r => r.put('standalone/licenses/SLF4J.txt', 'Copyright (c) 2004-2022 QOS.ch')],
    [12, 'a Web Insight Report before the exporter line', r => r.put('runs/before/report/web-insight-report.html', PAGE)],
    [13, 'a -g that failed', r => r.put('runs/after.exit', '1\n')],
    [13, 'a report by another version', r => r.edit('runs/after/report/web-insight-report.json', VERSION, '9.8.6')],
    [14, 'numbers that are not JMeter\'s', r => r.put('counts/after.exit', '1\n')],
    [15, 'a listener run with an empty page', r => r.put('runs/listener/web-insight-report.html', '<html>')],
    [15, 'a listener report\'s numbers that are not JMeter\'s', r => r.put('counts/listener.exit', '1\n')],
    [16, 'a rule of the example with another verdict', r => r.edit('example/server-data/report/web-insight-report.json', 'WARN', 'PASS')],
    [16, 'an example command that failed', r => r.put('runs/example-csv.exit', '1\n')],
    [17, 'a hook that judged nothing', r => r.put('example/server-data/report-hook/web-insight-report.json', report())],
    [18, 'a link out of the example zip', r => { for (const at of ['released-example/server-data', 'tag/examples/server-data', 'source/examples/server-data']) r.edit(at + '/README.md', '(plan.jmx)', '(../../docs/a.md)'); }],
    [19, 'a help text that names another JAR', r => r.edit('runs/help.txt', VERSION, '9.8.6')],
    [20, 'two JARs taken as one', r => r.put('runs/two-jars.exit', '0\n')],
    [20, 'a refusal that names one of the two', r => r.edit('runs/two-jars.txt', 'jmeter-web-insight-report-0.0.1.jar', 'another')],
    [21, 'a wrapper whose payload differs', r => r.edit('runs/collect/wrapper.json', '[1]', '[2]')],
    [22, 'a standalone report that did not pass', r => r.edit('runs/standalone/report/web-insight-report.json', 'PASS', 'FAIL')],
    [22, 'a k6 report\'s numbers that are not the table\'s', r => r.put('counts/standalone.exit', '1\n')],
    [23, 'a second build that registers the exporter again', r => r.edit('runs/source-2.state', 'lines: 1', 'lines: 2')],
    [24, 'an image of another platform', r => r.edit('runs/docker-image.txt', 'linux/arm64', 'linux/amd64')],
    [24, 'a container that runs as root', r => r.edit('runs/docker-image.txt', 'jmeter;', 'root;')],
    [25, 'a container run that failed', r => r.put('runs/docker.exit', '1\n')],
];
for (const [n, what, plant] of FAULTS) {
    const r = release();
    plant(r);
    const lines = run(r), bad = lines.filter(l => l.status !== 'pass');
    assert.ok(bad.length > 0, `${id(n)} did not see: ${what}`);
    assert.deepStrictEqual([...new Set(bad.map(l => l.checkId + ' ' + l.status))], [id(n) + ' fail'], `${what}:\n${say(lines)}`);
}
assert.strictEqual(new Set(FAULTS.map(f => f[0])).size, CHECKS, 'every check has a planted fault');

// ---------------------------------------------------------------- nothing to compare is never a pass

const GONE = [
    [3, r => { for (const at of ['released-example/server-data', 'tag/examples/server-data']) { r.drop(at); fs.mkdirSync(path.join(r.dir, at)); } }],
    [8, r => { for (const d of ['released-jar', 'built-jar']) r.put(d + '/META-INF/NOTICE', 'no table'); }],
    [9, r => r.put('jmeter/LICENSE', 'cut short')],
    [11, r => { for (const f of ['standalone/lib/' + SLF4J, 'central.sha1', 'jmeter/lib/' + SLF4J]) r.drop(f); }],
    [14, r => r.put('counts/after.csv', 'head\n')],
    [16, r => r.drop('example/server-data/report')],
    [18, r => { for (const at of EXAMPLES) r.drop(at + '/README.md'); }],
    [18, r => { for (const at of EXAMPLES) r.put(at + '/README.md', '\n'); }],
    [21, r => { for (const f of ['wrapper', 'jar']) r.put(`runs/collect/${f}.json`, '{"series":[]}'); }],
    [25, r => r.drop('runs/docker')],
];
for (const [n, plant] of GONE) {
    const r = release();
    plant(r);
    const lines = run(r).filter(l => l.checkId === id(n));
    assert.ok(lines.length && lines.every(l => l.status !== 'pass') || lines.some(l => l.status === 'checker-error'), `${id(n)} passed on nothing:\n${say(lines)}`);
}

// ---------------------------------------------------------------- a known failure stays a failure, by name

{
    const r = release();
    r.put('runs/after.exit', '1\n');
    const line = run(r, { 'WIR-W90-013 after': 'F-000' }).find(l => l.status !== 'pass');
    assert.deepStrictEqual([line.checkId, line.status, line.known], [id(13), 'fail', 'F-000']);
}
assert.deepStrictEqual(R.wordDifferences('a b the c d e f'.split(' '), 'a b c d e f'.split(' ')), ['after "a b": "the" for ""']);

console.log(`release-package: ${CHECKS} checks, ${FAULTS.length} planted faults each seen by its own check, ${GONE.length} empty inputs refused`);
