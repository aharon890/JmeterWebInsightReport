/**
 * Spec 010: the catalogue's rate window follows the scrape interval. Every `[1m]` of the type files is
 * `${rateWindow}`, which Java (CatalogueMetric.identity, ServerMetricsMapper) and the page (catalogueIdentity,
 * kpiFromJson) fill from one value: the window the collection used, which the payload records as `rateWindow`
 * only when it is not 1m, and which the page reads from its copy, `chartData.serverMetrics.rateWindow`.
 *
 * The default fill is held to the same snapshot CatalogueTest holds Java to: every metric's identity as 4.10.0
 * resolved it, before the window became a placeholder. A page that fills differently asks for a series the payload
 * holds under another name.
 *
 * The rule for what belongs here is asserts-pure.test.js's: no DOM, no fixture, no browser.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { loadReportJs, loadReportPage, loadCatalogue } = require('./harness');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const SNAPSHOT = JSON.parse(fs.readFileSync(path.join(__dirname,
    '../../jmeter-report-core/src/test/resources/servermetrics/catalogue-identities-at-15s.json'), 'utf8'));

function identityOn(SK, type, metric, match) {
    const component = { type: type };
    if (match !== null) component.match = match;
    return SK._kpiFromJson({ component: 'c', metric: metric, fail: { gt: 1 } }, { c: component }).query;
}

test('with no payload every catalogue identity is the text 4.10.0 resolved, the snapshot Java is held to', () => {
    const SK = loadReportJs().serverKpis;
    // F-703, the one question that changed since: the brokers' total, or else the topics' sum it was
    const failed = 'kafka.requests.produce.failed';
    SNAPSHOT.identities[failed] = SNAPSHOT.identities[failed].map((q) => q.replace('topic!=""', 'topic=""') + ' or ' + q);
    let checked = 0;
    for (const key of Object.keys(SNAPSHOT.identities)) {
        const dot = key.indexOf('.');
        SNAPSHOT.matches.forEach((match, i) => {
            assert.strictEqual(identityOn(SK, key.substring(0, dot), key.substring(dot + 1), match),
                SNAPSHOT.identities[key][i], key + ' with match ' + match);
        });
        checked++;
    }
    assert.ok(checked >= 143, 'every metric of the snapshot: ' + checked);
});

/** CatalogueTest.failedProduceRequestsLeaveOutTheTopicsTheMatchLeavesOut, on the page. */
test('a match that leaves topics out asks for the topics only, and every other match for the total first', () => {
    const SK = loadReportJs().serverKpis;
    const ask = (match) => identityOn(SK, 'kafka', 'requests.produce.failed', match);
    const half = (topic, match) => 'sum(increase(kafka_server_brokertopicmetrics_failedproducerequests_total{' + topic + ','
        + match + '}[1m]))';
    for (const match of ['topic!="audit"', 'topic!~"__.*"', "topic !~ '__.*'", 'topic!=""', 'cluster="a",topic!="audit"',
        'topic=~"a.*", topic!="audit"']) {
        assert.strictEqual(ask(match), half('topic!=""', match));
    }
    for (const match of ['cluster!="a"', 'topic="orders"', 'topic=~"orders|audit"', 'sub_topic!="a"', 'cluster="a,topic!=b"',
        "cluster='topic!=\\'a'", 'cluster="\\"topic!="']) {
        assert.strictEqual(ask(match), half('topic=""', match) + ' or ' + half('topic!=""', match));
    }
});

test('no type file the page is handed writes a fixed one-minute window', () => {
    const catalogue = loadCatalogue();
    let placeholders = 0;
    for (const key of catalogue.order) {
        const text = JSON.stringify(catalogue.types[key]);
        assert.ok(text.indexOf('[1m]') < 0, key + ' still writes [1m]');
        placeholders += text.split('[${rateWindow}]').length - 1;
    }
    assert.strictEqual(placeholders, 103);
});

/** A page whose payload copy says it was collected under `rateWindow` (absent: the default). */
const POSTGRES_COMMITS = 'sum by (instance) (rate(pg_stat_database_xact_commit[W]))';
const CUSTOM = 'sum(rate(http_requests_total[${rateWindow}]))';

function page(rateWindow) {
    const w = rateWindow || '1m';
    const commits = POSTGRES_COMMITS.replace('W', w);
    const custom = CUSTOM.replace('${rateWindow}', w);
    const series = (component, metric, query) => {
        const s = { source: 'metrics', component: component, query: query, resolvedQuery: query, status: 'OK',
            coverage: 1, instances: [{ labels: { instance: 'a' },
                points: [[1700000000000, 1], [1700000015000, 2], [1700000030000, 3]] }] };
        if (metric) s.metric = metric;
        return s;
    };
    const metrics = {
        schema: 'wir-server-metrics/1', runId: 'rate-window', collectionId: 'c0ffee', collectedAt: 'now',
        window: { start: 1700000000000, end: 1700000030000 },
        sources: [{ id: 'metrics', type: 'prometheus', status: 'OK', stepMillis: 15000 }],
        series: [series('db', 'throughput.commits', commits), series('web', null, custom)]
    };
    if (rateWindow) metrics.rateWindow = rateWindow;
    return loadReportPage({
        runId: 'rate-window',
        annotationsDocument: { serverMetrics: {
            components: { db: { type: 'postgres' }, web: { type: 'custom' } },
            asserts: [
                { component: 'db', metric: 'throughput.commits', fail: { gt: 1000 } },
                { id: 'reqs', component: 'web', query: CUSTOM, reduce: { kind: 'max' }, fail: { gt: 1000 } }
            ] } },
        serverMetrics: metrics,
        serverFindings: [],
        serverCatalogue: loadCatalogue(),
        samplers: [],
        overall: { totalSamples: 0 }
    });
}

test('a payload collected at 60 s fills every catalogue query and an own query with its window, and finds both', () => {
    const W = page('4m');
    const SK = W.serverKpis;
    const kpis = SK._state.declaredKpis;
    assert.strictEqual(kpis[0].query, POSTGRES_COMMITS.replace('W', '4m'));
    assert.strictEqual(kpis[1].query, 'sum(rate(http_requests_total[4m]))');
    kpis.forEach((k) => {
        const v = SK._validateQuery('metrics', k.query, k.gate);
        assert.ok(/^Collected/.test(v.text), k.id + ': ' + v.text);
    });
    // The same series from a payload that does not say its window: the page fills 1m and finds neither.
    const unsaid = page(null).serverKpis;
    assert.strictEqual(unsaid._state.declaredKpis[0].query, POSTGRES_COMMITS.replace('W', '1m'));
    // A catalogue identity resolved through the page's own lookup, under the window the page was handed.
    assert.strictEqual(identityOn(SK, 'host-linux', 'cpu.busy.pct', null).indexOf('[4m]') > 0, true);
});

test('with no server data yet the page names the rows by the window the build was given (F-837)', () => {
    const firstReport = (serverRateWindow) => {
        const data = {
            runId: 'rate-window', runWindow: { start: 1700000000000, end: 1700000030000 },
            annotationsDocument: { serverMetrics: { components: { web: { type: 'custom' } },
                asserts: [{ id: 'reqs', component: 'web', query: CUSTOM, reduce: { kind: 'max' }, fail: { gt: 1000 } }] } },
            serverFindings: [], serverCatalogue: loadCatalogue(), samplers: [], overall: { totalSamples: 0 }
        };
        if (serverRateWindow) data.serverRateWindow = serverRateWindow;
        return loadReportPage(data).serverKpis;
    };
    const names = (SK) => SK._csvTemplateText().split('\n')[1].split(',')[2];
    assert.strictEqual(names(firstReport('4m')), 'sum(rate(http_requests_total[4m]))');
    assert.ok(firstReport('4m')._finishHtml().indexOf('<code>sum(rate(http_requests_total[4m]))</code>') > 0, 'the table');
    assert.strictEqual(names(firstReport(null)), 'sum(rate(http_requests_total[1m]))');
});

test('a count per minute is per minute at every window, as Java writes it', () => {
    const catalogue = loadCatalogue();
    const counts = [];
    for (const key of catalogue.order) {
        for (const metric of catalogue.types[key].metrics) {
            if (metric.queries && /increase\(/.test(metric.queries.prometheus || '')) counts.push([key, metric.name]);
        }
    }
    assert.strictEqual(counts.length, 23);
    const atWindow = (today, w, by) => today.replace(/(increase\([^()]*\[)1m\]\)/g, '$1' + w + '])' + by).split('[1m]').join('[' + w + ']');
    for (const [w, by] of [['4m', ' * 60 / 240'], ['315s', ' * 60 / 315'], ['1m30s', ' * 60 / 90'],
        ['1h', ' * 60 / 3600'], ['60500ms', ' * 60000 / 60500'], ['60s', '']]) {
        const SK = page(w).serverKpis;
        for (const [type, name] of counts) {
            SNAPSHOT.matches.forEach((match, i) => {
                assert.strictEqual(identityOn(SK, type, name, match), atWindow(SNAPSHOT.identities[type + '.' + name][i], w, by),
                    type + '.' + name + ' at ' + w);
            });
        }
    }
    assert.strictEqual(identityOn(page('4m').serverKpis, 'jvm', 'gc.pauses.rate', null),
        'sum by (instance) (increase(jvm_gc_pause_seconds_count[4m]) * 60 / 240)');
});

test('under a one-minute window a count is taken over the whole minute, and a rate keeps the window', () => {
    for (const w of ['20s', '40s', '1332ms', '59s']) {
        const SK = page(w).serverKpis;
        assert.strictEqual(identityOn(SK, 'jvm', 'gc.pauses.rate', null),
            'sum by (instance) (increase(jvm_gc_pause_seconds_count[1m]))', w);
        SNAPSHOT.matches.forEach((match, i) => assert.strictEqual(identityOn(SK, 'postgres', 'deadlocks', match),
            SNAPSHOT.identities['postgres.deadlocks'][i], w));
        assert.ok(identityOn(SK, 'host-linux', 'cpu.busy.pct', null).indexOf('[' + w + ']') > 0, w);
    }
});

test('the editor shows and saves an own query as written, the placeholder kept', () => {
    const W = page('4m');
    W.serverKpis.edit(W.serverKpis._keyOf('reqs'));
    assert.strictEqual(W.serverKpis._editorKpi().query, 'sum(rate(http_requests_total[4m]))', 'judged filled');
    assert.strictEqual(W.serverKpis._editorKpi().writtenQuery, CUSTOM, 'written as the file wrote it');
    W.serverKpis.set('description', 'requests per second');
    W.serverKpis.applyEditor();
    const asserts = JSON.parse(W.document.text()).serverMetrics.asserts;
    assert.strictEqual(asserts[1].query, CUSTOM, 'a Save keeps ${rateWindow}');
    assert.strictEqual(asserts[1].description, 'requests per second');
    assert.ok(!('query' in asserts[0]), 'a catalogue assert still names its metric only');
});

// ---------------------------------------------------------------------------

let failed = 0;
for (const t of tests) {
    try {
        t.fn();
        console.log('  ok   ' + t.name);
    } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name);
        console.log('       ' + (e && e.message ? e.message.split('\n')[0] : e));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
