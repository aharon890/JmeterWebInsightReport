// Can the tests fail? Coverage and mutation testing of the code that calculates and judges (the master test plan's
// mission M-WIR-SELFTEST-01): which lines and branches the Java tests reach (JaCoCo), and how many small changes of
// the code the tests notice, in Java (PIT) and in the page's own number and judging code (StrykerJS). On demand only:
// it is in no tier, no hook and no workflow, and it is heavy (every thread it is given is busy for minutes).
//
//   node test-plans/scripts/mutation-test.mjs coverage [--out <dir>]
//   node test-plans/scripts/mutation-test.mjs java  [--scope judges|numbers|collect] [--classes <glob>[,<glob>]]
//        [--tests <glob>[,<glob>]] [--threads N] [--unit-size N] [--dry-run] [--out <dir>]
//   node test-plans/scripts/mutation-test.mjs page  [--scope numbers|client-judge|server-judge] [--functions a,b]
//        [--threads N] [--dry-run] [--out <dir>]
//
// Nothing in any pom.xml and nothing in a package.json of the repo: the tools run from the command line, resolved into
// <out>/tools, so the build a user gets is untouched. <out> is test-results/mutation by default (ignored by git).
//
//   coverage  JaCoCo's agent over `mvn test` of both modules, one report over both: core's classes are also reached by
//             the report module's tests (ServerParityTest and MapperParityTest run the shared vectors from there).
//   java      PIT's command-line runner with its JUnit 5 plugin over both modules' test classes together, for the same
//             reason: measured with core's own tests alone, the server judge would look far less tested than it is.
//             It runs in jmeter-web-insight-report/, where both modules' tests find the files they read by path.
//   page      StrykerJS over functions of report.js, named here and found by name, so a function that was renamed or
//             moved fails the run instead of leaving it. Each js-unit test is first run once under V8's coverage; a
//             change is then judged by the tests that run its function, the quick ones first, and a function no test runs
//             is "not reached". Works on a copy of the files the tests read, with its two helpers written beside it and
//             the one speed limit among those tests lifted.
//
// --dry-run counts the changes and tests none of them (java: PIT still runs its tests once, on the unchanged code; page:
// each js-unit test once, and an upper bound of the work: every test of a change's function, as if all survived).
// Writes <out>/<part>[-<scope>]/result.json (scores, and every change no test noticed, with its line) and survivors.md
// (the same as a table to read), beside the tool's own report. Exit 0 when the tool ran (a score is a figure, not a
// verdict), 1 when a tool failed, 2 on a wrong argument. A change stopped by a time limit counts as noticed and is also
// counted on its own: on a busy machine a limit can stop a change that only ran slowly.
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const CORE = path.join(ROOT, 'jmeter-report-core'), REPORT = path.join(ROOT, 'jmeter-web-insight-report');
const BASE = 'com.jmeterwebinsightreport';
const PIT_VERSION = '1.31.0', PIT_JUNIT5_VERSION = '1.2.3', JACOCO_VERSION = '0.8.12', STRYKER_VERSION = '10.2.0';
const MAX_THREADS = 12;

/* The Java code by what it does. A class glob reaches the packages below it, so `leaveOut` cuts those off. */
const JAVA_SCOPES = {
  judges: { classes: ['core.assertion.*', 'core.servermetrics.*', 'report.gate.*', 'report.annotation.AssertionRuleMapper*',
    'report.annotation.LoadValidityMigration*', 'report.annotation.ServerMetricsMapper*'],
    leaveOut: ['core.servermetrics.collect.*', 'core.servermetrics.catalogue.*'] },
  numbers: { classes: ['core.stats.*', 'core.comparison.*', 'core.model.*', 'core.parser.*', 'core.util.FormatUtil*',
    'core.rundata.SampleFeed*', 'core.servermetrics.collect.Coverage*', 'core.servermetrics.collect.Interpolation*',
    'core.servermetrics.collect.Conversion*', 'core.servermetrics.collect.ScrapeIntervals*'], leaveOut: [] },
  collect: { classes: ['core.servermetrics.collect.*', 'core.servermetrics.catalogue.*', 'core.adapter.*', 'core.rundata.*',
    'core.filter.*', 'core.util.*'],
    leaveOut: ['core.servermetrics.collect.Coverage*', 'core.servermetrics.collect.Interpolation*',
      'core.servermetrics.collect.Conversion*', 'core.servermetrics.collect.ScrapeIntervals*', 'core.rundata.SampleFeed*',
      'core.util.FormatUtil*'] }
};
/* Every core test, and the report module's tests that read a verdict, a number or a payload. Left out: the listener,
   the exporter, the file writers and the launchers, which cost seconds a change and test files, not figures; and the
   thousand generated files of RelationsThatAlwaysHoldTest, a check of its own (W16). */
const JAVA_TESTS = ['core.*', 'report.gate.*', 'report.annotation.*', 'report.template.*', 'report.servermetrics.*',
  'report.stats.*', 'GenericJudgingScenariosTest', 'WirCollectTest'];

/* The page's code by what it does: <module>.<function>, `page.` for a function of the script itself, `*` for every
   function of a module. Which js-unit tests judge a change is measured, not listed: the ones that run its function. */
const PAGE_SCOPES = {
  numbers: {
    functions: ['javaText.*', 'digits.*',
      ...['zipTimeSeries', 'aggregateTimeSeries', 'aggOptsForMetric', 'totalRowFigures', 'wholeNumberText', 'twoDecimalsText',
        'sigmaTotalCellTexts', 'formatRate', 'formatApdex', 'connectLatencyBreakdown', 'getMaxFromSeries', 'reportClockParts',
        'makeReportClock', 'formatTime', 'formatTimeRangeFull', 'testSpansMidnight', 'formatElapsed', 'formatClock',
        'formatTimeAxis', 'timeAxisFormatterOver', 'formatMiniTimeAxis', 'formatChartValue', 'formatResponseTime',
        'getResponseTimeUnit', 'makeResponseTimeAxisFormatter', 'formatBytes', 'comparisonFigures', 'comparisonBaseFigures',
        'comparisonStatus', 'pairRateDelta', 'comparisonCrossed', 'changedFigures', 'regressionFigures', 'whatChangedLists',
        'zipElapsed', 'deltaText', 'inlineDelta', 'fmtNum',
        'pad'].map((f) => 'page.' + f),
      ...['decimalsFor', 'formatValue', 'formatActual', 'niceUp', 'niceDown', 'seedBands', 'round2', 'onGrain', 'budgetLabel']
        .map((f) => 'asserts.' + f),
      ...['formatValue', 'formatActual', 'tickScale', 'axisTicker', 'axisTick', 'ownScale', 'formatPercent', 'formatDurationMs',
        'niceStep', 'niceRound', 'roundThreshold', 'fifteenDigits', 'aggregateServerPoints', 'gapUnit', 'bucketServerPoints']
        .map((f) => 'serverKpis.' + f)]
  },
  'client-judge': {
    functions: ['javaRegex', 'compileGlob', 'resolveTarget', 'selectableBase', 'classToken', 'parseQualifiedMetric',
      'selectorProblem', 'parseMetric', 'metricValue', 'selectedErrorValue', 'extraPercentile', 'breaches', 'whyUnusable',
      'unreachableBand', 'javaBand', 'judgeMatch', 'evaluateRule', 'notJudgedResult', 'withResult', 'evaluateAll', 'gateOf',
      'buildRun', 'withExact', 'worstMatch', 'worstOfMatches', 'pointsUp', 'isWorseActual', 'bandFor', 'distance',
      'breachMargin', 'attainmentOf', 'attainmentFor', 'jacksonDouble', 'migrateLoadValidity', 'readTarget', 'refuseBand',
      'bandFromJson', 'bandNumber', 'declaredBand', 'decidingRule', 'verdictsBySampler', 'verdictForSampler']
      .map((f) => 'asserts.' + f)
  },
  'server-judge': {
    functions: ['readExcludeRampUp', 'judgedWindow', 'parseMillis', 'javaNumber', 'formatDuration', 'percentText',
      'parseReducerKind', 'readReducer', 'readBand', 'readLoad', 'flagValue', 'ascending', 'extreme', 'valueAt', 'percentileOf', 'nearestRank',
      'sustained', 'sustainedByScan', 'slopePerMinute', 'reduceOne', 'inWindow', 'reduceAcross', 'javaMeasured', 'worstJudged',
      'loadBlocks', 'notJudged', 'breaches', 'judge', 'readThroughWhenNoData', 'withFigures', 'pooledSpacingCounts',
      'readableSpacing', 'rowSpacing', 'timesInside', 'figuresOf', 'dataFigures', 'figureCoverage', 'belowTheFloor',
      'seriesFigures', 'stepOf', 'windowFor', 'sustainedNeedsWholeSteps', 'measuredSpacing', 'sustainedNeedsWholeSpacing',
      'spansWholeSteps', 'verdictBeforeSeries', 'verdictBeforeLoad', 'instancesInWindow', 'verdictBeforePoints',
      'evaluateOne', 'evaluateKpis', 'judgeBeforeSeries', 'judgeBeforePoints'].map((f) => 'serverKpis.' + f)
  }
};
/* What the js-unit tests that load report.js read, copied for the page part. */
const PAGE_FILES = ['test-plans/js-unit', 'jmeter-web-insight-report/src/main/resources', 'jmeter-report-core/src/main/resources',
  'jmeter-report-core/src/test/resources'];
const REPORT_JS = 'jmeter-web-insight-report/src/main/resources/static/js/report.js';

function usage(message) { console.error(`mutation-test: ${message}`); process.exit(2); }
function fail(message) { console.error(`mutation-test: ${message}`); process.exit(1); }

function readArguments(argv) {
  const o = { part: argv[0], scope: null, classes: null, tests: null, functions: null, threads: 4, unitSize: 10, dryRun: false,
    out: path.join(ROOT, 'test-results', 'mutation') };
  if (!['coverage', 'java', 'page'].includes(o.part)) usage('the first argument is coverage, java or page');
  const list = (v) => v.split(',').map((s) => s.trim()).filter(Boolean);
  for (let i = 1; i < argv.length; i++) {
    const a = argv[i], value = () => { if (i + 1 >= argv.length) usage(`${a} needs a value`); return argv[++i]; };
    if (a === '--scope') o.scope = value();
    else if (a === '--classes' && o.part === 'java') o.classes = list(value());
    else if (a === '--tests' && o.part === 'java') o.tests = list(value());
    else if (a === '--functions' && o.part === 'page') o.functions = list(value());
    else if (a === '--threads') o.threads = Number(value());
    else if (a === '--unit-size' && o.part === 'java') o.unitSize = Number(value());
    else if (a === '--dry-run' && o.part !== 'coverage') o.dryRun = true;
    else if (a === '--out') o.out = path.resolve(value());
    else usage(`unknown argument ${a} for ${o.part}`);
  }
  if (!Number.isInteger(o.threads) || o.threads < 1 || o.threads > MAX_THREADS) usage(`--threads is 1 to ${MAX_THREADS}`);
  if (!Number.isInteger(o.unitSize) || o.unitSize < 1) usage('--unit-size is a whole number above 0');
  const scopes = o.part === 'java' ? JAVA_SCOPES : o.part === 'page' ? PAGE_SCOPES : {};
  if (o.scope && !scopes[o.scope]) usage(`--scope of ${o.part} is one of ${Object.keys(scopes).join(', ') || 'none'}`);
  if (o.part !== 'coverage' && !o.scope) {
    if (!o.classes && !o.functions) usage(`${o.part} needs --scope (${Object.keys(scopes).join(', ')})`
      + (o.part === 'java' ? ' or --classes' : ''));
    if (o.functions) usage('--functions narrows a --scope: name the scope too');
  }
  return o;
}

const seconds = (t0) => ((Date.now() - t0) / 1000).toFixed(0) + ' s';
const pct = (part, whole) => (whole ? Math.round((1000 * part) / whole) / 10 : null);
/* Forward slashes, and a path inside the repo named from its root: nothing written here names this machine. */
const shown = (f) => path.relative(ROOT, f).replace(/\\/g, '/') || '.';

function run(command, args, cwd, what, options = {}) {
  const t0 = Date.now();
  const r = spawnSync(command, args, { cwd, encoding: 'utf8', maxBuffer: 512 * 1024 * 1024, ...options });
  if (r.error || r.status !== 0) {
    fail(`${what} failed (${r.error ? r.error.message : 'exit ' + r.status})\n${(r.stdout || '').slice(-4000)}\n${(r.stderr || '').slice(-3000)}`);
  }
  console.log(`  ${what}: ${seconds(t0)}`);
  return r;
}
/* mvn and npm are .cmd files on Windows, which only a shell runs: every argument is quoted for it. */
function runTool(name, args, cwd, what) {
  const windows = process.platform === 'win32';
  return run(windows ? name + '.cmd' : name, windows ? args.map((a) => `"${a}"`) : args, cwd, what, { shell: windows });
}
const mvn = (args, cwd, what) => runTool('mvn', ['-B', '-q', ...args], cwd, what);
const java = () => (process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', 'java') : 'java');
const readClasspath = (f) => fs.readFileSync(f, 'utf8').trim().split(path.delimiter).filter(Boolean);

/* A classpath of the given Maven coordinates, resolved through a small pom of its own (the project's is not read). */
function toolClasspath(dir, name, coordinates) {
  fs.mkdirSync(dir, { recursive: true });
  const dependencies = coordinates.map(([g, a, v, c]) => `<dependency><groupId>${g}</groupId><artifactId>${a}</artifactId>`
    + `<version>${v}</version>${c ? `<classifier>${c}</classifier>` : ''}</dependency>`).join('');
  fs.writeFileSync(path.join(dir, 'pom.xml'), `<?xml version="1.0" encoding="UTF-8"?>
<!-- Written by test-plans/scripts/mutation-test.mjs: only the classpath of ${name}. -->
<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
<groupId>local.mutation-test</groupId><artifactId>${name}</artifactId><version>1</version><packaging>pom</packaging>
<dependencies>${dependencies}</dependencies></project>
`);
  const file = path.join(dir, 'classpath.txt');
  mvn(['dependency:build-classpath', `-Dmdep.outputFile=${file}`], dir, `${name} resolved`);
  return readClasspath(file);
}

// ---- coverage ------------------------------------------------------------------------------------------------------

function coverage(o) {
  const dir = path.join(o.out, 'coverage');
  fs.rmSync(dir, { recursive: true, force: true });
  fs.mkdirSync(dir, { recursive: true });
  const exec = path.join(dir, 'jacoco.exec');
  mvn([`org.jacoco:jacoco-maven-plugin:${JACOCO_VERSION}:prepare-agent`, 'test', `-Djacoco.destFile=${exec}`, '-Djacoco.append=true'],
    ROOT, 'mvn test of both modules under JaCoCo');
  const cli = toolClasspath(path.join(o.out, 'tools', 'jacoco'), 'jacoco-cli', [['org.jacoco', 'org.jacoco.cli', JACOCO_VERSION]]);
  const classes = [CORE, REPORT].flatMap((m) => ['--classfiles', path.join(m, 'target', 'classes')]);
  const sources = [CORE, REPORT].flatMap((m) => ['--sourcefiles', path.join(m, 'src', 'main', 'java')]);
  run(java(), ['-cp', cli.join(path.delimiter), 'org.jacoco.cli.internal.Main', 'report', exec, ...classes, ...sources,
    '--csv', path.join(dir, 'jacoco.csv'), '--html', path.join(dir, 'html')], ROOT, 'JaCoCo report');
  const rows = fs.readFileSync(path.join(dir, 'jacoco.csv'), 'utf8').trim().split(/\r?\n/).slice(1).map((l) => l.split(','));
  // GROUP,PACKAGE,CLASS,INSTRUCTION_MISSED,INSTRUCTION_COVERED,BRANCH_MISSED,BRANCH_COVERED,LINE_MISSED,LINE_COVERED,...
  const figures = (list) => {
    const sum = (i) => list.reduce((n, c) => n + Number(c[i]), 0);
    return { lines: sum(7) + sum(8), linePct: pct(sum(8), sum(7) + sum(8)), branches: sum(5) + sum(6), branchPct: pct(sum(6), sum(5) + sum(6)) };
  };
  if (!rows.length) fail('JaCoCo reported no class');
  const packageOf = (c) => c[1].replace(BASE + '.', '').replace(BASE, '(root)');
  const packages = {}, classFigures = {};
  for (const p of [...new Set(rows.map(packageOf))].sort()) packages[p] = figures(rows.filter((c) => packageOf(c) === p));
  for (const k of [...new Set(rows.map((c) => packageOf(c) + '.' + c[2].replace(/\..*$/, '')))].sort())
    classFigures[k] = figures(rows.filter((c) => packageOf(c) + '.' + c[2].replace(/\..*$/, '') === k));
  fs.writeFileSync(path.join(dir, 'result.json'), JSON.stringify({ tool: `JaCoCo ${JACOCO_VERSION}`, packages, classes: classFigures }, null, 2) + '\n');
  for (const [p, v] of Object.entries(packages)) console.log(`  ${p}: lines ${v.linePct} %, branches ${v.branchPct} %`);
  console.log(`  written: ${shown(dir)}`);
}

// ---- Java ----------------------------------------------------------------------------------------------------------

function javaMutation(o) {
  const scope = o.scope ? JAVA_SCOPES[o.scope] : { classes: [], leaveOut: [] };
  const dir = path.join(o.out, 'java-' + (o.scope || 'classes') + (o.dryRun ? '-dry-run' : ''));
  fs.rmSync(dir, { recursive: true, force: true });
  fs.mkdirSync(dir, { recursive: true });
  const cpFile = path.join(dir, 'test-classpath.txt');
  // Both modules in one reactor: the report module's classpath names core's target/classes, never an installed jar.
  mvn(['test-compile', 'dependency:build-classpath', '-Dmdep.includeScope=test', `-Dmdep.outputFile=${cpFile}`], ROOT, 'test classes and their classpath');
  const dependencies = readClasspath(cpFile).filter((f) => !/[\\/]jmeter-report-core[\\/]target[\\/]/.test(f) && !/jmeter-report-core-[^\\/]*\.jar$/.test(f));
  const engine = dependencies.map((f) => /junit-platform-engine-([0-9.]+)\.jar$/.exec(f)).find(Boolean);
  if (!engine) fail('no junit-platform-engine on the test classpath');
  // The JUnit Platform launcher must be of the project's own platform version (pitest-junit5-plugin brings none).
  const tool = toolClasspath(path.join(o.out, 'tools', 'pit'), 'pit', [['org.pitest', 'pitest-command-line', PIT_VERSION],
    ['org.pitest', 'pitest-html-report', PIT_VERSION], ['org.pitest', 'pitest-junit5-plugin', PIT_JUNIT5_VERSION],
    ['org.junit.platform', 'junit-platform-launcher', engine[1]]]);
  const code = [CORE, REPORT].map((m) => path.join(m, 'target', 'classes'));
  const tests = [CORE, REPORT].map((m) => path.join(m, 'target', 'test-classes'));
  const pitClasspath = path.join(dir, 'pit-classpath.txt');
  fs.writeFileSync(pitClasspath, [...code, ...tests, ...dependencies, ...tool.filter((f) => /junit-platform-launcher/.test(f))].join('\n') + '\n');
  const full = (globs) => globs.map((g) => `${BASE}.${g}`).join(',');
  const report = path.join(dir, 'pit');
  const args = ['-Duser.timezone=UTC', '-cp', tool.join(path.delimiter), 'org.pitest.mutationtest.commandline.MutationCoverageReport',
    '--reportDir', report, '--targetClasses', full(o.classes || scope.classes), '--targetTests', full(o.tests || JAVA_TESTS),
    ...(scope.leaveOut.length && !o.classes ? ['--excludedClasses', full(scope.leaveOut)] : []),
    '--sourceDirs', [CORE, REPORT].map((m) => path.join(m, 'src', 'main', 'java')).join(','), '--classPathFile', pitClasspath,
    '--mutableCodePaths', code.join(','), '--threads', String(o.threads), '--mutationUnitSize', String(o.unitSize),
    '--outputFormats', 'XML,HTML', '--timestampedReports=false', '--mutators', 'DEFAULTS', '--timeoutConst', '10000',
    '--jvmArgs', '-Duser.timezone=UTC,-Djava.awt.headless=true', ...(o.dryRun ? ['--dryRun=true'] : [])];
  const t0 = Date.now();
  const r = spawnSync(java(), args, { cwd: REPORT, encoding: 'utf8', maxBuffer: 512 * 1024 * 1024 });
  fs.writeFileSync(path.join(dir, 'console.txt'), (r.stdout || '') + (r.stderr || ''));
  if (r.status !== 0) fail(`PIT failed (exit ${r.status}); see ${shown(path.join(dir, 'console.txt'))}\n${((r.stdout || '') + (r.stderr || '')).slice(-3000)}`);
  console.log(`  PIT ${PIT_VERSION}, ${o.threads} thread(s): ${seconds(t0)}`);
  const xml = fs.readFileSync(path.join(report, 'mutations.xml'), 'utf8');
  const text = (s) => s.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&#(\d+);/g, (_, n) => String.fromCharCode(n)).replace(/&amp;/g, '&');
  const tag = (m, t) => { const x = new RegExp(`<${t}>([\\s\\S]*?)</${t}>`).exec(m); return x ? text(x[1]) : null; };
  const status = { KILLED: 'noticed', TIMED_OUT: 'noticed', MEMORY_ERROR: 'noticed', RUN_ERROR: 'noticed', SURVIVED: 'survived', NO_COVERAGE: 'not reached' };
  const stopped = { TIMED_OUT: 'a time limit', MEMORY_ERROR: 'out of memory', RUN_ERROR: 'the JVM ended' };
  const said = (m) => /status='([A-Z_]+)'/.exec(m[1])[1];
  const changes = [...xml.matchAll(/<mutation ([^>]*)>([\s\S]*?)<\/mutation>/g)].map((m) => ({
    state: status[said(m)] || 'not run', where: tag(m[2], 'mutatedClass').replace(BASE + '.', ''),
    group: tag(m[2], 'mutatedClass').replace(BASE + '.', '').replace(/\$.*$/, ''), method: text(tag(m[2], 'mutatedMethod')),
    line: Number(tag(m[2], 'lineNumber')), kind: (tag(m[2], 'mutator') || '').replace(/^.*\./, '').replace(/Mutator$/, ''),
    what: tag(m[2], 'description'), by: stopped[said(m)] || (tag(m[2], 'killingTest') || '').replace(/^.*\[class:([^\]]+)\].*?\[(?:method|test-template):([^\]]+)\].*$/, '$1.$2') }));
  summarise(o, dir, `PIT ${PIT_VERSION}, mutators DEFAULTS`, changes);
}

// ---- the page ------------------------------------------------------------------------------------------------------

/* The line ranges of the scope's functions, read from the script itself. */
function pageFunctions(requireTool, source, wanted) {
  const { parse } = requireTool('@babel/parser');
  const traverse = requireTool('@babel/traverse').default;
  const found = new Map();
  traverse(parse(source, { sourceType: 'script' }), {
    FunctionDeclaration(at) {
      let depth = 0, module = 'page';
      for (let up = at.parentPath; up; up = up.parentPath) {
        if (up.isFunction()) depth++;
        if (up.isAssignmentExpression()) { const m = /^WIR\.(\w+)$/.exec(up.get('left').toString()); if (m) module = m[1]; }
      }
      if (depth !== (module === 'page' ? 0 : 1)) return;
      const name = `${module}.${at.node.id.name}`;
      found.set(name, [...(found.get(name) || []), { name, from: at.node.loc.start.line, to: at.node.loc.end.line }]);
    }
  });
  return wanted.flatMap((w) => {
    const hit = w.endsWith('.*') ? [...found.values()].flat().filter((f) => f.name.startsWith(w.slice(0, -1))) : found.get(w) || [];
    if (!hit.length) fail(`report.js has no function ${w}: it was renamed or moved, so the scope in this file needs its new name`);
    if (!w.endsWith('.*') && hit.length > 1) fail(`report.js has ${hit.length} functions ${w}`);
    return hit;
  }).sort((a, b) => a.from - b.from);
}

/* A test that judges its own elapsed time fails on the prepared script, which is slower, and would call a slower change
   noticed. Its limit is lifted in the copy; a clock reading of another shape stops the run, to be looked at here. */
function liftTimeLimits(dir) {
  for (const f of fs.readdirSync(dir).filter((x) => x.endsWith('.js'))) {
    const file = path.join(dir, f), text = fs.readFileSync(file, 'utf8');
    if (!/\b(Date\.now|performance\.now|process\.hrtime)\b/.test(text)) continue;
    const lifted = text.replace(/assert\.ok\(elapsed < \d+,/g, 'assert.ok(elapsed >= 0,');
    if (lifted === text) fail(`${f} reads the clock in a way this tool does not know: see liftTimeLimits`);
    fs.writeFileSync(file, lifted);
  }
}

/* Which js-unit tests run each function, the quick ones first: V8's own coverage of one run of each test. */
function testsOf(project, functions) {
  const t0 = Date.now(), dir = path.join(project, 'test-plans', 'js-unit'), cov = path.join(project, 'coverage-of-one-test');
  const tests = Object.fromEntries(functions.map((f) => [f.name, []]));
  const source = fs.readFileSync(path.join(project, REPORT_JS), 'utf8');
  const ends = [...source.matchAll(/\n/g)].map((m) => m.index);
  const lineOf = (offset) => { let a = 0, b = ends.length; while (a < b) { const m = (a + b) >> 1; if (ends[m] < offset) a = m + 1; else b = m; } return a + 1; };
  const files = fs.readdirSync(dir).filter((f) => f.endsWith('.test.js') && /require\('\.\/harness'\)/.test(fs.readFileSync(path.join(dir, f), 'utf8')));
  for (const f of files) {
    fs.rmSync(cov, { recursive: true, force: true });
    const t1 = Date.now();
    const r = spawnSync(process.execPath, [path.join(dir, f)], { cwd: project, encoding: 'utf8', maxBuffer: 256 * 1024 * 1024, env: { ...process.env, NODE_V8_COVERAGE: cov, TZ: 'UTC' } });
    const ms = Date.now() - t1;
    if (r.status !== 0) fail(`${f} fails on the unchanged page in the tool's copy (a file it reads that is not in PAGE_FILES?)\n${(r.stdout || '').slice(-1500)}${(r.stderr || '').slice(-1500)}`);
    const ran = new Set();
    for (const c of fs.existsSync(cov) ? fs.readdirSync(cov) : [])
      for (const s of JSON.parse(fs.readFileSync(path.join(cov, c), 'utf8')).result.filter((x) => x.url.endsWith('report.js')))
        for (const g of s.functions) if (g.functionName && g.ranges[0].count > 0) ran.add(g.functionName + ':' + lineOf(g.ranges[0].startOffset));
    for (const g of functions) if (ran.has(g.name.split('.')[1] + ':' + g.from)) tests[g.name].push({ test: f, ms });
  }
  fs.rmSync(cov, { recursive: true, force: true });
  for (const k of Object.keys(tests)) tests[k].sort((a, b) => a.ms - b.ms);
  const none = Object.keys(tests).filter((k) => !tests[k].length);
  if (none.length === functions.length) fail('no js-unit test runs any function of the scope: the coverage step read nothing');
  console.log(`  which test runs what: ${files.length} tests, ${seconds(t0)}; ${functions.length - none.length} of ${functions.length} functions are run by one`
    + (none.length ? `\n  run by none: ${none.join(', ')}` : ''));
  return tests;
}

/* Stryker names the change to switch on in an environment variable, which its code reads through `process`. The harness
   loads report.js in a context of its own that has no `process`: handed in here, on the way in, so that the harness
   stays as it is. */
const VM_SWITCH = `'use strict';
const vm = require('vm');
const own = vm.createContext;
vm.createContext = function (sandbox, ...rest) {
  const id = process.env.__STRYKER_ACTIVE_MUTANT__;
  if (sandbox && id !== undefined && !('process' in sandbox)) sandbox.process = { env: { __STRYKER_ACTIVE_MUTANT__: id } };
  return own.call(this, sandbox, ...rest);
};
`;

/* What Stryker runs. With no change switched on (its first run): writes down which function each change is in, and runs
   every test of the scope once on the prepared script (not in a dry run, which only counts). With one on: the tests that run its function, one after another,
   until one fails or takes twenty times its usual time (a change that never ends). */
const RUN_TESTS = `'use strict';
const fs = require('fs'), path = require('path'), { spawnSync } = require('child_process');
const id = process.env.__STRYKER_ACTIVE_MUTANT__;
const tests = JSON.parse(fs.readFileSync(path.join(__dirname, 'tests-by-function.json'), 'utf8'));
const where = @WHERE@;
let list;
if (id === undefined) {
  const tool = require('module').createRequire(@TOOL@);
  const ast = tool('@babel/parser').parse(fs.readFileSync(path.join(__dirname, @SCRIPT@), 'utf8'), { sourceType: 'script' });
  const of = {};
  tool('@babel/traverse').default(ast, {
    CallExpression(at) {
      if (at.node.callee.name !== 'stryMutAct_9fa48') return;
      let module = 'page', top = null;
      for (let up = at.parentPath; up; up = up.parentPath) {
        if (up.isFunctionDeclaration()) top = [up.node.id.name, top];
        if (up.isAssignmentExpression()) { const m = /^WIR\\.(\\w+)$/.exec(up.get('left').toString()); if (m) module = m[1]; }
      }
      while (top && !tests[module + '.' + top[0]] && top[1]) top = top[1];
      if (top) of[at.node.arguments[0].value] = module + '.' + top[0];
    }
  });
  fs.writeFileSync(where, JSON.stringify(of));
  if (process.argv[2] === 'count') process.exit(0);
  const all = new Map();
  for (const l of Object.values(tests)) for (const t of l) all.set(t.test, t);
  list = [...all.values()].sort((a, b) => a.ms - b.ms);
} else {
  const name = JSON.parse(fs.readFileSync(where, 'utf8'))[id];
  if (!name || !tests[name]) { console.log('no function known for change ' + id); process.exit(3); }
  list = tests[name];
}
for (const t of list) {
  const r = spawnSync(process.execPath, ['-r', './vm-switch.cjs', 'test-plans/js-unit/' + t.test],
    { cwd: __dirname, encoding: 'utf8', maxBuffer: 256 * 1024 * 1024, timeout: id === undefined ? 0 : 10000 + 20 * t.ms });
  if (r.status !== 0) {
    console.log('FAILED in ' + t.test + (r.status === null ? ' (never ended)' : '') + '\\n'
      + (r.stdout || '').split('\\n').filter((l) => /FAIL|^ {7}/.test(l)).slice(0, 4).join('\\n') + (r.stderr || '').slice(0, 600));
    process.exit(1);
  }
}
`;

function pageMutation(o) {
  const scope = PAGE_SCOPES[o.scope];
  const wanted = o.functions || scope.functions;
  const tool = path.join(o.out, 'tools', 'stryker'), dir = path.join(o.out, 'page-' + o.scope + (o.dryRun ? '-dry-run' : ''));
  fs.mkdirSync(tool, { recursive: true });
  const installed = path.join(tool, 'node_modules', '@stryker-mutator', 'core', 'package.json');
  if (!fs.existsSync(installed) || JSON.parse(fs.readFileSync(installed, 'utf8')).version !== STRYKER_VERSION) {
    fs.writeFileSync(path.join(tool, 'package.json'), JSON.stringify({ name: 'stryker-tool', private: true, version: '1.0.0' }) + '\n');
    runTool('npm', ['install', '--no-audit', '--no-fund', '--loglevel=error', `@stryker-mutator/core@${STRYKER_VERSION}`], tool, `StrykerJS ${STRYKER_VERSION} installed`);
  }
  const requireTool = createRequire(installed);
  // A copy to work on, inside the tool's folder so that Stryker is found from it: the repo's files are only read.
  const project = path.join(tool, 'project-' + o.scope);
  fs.rmSync(project, { recursive: true, force: true });
  fs.rmSync(dir, { recursive: true, force: true });
  // Gone when the tool ends, however it ends: it holds the report's template, and offline-print.spec.ts (WIR-W22-001) reads
  // every page under test-results/ as a report that was built.
  process.on('exit', () => fs.rmSync(project, { recursive: true, force: true, maxRetries: 5 }));
  fs.mkdirSync(dir, { recursive: true });
  for (const f of PAGE_FILES) fs.cpSync(path.join(ROOT, f), path.join(project, f), { recursive: true });
  liftTimeLimits(path.join(project, 'test-plans', 'js-unit'));
  fs.writeFileSync(path.join(project, 'package.json'), JSON.stringify({ name: 'page-under-test', private: true, version: '1.0.0' }) + '\n');
  const functions = pageFunctions(requireTool, fs.readFileSync(path.join(project, REPORT_JS), 'utf8'), wanted);
  const tests = testsOf(project, functions), functionOfChange = path.join(project, 'function-of-change.json');
  fs.writeFileSync(path.join(project, 'tests-by-function.json'), JSON.stringify(tests, null, 1) + '\n');
  fs.writeFileSync(path.join(project, 'vm-switch.cjs'), VM_SWITCH);
  fs.writeFileSync(path.join(project, 'run-tests.cjs'), RUN_TESTS.replace('@TOOL@', JSON.stringify(installed)).replace('@SCRIPT@', JSON.stringify(REPORT_JS))
    .replace('@WHERE@', JSON.stringify(functionOfChange)));
  // No string changes, as PIT makes none in Java: a changed sentence is no wrong number, and there are thousands.
  fs.writeFileSync(path.join(project, 'stryker.conf.json'), JSON.stringify({
    testRunner: 'command', commandRunner: { command: 'node run-tests.cjs' + (o.dryRun ? ' count' : '') }, mutate: functions.map((f) => `${REPORT_JS}:${f.from}-${f.to}`),
    mutator: { excludedMutations: ['StringLiteral'] }, concurrency: o.threads, coverageAnalysis: 'off', checkers: [], plugins: [],
    reporters: ['json', 'html', 'clear-text'], jsonReporter: { fileName: 'reports/mutation.json' }, htmlReporter: { fileName: 'reports/mutation.html' },
    clearTextReporter: { allowColor: false, logTests: false, reportTests: false, reportMutants: false }, allowConsoleColors: false,
    tempDirName: '.stryker-tmp', timeoutMS: 60000, dryRunTimeoutMinutes: 15, disableTypeChecks: false, allowEmpty: false }, null, 2) + '\n');
  const t0 = Date.now();
  const r = spawnSync(process.execPath, [path.join(path.dirname(installed), 'bin', 'stryker.js'), 'run', 'stryker.conf.json',
    ...(o.dryRun ? ['--dryRunOnly'] : [])], { cwd: project, encoding: 'utf8', maxBuffer: 512 * 1024 * 1024, env: { ...process.env, TZ: 'UTC' } });
  fs.writeFileSync(path.join(dir, 'console.txt'), (r.stdout || '') + (r.stderr || ''));
  if (r.status !== 0) fail(`StrykerJS failed (exit ${r.status}); see ${shown(path.join(dir, 'console.txt'))}\n${((r.stdout || '') + (r.stderr || '')).slice(-3000)}`);
  console.log(`  StrykerJS ${STRYKER_VERSION}, ${o.threads} thread(s): ${seconds(t0)}, ${functions.length} functions, ${functions.reduce((n, f) => n + f.to - f.from + 1, 0)} lines`);
  if (o.dryRun) {
    // Stryker's own count holds the string changes it then leaves out; this one is of the changes it would test.
    const of = Object.values(JSON.parse(fs.readFileSync(functionOfChange, 'utf8')));
    const work = of.reduce((n, name) => n + tests[name].reduce((ms, t) => ms + t.ms, 0), 0);
    const counts = Object.fromEntries(functions.map((g) => [g.name, of.filter((n) => n === g.name).length]));
    fs.writeFileSync(path.join(dir, 'result.json'), JSON.stringify({ tool: `StrykerJS ${STRYKER_VERSION}, no string changes`, scope: o.scope,
      changes: of.length, inFunctionsNoTestRuns: of.filter((n) => !tests[n].length).length, testMinutesAtMost: Math.round(work / 6000) / 10, functions: counts }, null, 2) + '\n');
    console.log(`  dry run: ${of.length} changes to test (${of.filter((n) => !tests[n].length).length} in functions no test runs), none tested; at most ${(work / 60000).toFixed(1)} minutes of tests`);
    return;
  }
  fs.cpSync(path.join(project, 'reports'), path.join(dir, 'stryker'), { recursive: true });
  const reported = JSON.parse(fs.readFileSync(path.join(dir, 'stryker', 'mutation.json'), 'utf8'));
  const [file] = Object.values(reported.files);
  const lines = file.source.split('\n');
  const original = (l) => (l.start.line === l.end.line ? lines[l.start.line - 1].slice(l.start.column - 1, l.end.column - 1)
    : lines[l.start.line - 1].slice(l.start.column - 1) + ' ...').trim();
  const status = { Killed: 'noticed', Timeout: 'noticed', RuntimeError: 'noticed', Survived: 'survived', NoCoverage: 'not reached' };
  const changes = file.mutants.filter((m) => m.status !== 'Ignored').map((m) => {
    const f = functions.find((x) => m.location.start.line >= x.from && m.location.start.line <= x.to);
    const reached = tests[f.name].length > 0;
    return { state: m.status === 'Survived' && !reached ? 'not reached' : status[m.status] || 'not run', where: f.name, group: f.name.split('.')[0], method: f.name.split('.')[1], line: m.location.start.line,
      kind: m.mutatorName, what: `${original(m.location)} -> ${m.replacement}`.replace(/\s+/g, ' ').slice(0, 200),
      by: m.status === 'Timeout' || /\(never ended\)/.test(m.statusReason || '') ? 'a time limit' : (/FAILED in (\S+)/.exec(m.statusReason || '') || [])[1] || '' };
  });
  summarise(o, dir, `StrykerJS ${STRYKER_VERSION}, no string changes`, changes);
}

// ---- both ----------------------------------------------------------------------------------------------------------

function summarise(o, dir, tool, changes) {
  if (!changes.length) fail('the tool reported no change of the code: the scope matched nothing');
  const score = (list) => {
    const n = (s) => list.filter((c) => c.state === s).length;
    return { changes: list.length, noticed: n('noticed'), survived: n('survived'), notReached: n('not reached'), notRun: n('not run'),
      byTimeLimit: list.filter((c) => c.by === 'a time limit').length, scorePct: o.dryRun ? null : pct(n('noticed'), list.length) };
  };
  const by = (key) => Object.fromEntries([...new Set(changes.map((c) => c[key]))].sort().map((k) => [k, score(changes.filter((c) => c[key] === k))]));
  const left = changes.filter((c) => c.state === 'survived' || c.state === 'not reached')
    .sort((a, b) => a.group.localeCompare(b.group) || a.line - b.line || a.kind.localeCompare(b.kind));
  const noticedBy = {};
  for (const c of changes.filter((x) => x.state === 'noticed')) noticedBy[c.by || '?'] = (noticedBy[c.by || '?'] || 0) + 1;
  fs.writeFileSync(path.join(dir, 'result.json'), JSON.stringify({ tool, scope: o.scope || o.classes, threads: o.threads, all: score(changes),
    groups: by('group'), functions: o.part === 'page' ? by('where') : undefined, noticedBy,
    stoppedByTimeLimit: changes.filter((c) => c.by === 'a time limit'), left }, null, 2) + '\n');
  const cell = (s) => String(s).replace(/[\\|]/g, '\\$&'); // a backslash too, or the text \| would end its cell
  fs.writeFileSync(path.join(dir, 'survivors.md'), ['| Where | Line | Method | Kind | State | What changed |', '|---|---|---|---|---|---|',
    ...left.map((c) => `| ${cell(c.group)} | ${c.line} | ${cell(c.method)} | ${c.kind} | ${c.state} | \`${cell(c.what)}\` |`)].join('\n') + '\n');
  if (o.dryRun) console.log(`  dry run: ${changes.length} changes to test, none tested`);
  else for (const [g, s] of [...Object.entries(by('group')), ['all', score(changes)]])
    console.log(`  ${g}: ${s.noticed} of ${s.changes} noticed (${s.scorePct} %), ${s.survived} survived, ${s.notReached} not reached${s.byTimeLimit ? `, ${s.byTimeLimit} of the noticed by a time limit` : ''}${s.notRun ? `, ${s.notRun} not run` : ''}`);
  console.log(`  written: ${shown(dir)}`);
}

const o = readArguments(process.argv.slice(2));
fs.mkdirSync(o.out, { recursive: true });
console.log(`mutation-test: ${o.part}${o.scope ? ' ' + o.scope : ''}${o.dryRun ? ' (dry run)' : ''}`);
({ coverage, java: javaMutation, page: pageMutation })[o.part](o);

// made with love for performance testing
