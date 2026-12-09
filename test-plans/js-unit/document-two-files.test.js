/**
 * Spec 005, iteration 1b: a run that read its server asserts from a file of their own saves each file on its own —
 * the Asserts tab the client file, the Server tab the server file — driven through the page's own lifecycle
 * (harness.loadReportPage), with no browser.
 *
 * The mode comes from Java's chartData.assertsFiles alone. A page without it is a one-file run, and every answer must
 * then be today's byte for byte: WIR is public, and its users have combined files.
 */
'use strict';

const assert = require('assert');
const { loadReportPage, pageWords } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const own = (o, k) => Object.prototype.hasOwnProperty.call(o, k);

const DOCUMENT = {
    $schema: 'https://example.test/client.schema.json',
    version: '1.0',
    testNotes: 'checkout notes',
    assertions: [],
    timelineMarkers: [{ timestamp: 1, label: 'deploy' }],
    'x-team': 'perf',
    serverMetrics: {
        components: { db: { type: 'custom' } },
        asserts: [{ id: 'up', component: 'db', query: 'up', reduce: { kind: 'max' }, fail: { gt: 1 } }]
    }
};

function chartData(assertsFiles) {
    const data = {
        runId: 'document-two-files',
        annotationsDocument: JSON.parse(JSON.stringify(DOCUMENT)),
        samplers: [],
        overall: { totalSamples: 0 },
        serverKpis: [{ id: 'up', status: 'PASS' }],
        serverFindings: []
    };
    if (assertsFiles !== undefined) data.assertsFiles = assertsFiles;
    return data;
}

function files(extra) {
    return Object.assign({
        annotationsFile: 'checkout.json',
        serverAssertsFile: 'checkout-server.json',
        serverFileKeys: { _comment: 'kafka and db budgets', version: '1.0' },
        serverSaveRefusal: null,
        annotationsSaveRefusal: null
    }, extra || {});
}

function page(assertsFiles, toasts) {
    const WIR = loadReportPage(chartData(assertsFiles), undefined, toasts ? { toasts } : undefined);
    WIR.document.start();
    return WIR;
}

test('a one-file page saves the one combined file from both tabs, exactly as before', () => {
    const WIR = page(undefined);
    assert.strictEqual(WIR.document.files(), null);
    assert.strictEqual(WIR.document.fileName('client'), 'report-annotations.json');
    assert.strictEqual(WIR.document.fileName('server'), 'report-annotations.json');
    assert.strictEqual(WIR.document.fileText('client'), WIR.document.text());
    assert.strictEqual(WIR.document.fileText('server'), WIR.document.text(),
        'a Server-tab Download on a one-file run still writes the whole file');
    assert.strictEqual(WIR.document.fileRefusal('client'), WIR.document.downloadRefusal());
    assert.strictEqual(WIR.document.fileRefusal('server'), WIR.document.downloadRefusal());
    assert.strictEqual(WIR.document.savedToast('server'), 'Downloaded report-annotations.json — put it in the '
        + 'report’s output directory, or pass -Jwebinsight.report.annotations=<path>');
});

test('the client file of a two-file run is the document without serverMetrics, every other key kept', () => {
    const WIR = page(files());
    const client = JSON.parse(WIR.document.fileText('client'));
    const whole = JSON.parse(WIR.document.text());
    assert.ok(!own(client, 'serverMetrics'),
        'a serverMetrics block in the client file makes the next run refuse the server side');
    Object.keys(whole).filter((k) => k !== 'serverMetrics').forEach((k) => {
        assert.deepStrictEqual(client[k], whole[k], k + ' lives in the client file');
    });
    assert.strictEqual(Object.keys(client)[0], '$schema');
    assert.strictEqual(WIR.document.fileName('client'), 'report-annotations.json');
});

test('the server file of a two-file run is $schema, its own keys in order, then serverMetrics — nothing of the client\'s', () => {
    const WIR = page(files());
    const server = JSON.parse(WIR.document.fileText('server'));
    assert.deepStrictEqual(Object.keys(server), ['$schema', '_comment', 'version', 'serverMetrics']);
    assert.strictEqual(server._comment, 'kafka and db budgets', 'the server file\'s own keys ride back verbatim');
    assert.deepStrictEqual(server.serverMetrics, JSON.parse(WIR.document.text()).serverMetrics);
    assert.strictEqual(server.$schema,
        'https://aharon890.github.io/JmeterWebInsightReport/schema/report-annotations.schema.json',
        'a server file with no $schema gets the schema, as the client file always does');
    assert.strictEqual(WIR.document.fileName('server'), 'server-asserts.json');
});

test('a server file\'s own $schema is kept, first', () => {
    const WIR = page(files({ serverFileKeys: { _comment: 'c', $schema: 'own.schema.json' } }));
    const server = JSON.parse(WIR.document.fileText('server'));
    assert.deepStrictEqual(Object.keys(server), ['$schema', '_comment', 'serverMetrics']);
    assert.strictEqual(server.$schema, 'own.schema.json');
});

test('every top-level key lands in exactly one of the two files ($schema aside, which each file writes)', () => {
    const WIR = page(files({ serverFileKeys: {} }));
    const client = JSON.parse(WIR.document.fileText('client'));
    const server = JSON.parse(WIR.document.fileText('server'));
    Object.keys(JSON.parse(WIR.document.text())).filter((k) => k !== '$schema').forEach((k) => {
        assert.strictEqual(Number(own(client, k)) + Number(own(server, k)), 1, k + ' is in one file');
    });
});

test('a server edit counts on the server file and nothing on the client file', () => {
    const WIR = page(files());
    const edited = JSON.parse(WIR.document.text());
    edited.serverMetrics.asserts[0].fail = { gt: 2 };
    assert.strictEqual(WIR.document.replace(edited, 'edit'), null);
    assert.ok(WIR.document.fileCount('server') >= 1, 'the server file has an unsaved change');
    assert.strictEqual(WIR.document.fileCount('client'), 0, 'the client file has none');
    assert.strictEqual(WIR.document.count(), WIR.document.fileCount('server'), 'the whole is the sum of the parts');
});

test('a client edit — a key no slice owns, a marker — counts on the client file and nothing on the server file', () => {
    const WIR = page(files());
    const edited = JSON.parse(WIR.document.text());
    edited.timelineMarkers = [{ timestamp: 2, label: 'rollback' }];
    assert.strictEqual(WIR.document.replace(edited, 'edit'), null);
    assert.ok(WIR.document.fileCount('client') >= 1);
    assert.strictEqual(WIR.document.fileCount('server'), 0);
});

test('a one-file page counts the whole document on both tabs, as before', () => {
    const WIR = page(undefined);
    const edited = JSON.parse(WIR.document.text());
    edited.serverMetrics.asserts[0].fail = { gt: 2 };
    WIR.document.replace(edited, 'edit');
    assert.ok(WIR.document.count() >= 1);
    assert.strictEqual(WIR.document.fileCount('client'), WIR.document.count());
    assert.strictEqual(WIR.document.fileCount('server'), WIR.document.count());
});

test('a server file the run could not read turns its Download off, naming why, and leaves the client file\'s on', () => {
    const why = 'This run could not read the server asserts file checkout-server.json, so this page does not hold'
        + ' what it declares, and a file saved from here would replace it. Fix checkout-server.json and build the'
        + ' report again.';
    const WIR = page(files({ serverSaveRefusal: why }));
    assert.strictEqual(WIR.document.fileRefusal('server'), 'Download of server-asserts.json is off on this page. ' + why);
    assert.strictEqual(WIR.document.fileRefusal('client'), null);
});

test('a server block left in the annotations file turns only the client Download off (A29)', () => {
    // The server file wins (2026-12-09): the page holds all it declares, and the annotations file's old block, which
    // the run did not read, would be dropped by a client Download.
    const why = 'The annotations file checkout.json still holds a serverMetrics block, which this run did not read:'
        + ' the server asserts file checkout-server.json is given. Saving from here would drop that block, so remove'
        + ' it from checkout.json by hand and build the report again.';
    const WIR = page(files({ annotationsSaveRefusal: why }));
    assert.strictEqual(WIR.document.fileRefusal('client'), 'Download of report-annotations.json is off on this page. '
        + why);
    assert.strictEqual(WIR.document.fileRefusal('server'), null);
});

test('the toast after each Download names the run\'s file to replace and the property that reads it', () => {
    const WIR = page(files());
    assert.strictEqual(WIR.document.savedToast('server'), 'Downloaded server-asserts.json, the server asserts — '
        + 'save it over checkout-server.json, the server asserts file this run read, or pass '
        + '-Jwebinsight.report.serverasserts=<path>');
    assert.ok(WIR.document.savedToast('client').startsWith('Downloaded report-annotations.json, the client asserts'
        + ' — save it over checkout.json, the annotations file this run read'));
    const noClient = page(files({ annotationsFile: null }));
    assert.ok(noClient.document.savedToast('client').includes('save it over the annotations file,'));
});

test('Copy file on a two-file page copies the client file the Asserts tab\'s Download writes', () => {
    // The clipboard is the same file by hand: copyDocument copies fileText('client'), never the whole document.
    const WIR = page(files());
    assert.ok(!own(JSON.parse(WIR.document.fileText('client')), 'serverMetrics'));
});

test('the route to a report with server data names the server asserts file on a two-file run, for every tool', () => {
    for (const tool of ['jmeter', 'k6', 'other']) {
        const route = pageWords(tool).serverFinishRoute;
        assert.strictEqual(page(undefined).serverKpis._finishRoute(route), route,
            tool + ': a one-file run\'s route is the words table\'s, unchanged');
        const two = page(files()).serverKpis._finishRoute(route);
        assert.notStrictEqual(two, route, tool + ': the words table\'s route no longer holds the anchor 1b adds to');
        assert.ok(two.includes(tool === 'jmeter' ? '<code>webinsight.report.serverasserts</code>' : '--serverasserts'),
            tool + ': ' + two);
    }
});

let failed = 0;
for (const t of tests) {
    try {
        t.fn();
        console.log('  ok   ' + t.name);
    } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name + '\n       ' + (e && e.message ? e.message : e));
    }
}
console.log((tests.length - failed) + '/' + tests.length + ' document-two-files tests passed');
process.exit(failed ? 1 : 0);
