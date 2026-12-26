/**
 * The judge of a published release (WIR-W90, M-WIR-INSTALL-01), for check-release-package.sh.
 *
 *   node release-package.js digests   <release.json>                "<sha256>  <name>" lines, GitHub's own record
 *   node release-package.js judge     --out DIR --tag vX.Y.Z [--no-docker] [--results FILE]
 *
 * check-release-package.sh downloads the release, builds its tag, installs the released JAR into a clean JMeter by
 * the README's steps and runs it; every file it leaves in DIR is read here and held to where its value should come
 * from: the tag's own files, GitHub's digests, Maven Central's, the build's dependency list, Apache's licence text,
 * JMeter's Aggregate Report. One result line a comparison (format F3), then a summary line.
 *
 * A check that finds nothing to compare is a checker-error, never a pass. A failure already written up stays a
 * failure, with `known` naming it (KNOWN below): only one that is not known makes the exit code 1; 2 means the judge
 * itself could not read something. The functions are exported for test-plans/js-unit/release-package.test.js, which
 * plants a fault for each check and demands it fail.
 *
 * Node built-ins only.
 */
'use strict';

const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

/** Failures already written up: check id + unit -> what names it. Remove the entry with the fix. */
const KNOWN = {
    'WIR-W90-011 d3': 'F-615',
    'WIR-W90-011 ZRender': 'F-615',
};

// ---------------------------------------------------------------- pure functions

const sha = (algorithm, bytes) => crypto.createHash(algorithm).update(bytes).digest('hex');
const withoutCr = bytes => Buffer.from(bytes.toString('latin1').replace(/\r\n/g, '\n'), 'latin1');

/** Every file under dir, relative path with "/" -> its bytes. */
function tree(dir) {
    const files = new Map();
    const walk = rel => {
        for (const e of fs.readdirSync(path.join(dir, rel), { withFileTypes: true })) {
            const at = rel ? rel + '/' + e.name : e.name;
            if (e.isDirectory()) walk(at);
            else files.set(at, fs.readFileSync(path.join(dir, at)));
        }
    };
    walk('');
    return files;
}

/**
 * Two trees, file by file. `lineEndingsMayDiffer(name)` names the files a build writes with the line ends of the
 * machine it runs on; they are counted apart, never called the same.
 */
function compareTrees(released, expected, lineEndingsMayDiffer = () => false) {
    const r = { same: 0, lineEndings: [], missing: [], extra: [], differ: [] };
    for (const [name, bytes] of expected) {
        const got = released.get(name);
        if (!got) r.missing.push(name);
        else if (got.equals(bytes)) r.same++;
        else if (lineEndingsMayDiffer(name) && withoutCr(got).equals(withoutCr(bytes))) r.lineEndings.push(name);
        else r.differ.push(name);
    }
    for (const name of released.keys()) if (!expected.has(name)) r.extra.push(name);
    r.ok = expected.size > 0 && !r.missing.length && !r.extra.length && !r.differ.length;
    return r;
}

const say = c => [c.same + ' the same', c.lineEndings.length && c.lineEndings.length + ' but for line ends (' + c.lineEndings.join(', ') + ')',
    c.missing.length && 'missing: ' + c.missing.slice(0, 5).join(', '), c.extra.length && 'extra: ' + c.extra.slice(0, 5).join(', '),
    c.differ.length && 'different: ' + c.differ.slice(0, 5).join(', ')].filter(Boolean).join('; ');

/** `mvn dependency:list` output -> artifactId -> version. */
function dependencyVersions(text) {
    const out = new Map();
    for (const m of text.matchAll(/^\s*([\w.-]+):([\w.-]+):jar:([\w.-]+):(?:compile|runtime)\b/gm)) out.set(m[2], m[3]);
    return out;
}

/**
 * The third-party software a JAR really carries: each package under its shaded/ folder, at the version the build
 * resolved for the artifact of that name, and ECharts at the version its own file states.
 */
function bundledLibraries(names, dependencies, echartsJs) {
    const packages = new Set();
    for (const n of names) { const m = n.match(/^com\/jmeterwebinsightreport\/shaded\/([^/]+)\//); if (m) packages.add(m[1]); }
    const libraries = new Map();
    for (const p of packages) libraries.set(p, dependencies.has(p) ? dependencies.get(p).replace(/\.RELEASE$/, '') : 'not in the dependency list');
    if (echartsJs !== undefined) {
        const v = echartsJs.match(/\bversion="(\d+\.\d+\.\d+)"/);
        libraries.set('echarts', v ? v[1] : 'states no version');
    }
    return libraries;
}

/** NOTICE's table: "  Thymeleaf 3.1.5      Apache License 2.0" -> thymeleaf -> 3.1.5. */
function noticeTable(text) {
    const out = new Map();
    for (const m of text.matchAll(/^ {2}(\S.*?) (\d[\w.-]*) {2,}\S/gm)) out.set(m[1].toLowerCase().replace(/^apache /, ''), m[2]);
    return out;
}

/** What NOTICE says against what is bundled: one sentence a difference. */
function noticeProblems(notice, libraries) {
    const said = noticeTable(notice), problems = [];
    for (const [name, version] of libraries) {
        if (!said.has(name)) problems.push(`${name} ${version} is bundled and not listed`);
        else if (said.get(name) !== version) problems.push(`${name} is ${version}, listed as ${said.get(name)}`);
    }
    for (const [name, version] of said) if (!libraries.has(name)) problems.push(`${name} ${version} is listed and not bundled`);
    return { listed: said.size, problems };
}

/** The Apache License's terms as words, from its title to "END OF TERMS AND CONDITIONS"; null when it has no end. */
function licenceTerms(text) {
    const end = text.indexOf('END OF TERMS AND CONDITIONS');
    return end < 0 ? null : text.slice(0, end).split(/\s+/).filter(Boolean);
}

/** The first places two word lists part, each as "<what this says> for <what that says>". */
function wordDifferences(words, official) {
    const out = [];
    let i = 0, j = 0;
    while (i < words.length || j < official.length) {
        if (words[i] === official[j]) { i++; j++; continue; }
        // the nearest place both go on alike for three words
        let best = null;
        for (let d = 1; d <= 40 && !best; d++) {
            for (let a = 0; a <= d; a++) {
                const b = d - a;
                if ([0, 1, 2].every(k => words[i + a + k] === official[j + b + k])) { best = [a, b]; break; }
            }
        }
        const [a, b] = best || [words.length - i, official.length - j];
        const before = words.slice(Math.max(0, i - 2), i).join(' ');
        out.push(`after "${before}": "${words.slice(i, i + a).join(' ')}" for "${official.slice(j, j + b).join(' ')}"`);
        i += a; j += b;
        if (out.length === 10) break;
    }
    return out;
}

/** The files of an archive that hold every one of the texts, white space apart. */
function filesHolding(files, texts) {
    const flat = s => s.replace(/[\s*]+/g, ' ');
    const wanted = texts.map(flat);
    return [...files].filter(([name]) => !/\.(class|jar)$/.test(name))
        .filter(([, bytes]) => { const t = flat(bytes.toString('utf8')); return wanted.every(w => t.includes(w)); }).map(([name]) => name);
}

/** The relative links of a markdown page that lead to nothing in the bundle it ships in. */
function brokenLinks(page, text, names) {
    const out = [];
    let links = 0;
    for (const m of text.matchAll(/\]\(([^)\s]+)\)/g)) {
        if (/^(https?:|mailto:|#)/.test(m[1])) continue;
        links++;
        const to = path.posix.normalize(path.posix.join(path.posix.dirname(page), m[1].split('#')[0]));
        if (![...names].some(n => n === to || n.startsWith(to + '/'))) out.push(m[1]);
    }
    return { links, broken: out };
}

/** The server asserts of a report's JSON as "id STATUS". */
const verdicts = json => (json.serverAsserts || []).map(a => a.id + ' ' + a.status).sort();

module.exports = { KNOWN, tree, compareTrees, dependencyVersions, bundledLibraries, noticeTable, noticeProblems, licenceTerms,
    wordDifferences, filesHolding, brokenLinks, verdicts, sha, judge };

// ---------------------------------------------------------------- the judge

/** Reads everything under out and returns the result lines. */
function judge({ out, tag, docker = true, known = KNOWN }) {
    const version = tag.replace(/^v/, '');
    const lines = [];
    const at = (...p) => path.join(out, ...p);
    const bytes = (...p) => fs.readFileSync(at(...p));
    const text = (...p) => bytes(...p).toString('utf8');
    const jarName = `jmeter-web-insight-report-${version}.jar`;
    const add = (n, unit, where, expected, actual, ok, oracle, note = '') => {
        const checkId = 'WIR-W90-' + String(n).padStart(3, '0');
        const line = { type: 'check', suite: 'wir', checkId, family: 'W90', scenario: null, ledgerId: null, runId: null, hub: null,
            where, expected: String(expected), actual: String(actual), status: ok ? 'pass' : 'fail', oracle, evidence: null, note };
        const name = known[checkId + ' ' + unit];
        if (!ok && name) line.known = name;
        lines.push(line);
    };
    /** One check: a throw is the checker's own error, said as one. */
    const check = (n, where, body) => {
        const before = lines.length;
        let why = 'compared nothing';
        try { body(); } catch (e) { why = e.message; lines.length = before; }
        if (lines.length === before) {
            lines.push({ type: 'check', suite: 'wir', checkId: 'WIR-W90-' + String(n).padStart(3, '0'), family: 'W90', scenario: null,
                ledgerId: null, runId: null, hub: null, where, expected: 'something to compare', actual: why, status: 'checker-error',
                oracle: null, evidence: null, note: '' });
        }
    };

    const RESOURCES = 'jmeter-web-insight-report/src/main/resources/static/schema/';
    const files = [jarName, `jmeter-web-insight-report-${version}-standalone.zip`, 'report-annotations.schema.json', 'run-data.schema.json',
        `server-data-example-${version}.zip`, 'wir-collect.bat', 'wir-collect.sh'];
    const licence = 'the Apache License 2.0 as JMeter ships it (its LICENSE, sha512-checked download)';

    check(1, 'the files of the release', () => {
        const release = JSON.parse(text('release.json'));
        const names = release.assets.map(a => a.name).sort();
        add(1, 'names', 'the release page: the files attached', files.slice().sort().join(', '), names.join(', '),
            names.join() === files.slice().sort().join(), "the release skill's list of assets (.claude/skills/_perf_release/SKILL.md, step 6)");
        for (const a of release.assets) {
            const got = 'sha256:' + sha('sha256', bytes('assets', a.name));
            add(1, a.name, `the release file ${a.name}`, a.digest, got, a.digest === got, "GitHub's own digest of the file");
        }
    });

    check(2, 'the wrappers and schemas', () => {
        for (const f of ['scripts/wir-collect.sh', 'scripts/wir-collect.bat', RESOURCES + 'report-annotations.schema.json', RESOURCES + 'run-data.schema.json']) {
            const want = sha('sha256', bytes('tag', f)), got = sha('sha256', bytes('assets', path.basename(f)));
            add(2, f, `the release file ${path.basename(f)}`, want, got, want === got, `${f} at the tag`);
        }
    });

    const trees = (n, unit, where, released, expected, oracle, eol, note) => {
        const a = tree(at(released)), b = tree(at(expected)), c = compareTrees(a, b, eol);
        add(n, unit, where, `${b.size} files, the same names and bytes`, say(c), c.ok, oracle, note);
    };
    check(3, 'the example zip', () => trees(3, 'example', 'server-data-example zip, every file', 'released-example/server-data', 'tag/examples/server-data',
        'examples/server-data at the tag'));
    check(4, 'the JAR', () => trees(4, 'jar', 'the plugin JAR, every entry', 'released-jar', 'built-jar', 'a build of the tag on this machine',
        name => /^META-INF\/maven\/com\.jmeterwebinsightreport\/.*\/pom\.(xml|properties)$/.test(name),
        "Maven writes the two modules' own poms with the line ends of the machine that builds"));
    check(5, 'the standalone zip', () => {
        const zip = tree(at('standalone')), jar = bytes('assets', jarName);
        const libs = [...zip.keys()].filter(n => n.startsWith('lib/')).sort();
        add(5, 'jar', `the standalone zip: ${jarName}`, sha('sha256', jar), zip.has(jarName) ? sha('sha256', zip.get(jarName)) : 'missing',
            zip.has(jarName) && zip.get(jarName).equals(jar), 'the JAR released beside it');
        const want = text('central.sha1').trim().split('\n').map(l => l.split(/\s+/));
        const named = want.map(([, n]) => 'lib/' + n).sort();
        add(5, 'names', 'the standalone zip: the files of lib/', named.join(', '), libs.join(', '), named.length > 0 && named.join() === libs.join(),
            "the artifactItems of the tag's module pom");
        for (const [digest, name] of want) {
            const got = zip.has('lib/' + name) ? sha('sha1', zip.get('lib/' + name)) : 'missing';
            add(5, name, `the standalone zip: lib/${name}`, digest, got, digest === got, "Maven Central's own sha1 of the file");
            const own = at('jmeter/lib', name);
            if (fs.existsSync(own)) add(5, name, `the standalone zip: lib/${name}`, sha('sha256', fs.readFileSync(own)), zip.has('lib/' + name) ? sha('sha256', zip.get('lib/' + name)) : 'missing',
                zip.has('lib/' + name) && fs.readFileSync(own).equals(zip.get('lib/' + name)), "the same file in JMeter's own lib/");
        }
    });
    check(6, "GitHub's source archive", () => trees(6, 'source', "GitHub's source archive of the tag, every file", 'source', 'tag', 'git archive of the tag'));
    check(7, 'the docs site', () => {
        for (const f of ['report-annotations.schema.json', 'run-data.schema.json']) {
            const want = sha('sha256', bytes('assets', f)), got = sha('sha256', bytes('site', f));
            add(7, f, `the docs site's schema/${f}`, want, got, want === got, 'the release file of the same name (README, "Annotations & Asserts")');
        }
    });

    const jar = () => tree(at('released-jar'));
    check(8, 'NOTICE', () => {
        const files2 = jar(), libraries = bundledLibraries(files2.keys(), dependencyVersions(text('runtime-libraries.txt')),
            files2.get('static/js/echarts.min.js').toString('utf8'));
        const r = noticeProblems(files2.get('META-INF/NOTICE').toString('utf8'), libraries);
        if (!r.listed || libraries.size < 2) throw new Error(`read ${r.listed} rows from NOTICE and ${libraries.size} bundled libraries`);
        add(8, 'NOTICE', "the JAR's META-INF/NOTICE, its table of bundled software", [...libraries].map(l => l.join(' ')).join(', '),
            r.problems.length ? r.problems.join('; ') : 'the same', !r.problems.length, "the build's dependency list, and ECharts' own version string");
    });
    check(9, 'LICENSE', () => {
        const official = licenceTerms(text('jmeter/LICENSE')), own = licenceTerms(jar().get('META-INF/LICENSE').toString('utf8'));
        if (!official || official.length < 1000) throw new Error("JMeter's LICENSE does not hold the licence's terms");
        const d = own ? wordDifferences(own, official) : ['no "END OF TERMS AND CONDITIONS"'];
        add(9, 'LICENSE', "the JAR's META-INF/LICENSE (the repository's LICENSE), its terms word for word", `the ${official.length} words of the Apache License 2.0`,
            d.length ? d.join('; ') : 'the same', !d.length, licence);
    });
    check(10, 'the licence and the notice of each archive', () => {
        for (const [unit, dir] of [['JAR', 'released-jar'], ['standalone zip', 'standalone']]) {
            const names = [...tree(at(dir)).keys()], held = ['LICENSE', 'NOTICE'].filter(f => names.some(n => n === f || n === 'META-INF/' + f));
            add(10, unit, `the ${unit}, a LICENSE and a NOTICE of its own`, 'LICENSE, NOTICE', held.join(', ') || 'neither', held.length === 2,
                'Apache License 2.0, section 4 (a) and (d); each release archive that ships third-party software');
        }
    });
    check(11, 'the licences that ask for their text', () => {
        const parts = [
            ['d3', 'the JAR', 'released-jar', 'static/js/echarts.min.js', ['Mike Bostock', 'Redistributions in binary form must reproduce the above copyright notice'],
                "ECharts 5.5.0's LICENSE, \"Apache ECharts Subcomponents\", and its licenses/LICENSE-d3 (BSD 3-Clause)"],
            // In the same file, under a licence of its own: its header there has the name and a link, not the conditions
            ['ZRender', 'the JAR', 'released-jar', 'static/js/echarts.min.js', ['Baidu Inc.', 'Redistributions in binary form must reproduce the above copyright notice'],
                "ZRender 5.5.0's own LICENSE (BSD 3-Clause), the drawing library inside echarts.min.js"],
            ['SLF4J', 'the standalone zip', 'standalone', 'lib/slf4j-api-1.7.36.jar', ['QOS.ch', 'The above copyright notice and this permission notice shall be'],
                "SLF4J's licence (MIT)"],
        ];
        for (const [unit, archive, dir, because, texts, oracle] of parts) {
            const all = tree(at(dir));
            if (!all.has(because)) throw new Error(`${archive} no longer holds ${because}: does it still ship ${unit}?`);
            const held = filesHolding(all, texts);
            add(11, unit, `${archive}: the copyright line and the conditions of ${unit}, which ${because} holds`, 'a file with both', held.join(', ') || 'no file',
                held.length > 0, oracle);
        }
    });

    const report = (...dir) => JSON.parse(text(...dir, 'web-insight-report.json'));
    const code = (...p) => text(...p).trim();
    check(12, 'a clean JMeter before the exporter line', () => {
        const names = [...tree(at('runs/before')).keys()], dashboard = names.includes('report/index.html');
        const got = `exit ${code('runs/before.exit')}, JMeter's dashboard ${dashboard ? 'written' : 'missing'}, ` +
            (names.some(n => /web-insight/.test(n)) ? 'a Web Insight Report' : 'no Web Insight Report');
        const want = "exit 0, JMeter's dashboard written, no Web Insight Report";
        add(12, 'before', 'jmeter -g with the JAR and without the exporter line (README, step 3)', want, got, want === got, 'README, "Download (recommended)", step 3');
    });
    const built = (n, unit, where, dir, exit, oracle) => {
        const j = report(dir), html = fs.statSync(at(dir, 'web-insight-report.html')).size;
        const got = `exit ${code(exit)}, a page of ${html > 100000 ? 'more' : 'less'} than 100 KB, by version ${j.generator && j.generator.version}`;
        const want = `exit 0, a page of more than 100 KB, by version ${version}`;
        add(n, unit, where, want, got, want === got, oracle);
    };
    /** The referee's verdict (verify-data-integrity.py), and how many comparisons it printed: none is no verdict. */
    const counted = (n, unit, where, name) => {
        const log = text('counts', name + '.log'), exit = code('counts', name + '.exit');
        const rows = fs.existsSync(at('counts', name + '.csv')) ? text('counts', name + '.csv').trim().split('\n').length - 1 : 0;
        if (!rows) throw new Error(`the referee compared nothing for ${name}: ${log.trim().split('\n').pop()}`);
        add(n, unit, where, `${rows} comparisons, 0 failed`, exit === '0' ? `${rows} comparisons, 0 failed` : log.trim().split('\n').slice(-3).join(' | '), exit === '0',
            "JMeter's Aggregate Report, by JMeter's own classes over the run's results file (R07's referee)");
    };
    check(13, 'jmeter -g after the exporter line', () => built(13, 'after', 'jmeter -g by the README on a clean JMeter', 'runs/after/report', 'runs/after.exit', 'README, "Download (recommended)"'));
    check(14, 'the numbers of the -g report', () => counted(14, 'after', "the -g report's totals and Samplers rows", 'after'));
    check(15, 'a listener run', () => {
        built(15, 'listener', 'a listener run on a clean JMeter, the report in the working folder', 'runs/listener', 'runs/listener.exit', 'README, "Where the report goes by default"');
        counted(15, 'listener', "the listener's report's totals and Samplers rows", 'listener');
    });
    const DOCUMENTED = ['app-cpu-max PASS', 'app-mem-max WARN', 'db-connections-p95 FAIL'];
    const bundle = (n, unit, where, dir, exits) => {
        const got = `${exits.map(e => 'exit ' + code(e)).join(', ')}: ${verdicts(report(dir)).join(', ')}`;
        const want = `${exits.map(() => 'exit 0').join(', ')}: ${DOCUMENTED.join(', ')}`;
        add(n, unit, where, want, got, want === got, "the bundle's own README");
    };
    check(16, "the example by its README's three commands", () => bundle(16, 'commands', "the example bundle, its README's three commands", 'example/server-data/report',
        ['runs/example-run.exit', 'runs/example-csv.exit', 'runs/example-report.exit']));
    check(17, "the example's hook", () => bundle(17, 'hook', 'the example bundle, hooks/after-run.sh', 'example/server-data/report-hook', ['runs/example-hook.exit']));
    check(18, "the links of the bundle's pages", () => {
        const names = [...tree(at('released-example')).keys()];
        for (const page of names.filter(n => n.endsWith('.md'))) {
            const body = text('released-example', page);
            // A page whose links all go to the web was read and leads nowhere wrong; an empty one was not a page
            if (!body.trim()) throw new Error(`the example bundle's ${page} is empty`);
            const r = brokenLinks(page, body, names);
            add(18, path.posix.basename(page), `the example bundle's ${page}, its ${r.links} link(s) to other files`, 'each leads to a file of the bundle',
                r.broken.length ? 'leads out of the bundle: ' + r.broken.join(', ') : 'each does', !r.broken.length, 'the files of the released zip');
        }
    });
    check(19, 'java -jar JAR --help', () => {
        const t = text('runs/help.txt');
        const got = `exit ${code('runs/help.exit')}, ${['Options:', 'Exit codes:', `lib/ext/${jarName}`].filter(w => t.includes(w)).join(', ')}`;
        const want = `exit 0, Options:, Exit codes:, lib/ext/${jarName}`;
        add(19, 'help', 'java -jar on the installed JAR with --help', want, got, want === got, 'README, "Running wir-collect from a release"');
    });
    check(20, 'two plugin JARs', () => {
        const t = text('runs/two-jars.txt'), other = 'jmeter-web-insight-report-0.0.1.jar';
        const got = `exit ${code('runs/two-jars.exit')}, names ${[other, jarName].filter(n => t.includes(n)).join(' and ') || 'neither'}`;
        const want = `exit 1, names ${other} and ${jarName}`;
        add(20, 'two', 'java -jar on one of two plugin JARs in lib/ext', want, got, want === got, 'README, "Running wir-collect from a release": refused, naming both');
    });
    check(21, 'the collector', () => {
        const payload = f => { const p = JSON.parse(text('runs/collect', f)); delete p.collectedAt; delete p.collectionId; return JSON.stringify(p); };
        const a = payload('wrapper.json'), b = payload('jar.json');
        const got = `exit ${code('runs/collect-wrapper.exit')}, exit ${code('runs/collect-jar.exit')}, payloads ${a === b ? 'the same' : 'different'}`;
        const want = 'exit 0, exit 0, payloads the same';
        if (!(JSON.parse(a).series || []).length) throw new Error('the payload holds no series');
        add(21, 'collect', 'wir-collect.sh as a lone copy with JMETER_HOME, against java -jar on the JAR', want, got, want === got, 'README, "Running wir-collect from a release"',
            "the payloads' own collectedAt and collectionId left out");
    });
    check(22, 'the standalone zip with no JMeter', () => {
        const j = report('runs/standalone/report');
        const got = `exit ${code('runs/standalone.exit')}, ${j.status}, a ${j.tool && j.tool.name} run`, want = 'exit 0, PASS, a k6 run';
        add(22, 'standalone', "the standalone zip's build-report on the k6 fixture K1, no JMETER_HOME", want, got, want === got, 'Tutorial 17, "With no JMeter installed"; cross-os.yml');
        counted(22, 'standalone', "the k6 report's totals and Samplers rows", 'standalone');
    });
    check(23, 'the build from source', () => {
        const got = ['1', '2'].map(n => `exit ${code(`runs/source-${n}.exit`)}, ${text(`runs/source-${n}.state`).trim().split('\n').join(', ')}`).join('; ');
        const want = ['1', '2'].map(() => `exit 0, ${jarName}, exporter lines: 1`).join('; ');
        add(23, 'source', 'build-and-deploy.sh of the tag into a second clean JMeter, twice', want, got, want === got, 'README, "Build from source"');
    });
    if (docker) {
        check(24, 'the Docker image', () => {
            const t = text('runs/docker-image.txt').trim(), host = text('runs/docker-host.txt').trim();
            const want = `${host}; jmeter; 5.6.3; 21`;
            add(24, 'image', "the image of the tag's docker/Dockerfile.jmeter: platform, user, JMeter, Java", want, t, want === t,
                "Docker's own platform; the Dockerfile; README, \"Requirements\"");
        });
        check(25, 'a run in the container', () => {
            built(25, 'docker', 'a listener run in the container, the released JAR mounted into lib/ext', 'runs/docker', 'runs/docker.exit', "docker/Dockerfile.jmeter's own use in run-docker-tests.sh");
            counted(25, 'docker', "the container's report's totals and Samplers rows", 'docker');
        });
    }
    return lines;
}

// ---------------------------------------------------------------- the command line

function main(argv) {
    const [command, ...rest] = argv;
    if (command === 'digests') {
        for (const a of JSON.parse(fs.readFileSync(rest[0], 'utf8')).assets) console.log(`${a.digest.replace('sha256:', '')}  ${a.name}`);
        return 0;
    }
    if (command !== 'judge') { console.error('usage: release-package.js digests FILE | judge --out DIR --tag vX.Y.Z [--no-docker] [--results FILE]'); return 2; }
    const option = name => { const i = rest.indexOf(name); return i < 0 ? undefined : rest[i + 1]; };
    const out = option('--out'), tag = option('--tag');
    if (!out || !tag) { console.error('release-package.js judge: --out and --tag are needed'); return 2; }
    const startedAt = process.env.STARTED || new Date().toISOString();
    const lines = judge({ out, tag, docker: !rest.includes('--no-docker') });
    const count = s => lines.filter(l => l.status === s).length;
    const unknown = lines.filter(l => l.status === 'fail' && !l.known).length;
    const summary = { type: 'summary', suite: 'wir', scope: `the published release ${tag}`, mission: process.env.MISSION || null, startedAt,
        endedAt: new Date().toISOString(), checks: lines.length, passed: count('pass'), failed: count('fail'), skipped: count('skip'),
        checkerErrors: count('checker-error'), version: process.env.SUITE_COMMIT || null, environment: process.env.ENVIRONMENT || null };
    fs.writeFileSync(option('--results') || path.join(out, 'results.jsonl'), [...lines, summary].map(l => JSON.stringify(l)).join('\n') + '\n');
    for (const l of lines) {
        console.log(`  [${l.status.toUpperCase()}${l.known ? ', known: ' + l.known : ''}] ${l.checkId} ${l.where}`);
        if (l.status !== 'pass') console.log(`          expected ${l.expected}\n          got      ${l.actual}`);
    }
    console.log(`\n  ${lines.length} checks: ${summary.passed} passed, ${summary.failed} failed (${summary.failed - unknown} known), ${summary.checkerErrors} checker errors`);
    return unknown || summary.checkerErrors ? 1 : 0;
}

if (require.main === module) {
    try { process.exitCode = main(process.argv.slice(2)); } catch (e) { console.error(e.stack); process.exitCode = 2; }
}
