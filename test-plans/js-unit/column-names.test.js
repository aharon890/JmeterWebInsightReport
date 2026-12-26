/**
 * The names of the figures, held to the words JMeter's Aggregate Report uses for them.
 *
 * The rule (the owner, 2026-12-24): "in general, WIR follows aggregation report of jmeter wherever possible". One name for
 * one column on every surface: the Requests and Compare tables, What Changed, Generate from run, the tooltips, the CSV
 * downloads and the docs. JMETER holds the words as JMeter 5.6.3's messages.properties writes them, each with its key,
 * so nothing here is derived from the page; the unit in brackets is the page's own, for a column with no unit in its name.
 *
 * What a program reads keeps its name, and is not looked at here: the CI/CD JSON, JUnit's fixed wording
 * ("P95 611ms exceeds threshold"), the asserts files' metric names (p95, mean), properties, ids and data attributes.
 * The Metric toggle and the percentile charts keep P50 to P99, by the same answer: JMeter has no word for a chart's choice.
 *
 * Static, but for the Compare columns, which report.js builds: no DOM, no browser, no fixture.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { loadReportScope } = require('./harness');

const ROOT = path.resolve(__dirname, '../..');
const MAIN = path.join(ROOT, 'jmeter-web-insight-report/src/main/resources');
const read = (p) => fs.readFileSync(path.join(MAIN, p), 'utf8');
/** The template without its comments, so a comment may tell what a column used to be called. */
function withoutComments(html) {
    return html.split('<!--').map((part, i) => {
        if (i === 0) return part;
        const end = part.indexOf('-->');
        assert.ok(end >= 0, 'a comment of the template has no end: ' + part.slice(0, 80));
        return part.slice(end + 3);
    }).join('');
}
const TEMPLATE = withoutComments(read('templates/report.html'));
const PAGE_WORDS = JSON.parse(read('templates/page-words.json'));

/* JMeter 5.6.3, org/apache/jmeter/resources/messages.properties */
const JMETER = {
    samples: '# Samples',                       // aggregate_report_count
    average: 'Average',                         // average
    median: 'Median',                           // aggregate_report_median
    line90: '90% Line', line95: '95% Line', line99: '99% Line',   // aggregate_report_xx_pct1_line = {0}% Line
    min: 'Min', max: 'Max',                     // aggregate_report_min, _max
    errorPercent: 'Error %',                    // aggregate_report_error%
    throughput: 'Throughput',                   // aggregate_report_rate
    received: 'Received KB/sec',                // aggregate_report_bandwidth
    sent: 'Sent KB/sec',                        // aggregate_report_sent_bytes_per_sec
    numberOfErrors: 'Number of errors',         // reportgenerator_summary_errors_count
    inErrors: '% in errors',                    // reportgenerator_summary_errors_rate_error
    inAllSamples: '% in all samples',           // reportgenerator_summary_errors_rate_all
    typeOfError: 'Type of error'                // reportgenerator_summary_errors_type
};
const ms = (w) => w + ' (ms)';
const FIGURES = [JMETER.samples, 'Errors', JMETER.errorPercent, ms(JMETER.average), ms(JMETER.median), ms(JMETER.line90),
    ms(JMETER.line95), ms(JMETER.line99), ms(JMETER.min), ms(JMETER.max), JMETER.throughput, JMETER.received];
/* view_results_response_code, view_results_response_message, view_results_thread_name, without their colon */
const ERROR_DETAILS = ['Time', 'Sampler', 'Response Code', 'Class', 'Response Message', 'Thread Name'];

/** A table's headings as the template writes them on a JMeter run, in order. */
function headings(tableId) {
    const at = TEMPLATE.indexOf('id="' + tableId + '"');
    assert.ok(at > 0, 'the template writes no table ' + tableId);
    const head = TEMPLATE.slice(at, TEMPLATE.indexOf('</thead>', at));
    return Array.from(head.matchAll(/<th\b([^>]*)>([^<]*)<\/th>/g)).map((m) => {
        const word = m[1].match(/th:text="\$\{words\['(\w+)'\]\}"/);
        return word ? PAGE_WORDS.words[word[1]].jmeter : m[2].trim();
    }).filter(Boolean);
}

/** report.js without its comments, so a comment may tell what a column used to be called. */
function code() {
    const src = read('static/js/report.js');
    return src.replace(/\/\*[\s\S]*?\*\//g, (c) => c.replace(/[^\n]/g, ' ')).replace(/(^|[ \t])\/\/[^\n]*/g, '$1');
}

const RETIRED = [
    [/\bMean(?: \(ms\)|\/P50| increase| rounded|:)|(?:['>]|\*\*)Mean(?:['<]|\*\*)|% Mean\b/, 'Mean'],
    [/\bP(?:90|95|99) \(ms\)|\bby P95\b|\bP9[59], whole run\b|\bP9[59] increase\b|% P9[59]\b|\bP95 \{/, 'P90, P95 or P99 as a column'],
    [/\bRecv\b/, 'Recv'],
    [/\bSent KB\/s\b(?!ec)/, 'Sent KB/s'],
    [/% of Errors|% of All Samples/, '% of Errors, % of All Samples'],
    [/>Del<|\*\*Del\*\*/, 'Del'],
    [/\bErr %|>Thr</, 'Err %, Thr'],
    [/Insight Suite/, 'Insight Suite'],
    [/['">](?:mean|p95): |\bmean \{|, P95 \{|\bsame mean\b|\bThe mean response time, rounded/, 'mean or P95 in a sentence about a column']
];

/** Every retired word in a text, as "line: what (the line)". */
function retired(text) {
    const out = [];
    text.split('\n').forEach((line, i) => {
        for (const [re, what] of RETIRED) if (re.test(line)) out.push((i + 1) + ': ' + what + ' (' + line.trim().slice(0, 110) + ')');
    });
    return out;
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('the Requests table is headed in the Aggregate Report\'s words, Sent KB/sec and Apdex at its end', () => {
    assert.deepStrictEqual(headings('samplerTable'), ['Sampler'].concat(FIGURES, [JMETER.sent, 'Apdex']));
});

test('the Compare table is headed the same, and its CSV and Columns menu with it', () => {
    assert.deepStrictEqual(headings('comparisonTable'), ['Sampler', 'Status'].concat(FIGURES));
    assert.deepStrictEqual(Array.from(loadReportScope().comparisonColumns(), (c) => c.label), ['Sampler', 'Status'].concat(FIGURES));
});

test('Error Summary is headed as JMeter\'s HTML report heads its Errors table', () => {
    assert.deepStrictEqual(headings('errorSummaryTable'), ['Sampler', 'Response Code', JMETER.typeOfError, 'Class',
        JMETER.numberOfErrors, JMETER.inErrors, JMETER.inAllSamples]);
});

test('Error Details is headed in View Results\' words', () => {
    assert.deepStrictEqual(headings('errorDetailsTable'), ERROR_DETAILS);
});

test('every assertable column of the Requests table still finds its metric by its heading', () => {
    const metrics = loadReportScope().window.WIR.asserts._columnMetrics;
    assert.ok(metrics, 'the page does not say which metric a column is');
    assert.deepStrictEqual(Object.keys(metrics), FIGURES.concat([JMETER.sent, 'Apdex']));
    assert.deepStrictEqual(Object.values(metrics), ['sampleCount', 'errorCount', 'errorRate', 'mean', 'p50', 'p90', 'p95', 'p99',
        'min', 'max', 'throughput', 'receivedKbPerSec', 'sentKbPerSec', 'apdex']);
});

test('no surface of the page keeps a retired name: the template, the page\'s code, the words of every tool', () => {
    const found = [];
    retired(TEMPLATE).forEach((l) => found.push('report.html ' + l));
    retired(code()).forEach((l) => found.push('report.js ' + l));
    for (const [key, columns] of Object.entries(PAGE_WORDS.words)) {
        for (const [tool, text] of Object.entries(columns)) retired(text).forEach((l) => found.push('page-words.json ' + key + '.' + tool + ' ' + l));
    }
    assert.deepStrictEqual(found, []);
});

test('nor do the docs, but for the fixed wording of JUnit', () => {
    const found = [];
    const walk = (dir) => fs.readdirSync(dir, { withFileTypes: true }).forEach((e) => {
        const p = path.join(dir, e.name);
        if (e.isDirectory()) walk(p);
        else if (/\.md$/.test(e.name)) retired(fs.readFileSync(p, 'utf8')).forEach((l) => found.push(path.relative(ROOT, p) + ' ' + l));
    });
    walk(path.join(ROOT, 'docs'));
    assert.deepStrictEqual(found, []);
});

test('the words of another tool keep their own: a VU is no thread, and its figures share the columns\' names', () => {
    assert.strictEqual(PAGE_WORDS.words.Thread.k6, 'VU');
    assert.strictEqual(PAGE_WORDS.words.Sampler.k6, 'Request');
});

let failed = 0;
for (const t of tests) {
    try { t.fn(); console.log('  ok   ' + t.name); } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name + '\n       ' + String(e.message).split('\n').slice(0, 60).join('\n       '));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
