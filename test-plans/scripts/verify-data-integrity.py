#!/usr/bin/env python3
"""
Data integrity: the report's counts against JMeter's own (R07).

Compares one report's CI/CD JSON with JMeter's Aggregate Report, which AggregateReportReferee.java
computes with JMeter's own classes from two files of the same run:

  --every-row      the referee's CSV over the run's results.jtl (written with sub-results). Each label's
                   row counts every sample of that name, as the report's Samplers row does.
  --in-test-plan   the referee's CSV over the file the plan's own Simple Data Writer wrote with "Save
                   sub-results" off: one row per sample a listener in the test plan received. Its TOTAL
                   is the population of the report's whole-run figures (totalSamples, totalErrors), the
                   Aggregate Report in the test plan's TOTAL row.

Checked, exactly:
  - whole run: totalSamples and totalErrors equal the --in-test-plan TOTAL;
  - each sampler: present on both sides, sampleCount equal to its --every-row row, and its error count,
    which the JSON carries only as a 2-decimal errorRate, equal as well. The count is taken as the one
    whole number of errors that rounds to that rate; when two do (a row of more than about 10,000
    samples), the check says UNDECIDED rather than pass or fail;
  - with --rebuilt-report (the `jmeter -g` report of the same results.jtl): totalSamples, totalErrors and
    runId equal the run report's.

With --report-html (the report's page): each Samplers row as the page writes it against the text the
Aggregate Report's own table shows in that row, cell by cell (the referee's shown_* columns, drawn by
JMeter's own model and renderers): # Samples, Median, 90/95/99% Line, Min, Max, Error %, Throughput and
Received/Sent KB/sec read as JMeter writes them. Two stated exceptions: Average is the exact mean rounded to
whole ms, where the table cuts the decimals off (B8, the owner's decision, 2026-10), and Throughput's unit
is written "/s" where JMeter writes "/sec" ("/min" and "/hour" alike).

A third, for a run another tool recorded (spec 001, finding I5): with --run-data, the run's `notMeasured`
fields name what that tool does not record (k6: bytes and sentBytes, per request). Their columns must read
"not measured" where JMeter's table, over the JMeter-format copy that has no such figure, shows 0.00: a 0
there would claim a measure nobody took. Any other text in those cells fails.

The mean's value, throughput's value and the percentiles are not compared as numbers here
(TEST-COVERAGE-GAPS.md 11.3-11.5); their text is, through --report-html.

--require-no-nesting <jtl> refuses a results file with a transaction row (the "Number of samples in
transaction" message) or a renamed sub-result row ("<label>-N" beside "<label>"). R07 uses it on the -g
fixtures' inputs, which have no in-test-plan file: their every row is the population only because
nothing in them nests. It cannot see a transaction the test end cut off when no other row of that
transaction carries the message, and it does not look at timing: the goldens' plain.jtl is generated,
and its rows of one thread overlap. Those inputs are committed or generated, and known not to nest.

--sub-results <jtl> holds the listener's nesting of a request's own sub-results (a followed redirect's hops, a
page's embedded resources), which JMeter writes right after their request, renamed "<request>-<n>": the report's
row of each names that request as its `parent`, and the request lists it among its `children`. A file with no such
row fails, as a check that compared nothing. E36 is the fixture that has them.

--no-whole-run <why> compares each sampler and the page's rows but no whole run, and prints why: for a -g report of
a results file whose whole run is not the listener's (E36's results.jtl, saved with sub-results, counts the
sub-results outside a transaction as samples of their own on -g; candidate C-0268 asks whether it should).

Usage:
    python verify-data-integrity.py --fixture E02 --report E02-report.json \
        --every-row rows.csv --in-test-plan in-test-plan.csv [--rebuilt-report g.json] [--output out.csv]
    python verify-data-integrity.py ... --report-html page.html --run-data run-data.jsonl.gz
    python verify-data-integrity.py --require-no-nesting input.jtl

Exit codes: 0 every check passed (UNDECIDED included), 1 a check failed, 2 an input could not be read.
"""

import argparse
import csv
import gzip
import json
import math
import re
import sys
from html.parser import HTMLParser

TRANSACTION_MARKER = 'Number of samples in transaction : '


def read_json(path, what):
    try:
        with open(path, encoding='utf-8') as f:
            return json.load(f)
    except (OSError, ValueError) as e:
        print(f'ERROR: could not read {what} {path}: {e}', file=sys.stderr)
        sys.exit(2)


def read_referee(path):
    """label -> (samples, errors), and the TOTAL row, which the referee writes last (a sampler that is
    itself named "TOTAL" comes before it)."""
    try:
        with open(path, encoding='utf-8', newline='') as f:
            entries = [(r['label'], (int(r['samples']), int(r['errors']))) for r in csv.DictReader(f)]
    except (OSError, ValueError, KeyError) as e:
        print(f'ERROR: could not read the referee output {path}: {e}', file=sys.stderr)
        sys.exit(2)
    if not entries or entries[-1][0] != 'TOTAL':
        print(f'ERROR: {path} does not end with a TOTAL row', file=sys.stderr)
        sys.exit(2)
    return dict(entries[:-1]), entries[-1][1]


def read_referee_table(path):
    """label -> the referee's row: the exact mean and the Aggregate Report table's text (shown_*)."""
    try:
        with open(path, encoding='utf-8', newline='') as f:
            rows = list(csv.DictReader(f))
    except (OSError, ValueError) as e:
        print(f'ERROR: could not read the referee output {path}: {e}', file=sys.stderr)
        sys.exit(2)
    if not rows or 'shown_samples' not in rows[0]:
        print(f'ERROR: {path} carries no shown_* columns (an old referee?)', file=sys.stderr)
        sys.exit(2)
    return {r['label']: r for r in rows[:-1]}


class SamplerTable(HTMLParser):
    """The Samplers table's rows as the page's HTML writes them: name -> {column title: cell text}."""

    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.depth = 0          # tables open inside the Samplers table, itself included
        self.titles = []
        self.rows = {}
        self.section = None     # 'thead' or 'tbody'
        self.row = None         # the open row's name
        self.cells = None
        self.text = None        # the open cell's text

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == 'table':
            if self.depth or a.get('id') == 'samplerTable':
                self.depth += 1
            return
        if self.depth != 1:
            return
        if tag in ('thead', 'tbody'):
            self.section = tag
        elif tag == 'tr' and self.section == 'tbody' and a.get('data-sampler') is not None:
            self.row, self.cells = a['data-sampler'], []
        elif tag in ('th', 'td'):
            self.text = []

    def handle_endtag(self, tag):
        if tag == 'table' and self.depth:
            self.depth -= 1
            return
        if self.depth != 1:
            return
        if tag in ('th', 'td') and self.text is not None:
            cell = ' '.join(''.join(self.text).split())
            if tag == 'th' and self.section == 'thead':
                self.titles.append(cell)
            elif tag == 'td' and self.row is not None:
                self.cells.append(cell)
            self.text = None
        elif tag == 'tr' and self.row is not None:
            self.rows[self.row] = dict(zip(self.titles, self.cells))
            self.row = None

    def handle_data(self, data):
        if self.depth == 1 and self.text is not None:
            self.text.append(data)


def read_sampler_table(path):
    try:
        with open(path, encoding='utf-8') as f:
            parser = SamplerTable()
            parser.feed(f.read())
    except OSError as e:
        print(f'ERROR: could not read the report page {path}: {e}', file=sys.stderr)
        sys.exit(2)
    if not parser.titles:
        print(f'ERROR: {path} has no Samplers table', file=sys.stderr)
        sys.exit(2)
    return parser.titles, parser.rows


# The page's column -> the referee's column. Average and Throughput carry their stated exceptions.
TABLE_COLUMNS = [('# Samples', 'shown_samples'), ('Average (ms)', 'mean'), ('Median (ms)', 'shown_median'),
                 ('90% Line (ms)', 'shown_p90'), ('95% Line (ms)', 'shown_p95'), ('99% Line (ms)', 'shown_p99'),
                 ('Min (ms)', 'shown_min'), ('Max (ms)', 'shown_max'), ('Error %', 'shown_error_pct'),
                 ('Throughput', 'shown_throughput'), ('Received KB/sec', 'shown_received_kb'),
                 ('Sent KB/sec', 'shown_sent_kb')]


# A Sample field the run's notMeasured can name -> the Samplers column it decides (data-model.md Run.notMeasured)
NOT_MEASURED_COLUMNS = {'bytes': 'Received KB/sec', 'sentBytes': 'Sent KB/sec'}
NOT_MEASURED = 'not measured'


def read_not_measured(path):
    """The columns the run's tool does not measure, from its run data's first record."""
    try:
        opener = gzip.open if path.endswith('.gz') else open
        with opener(path, 'rt', encoding='utf-8') as f:
            run = json.loads(f.readline())
    except (OSError, ValueError) as e:
        print(f'ERROR: could not read the run record of {path}: {e}', file=sys.stderr)
        sys.exit(2)
    if run.get('type') != 'run':
        print(f'ERROR: the first record of {path} is not the run record', file=sys.stderr)
        sys.exit(2)
    return {NOT_MEASURED_COLUMNS[f] for f in run.get('notMeasured') or [] if f in NOT_MEASURED_COLUMNS}


def as_jmeter_writes(column, referee_row):
    """The text the page must show for this column, from the referee's row."""
    if column == 'Average (ms)':
        # B8: the exact mean rounded half up to whole ms (FormatUtil.formatMillis); the table truncates
        return str(math.floor(float(referee_row['mean']) + 0.5))
    if column == 'Throughput':
        return re.sub(r'/sec$', '/s', referee_row['shown_throughput'])
    return referee_row[dict(TABLE_COLUMNS)[column]]


def compare_table(fixture, titles, page_rows, table, not_measured=frozenset()):
    results = []

    def add(subject, metric, status, ours, jmeter, message):
        results.append({'fixture': fixture, 'subject': subject, 'metric': metric, 'status': status,
                        'report': ours, 'jmeter': jmeter, 'message': message})

    missing = [c for c, _ in TABLE_COLUMNS if c not in titles]
    if missing:
        add('Samplers table', 'columns', 'FAIL', titles, missing, 'the page has no column ' + ', '.join(missing))
        return results
    for name, referee_row in table.items():
        page = page_rows.get(name)
        if page is None:
            add(name, 'Samplers row', 'FAIL', None, referee_row['shown_samples'], 'in the Aggregate Report, no row on the page')
            continue
        for column, key in TABLE_COLUMNS:
            want, shown = as_jmeter_writes(column, referee_row), page.get(column)
            if column in not_measured:
                # The third stated exception (I5): the tool does not measure it, and the page says so
                if shown == NOT_MEASURED:
                    add(name, 'shown ' + column, 'PASS', shown, want,
                        f"the run's tool does not measure it; the Aggregate Report's table over its copy shows {want}")
                else:
                    add(name, 'shown ' + column, 'FAIL', shown, NOT_MEASURED,
                        f"the run's tool does not measure it, so the page must say \"{NOT_MEASURED}\", not a number")
                continue
            if shown == want:
                add(name, 'shown ' + column, 'PASS', shown, want, 'written as the Aggregate Report writes it')
            elif column == 'Average (ms)':
                add(name, 'shown ' + column, 'FAIL', shown, want,
                    f"the mean {referee_row['mean']} rounded (B8); the Aggregate Report's table shows {referee_row['shown_average']}")
            else:
                add(name, 'shown ' + column, 'FAIL', shown, want, f"the Aggregate Report's table shows {referee_row[key]}")
    return results


def java_round2(v):
    """CiCdJsonSerializer.round2: Math.round(v * 100) / 100.0, half up."""
    return math.floor(v * 100 + 0.5) / 100.0


def errors_behind(rate, samples):
    """Every whole number of errors that a 2-decimal error rate of `samples` samples could stand for."""
    if samples <= 0:
        return [0]
    guess = int(round(rate * samples / 100.0))
    return [k for k in range(max(0, guess - 3), min(samples, guess + 3) + 1)
            if java_round2(k * 100.0 / samples) == rate]


def compare(fixture, report, every_row, every_row_total, in_test_plan_total, rebuilt):
    results = []

    def add(subject, metric, status, ours, jmeter, message):
        results.append({'fixture': fixture, 'subject': subject, 'metric': metric, 'status': status,
                        'report': ours, 'jmeter': jmeter, 'message': message})

    # A run that recorded nothing would pass every comparison while comparing nothing
    if every_row_total[0] == 0:
        add('whole run', 'samples', 'FAIL', report.get('totalSamples'), 0,
            'the run recorded no samples, so nothing was compared')

    samples, errors = in_test_plan_total
    for metric, ours, theirs in (('totalSamples', report.get('totalSamples'), samples),
                                 ('totalErrors', report.get('totalErrors'), errors)):
        add('whole run', metric, 'PASS' if ours == theirs else 'FAIL', ours, theirs,
            'equals the Aggregate Report in the test plan' if ours == theirs
            else f'the Aggregate Report in the test plan counts {theirs}')

    ours_by_name = {s['name']: s for s in report.get('samplers', [])}
    for name, (n, e) in every_row.items():
        s = ours_by_name.get(name)
        if s is None:
            add(name, 'presence', 'FAIL', None, n, 'in the results file, missing from the report')
            continue
        count = s.get('sampleCount')
        add(name, 'sampleCount', 'PASS' if count == n else 'FAIL', count, n,
            'equal' if count == n else f'the Aggregate Report counts {n}')
        candidates = errors_behind(s.get('errorRate', 0), count or 0)
        if not candidates:
            add(name, 'errors', 'FAIL', s.get('errorRate'), e,
                f'errorRate {s.get("errorRate")} is no whole number of errors of {count}')
        elif e not in candidates:
            add(name, 'errors', 'FAIL', candidates[0] if len(candidates) == 1 else candidates, e,
                f'the Aggregate Report counts {e} errors')
        elif len(candidates) == 1:
            add(name, 'errors', 'PASS', e, e, 'equal')
        else:
            add(name, 'errors', 'UNDECIDED', candidates, e,
                f'errorRate {s.get("errorRate")} stands for any of {candidates} errors')
    for name in ours_by_name:
        if name not in every_row:
            add(name, 'presence', 'FAIL', ours_by_name[name].get('sampleCount'), None,
                'in the report, absent from the results file')

    if rebuilt is not None:
        for key in ('totalSamples', 'totalErrors', 'runId'):
            ours, theirs = report.get(key), rebuilt.get(key)
            add('rebuilt report', key, 'PASS' if ours == theirs else 'FAIL', ours, theirs,
                'the -g report agrees' if ours == theirs else f'the -g report says {theirs}')
    return results


def nesting_rows(jtl):
    """Rows that make a file's every row differ from what a listener in the plan received."""
    found = []
    try:
        with open(jtl, encoding='utf-8', newline='') as f:
            rows = list(csv.DictReader(f))
    except (OSError, ValueError) as e:
        print(f'ERROR: could not read {jtl}: {e}', file=sys.stderr)
        sys.exit(2)
    labels = {r.get('label') for r in rows}
    renamed = re.compile(r'^(.+)-\d+$')
    for i, r in enumerate(rows, start=2):
        if (r.get('responseMessage') or '').startswith(TRANSACTION_MARKER):
            found.append(f'line {i}: transaction row "{r.get("label")}"')
        m = renamed.match(r.get('label') or '')
        if m and m.group(1) in labels:
            found.append(f'line {i}: sub-result row "{r.get("label")}" of "{m.group(1)}"')
        if len(found) >= 5:
            break
    return found


def is_sub_result_of(label, request):
    """JMeter's name for a sub-result of `request`: its label, a dash and a position (SampleResult.storeSubResult)."""
    rest = label[len(request) + 1:] if label.startswith(request + '-') else ''
    return rest.isdigit()


def sub_result_pairs(jtl):
    """{sub-result: its request} for every row JMeter wrote as a request's renamed sub-result: "<request>-<n>", right
    after its request or a sibling, on its thread (CSVSaveService writes a sample's sub-results depth first after it).
    A followed redirect's hops and a page's embedded resources are such rows."""
    pairs, chains = {}, {}
    try:
        with open(jtl, encoding='utf-8', newline='') as f:
            for r in csv.DictReader(f):
                thread, label = r.get('threadName') or '', r.get('label') or ''
                chain = chains.setdefault(thread, [])
                while chain and not is_sub_result_of(label, chain[-1]):
                    chain.pop()
                if chain:
                    pairs.setdefault(label, chain[-1])
                chain.append(label)
    except (OSError, ValueError) as e:
        print(f'ERROR: could not read {jtl}: {e}', file=sys.stderr)
        sys.exit(2)
    return pairs


def compare_sub_results(fixture, report, pairs):
    """The listener nests every sub-result under its request (FEATURES.md, "Transaction Controller Hierarchy"): the
    report's row of each sub-result names its request as `parent`, and the request lists it among its `children`."""
    results = []

    def add(subject, metric, status, ours, expected, message):
        results.append({'fixture': fixture, 'subject': subject, 'metric': metric, 'status': status,
                        'report': ours, 'jmeter': expected, 'message': message})

    if not pairs:
        add('sub-results', 'rows', 'FAIL', None, None, 'the results file has no renamed sub-result row, so nothing was compared')
    by_name = {s['name']: s for s in report.get('samplers', [])}
    for sub, request in sorted(pairs.items()):
        s = by_name.get(sub)
        if s is None:
            add(sub, 'parent', 'FAIL', None, request, 'a sub-result row of the results file, missing from the report')
            continue
        parent = s.get('parent')
        add(sub, 'parent', 'PASS' if parent == request else 'FAIL', parent, request,
            'nested under its request' if parent == request else f'its request is {request}')
        children = (by_name.get(request) or {}).get('children') or []
        add(request, 'children', 'PASS' if sub in children else 'FAIL', children, sub,
            'lists it' if sub in children else f'does not list {sub}')
    return results


def print_results(fixture, results):
    failed = [r for r in results if r['status'] == 'FAIL']
    undecided = [r for r in results if r['status'] == 'UNDECIDED']
    for r in failed + undecided:
        print(f'  [{fixture}] {r["status"]}: {r["subject"]} {r["metric"]}: report {r["report"]}, '
              f'JMeter {r["jmeter"]} ({r["message"]})')
    print(f'  [{fixture}] {len(results)} checks: {len(results) - len(failed) - len(undecided)} pass, '
          f'{len(failed)} fail, {len(undecided)} undecided')
    return not failed


def write_csv(results, path):
    with open(path, 'w', encoding='utf-8', newline='') as f:
        w = csv.DictWriter(f, fieldnames=['fixture', 'subject', 'metric', 'status', 'report', 'jmeter', 'message'])
        w.writeheader()
        w.writerows(results)


def main():
    p = argparse.ArgumentParser(description="The report's counts against JMeter's Aggregate Report (R07)")
    p.add_argument('--fixture', default='report')
    p.add_argument('--report', help="the report's CI/CD JSON")
    p.add_argument('--every-row', help="the referee's CSV over results.jtl")
    p.add_argument('--in-test-plan', help="the referee's CSV over the in-test-plan file")
    p.add_argument('--rebuilt-report', help='the -g report of the same results.jtl')
    p.add_argument('--report-html', help="the report's page: its Samplers rows against the Aggregate Report's table")
    p.add_argument('--run-data', help="the run's run data: its notMeasured columns read \"not measured\" (I5)")
    p.add_argument('--require-no-nesting', metavar='JTL', help='refuse a file with transaction or sub-result rows')
    p.add_argument('--sub-results', metavar='JTL',
                   help="every renamed sub-result row of this results file nested under its request in the report")
    p.add_argument('--no-whole-run', metavar='WHY',
                   help='compare each sampler only, not the whole run, for the reason given (printed)')
    p.add_argument('--output', '-o', help='write every check to this CSV')
    a = p.parse_args()

    if a.require_no_nesting:
        found = nesting_rows(a.require_no_nesting)
        if found:
            print(f'  {a.require_no_nesting} nests samples, so its every row is not what a listener in the plan '
                  f'received: ' + '; '.join(found))
            sys.exit(1)
        sys.exit(0)

    if not (a.report and a.every_row and (a.in_test_plan or a.no_whole_run)):
        p.error('--report, --every-row and --in-test-plan (or --no-whole-run) are required')
    if a.no_whole_run and (a.in_test_plan or a.rebuilt_report):
        p.error('--no-whole-run compares no whole run: give it no --in-test-plan and no --rebuilt-report')
    report = read_json(a.report, 'the report')
    every_row, every_row_total = read_referee(a.every_row)
    rebuilt = read_json(a.rebuilt_report, 'the rebuilt report') if a.rebuilt_report else None

    if a.no_whole_run:
        print(f'  [{a.fixture}] the whole run is not compared: {a.no_whole_run}')
        results = [r for r in compare(a.fixture, report, every_row, every_row_total, (None, None), None)
                   if r['subject'] != 'whole run' or r['metric'] == 'samples']
    else:
        _, in_test_plan_total = read_referee(a.in_test_plan)
        results = compare(a.fixture, report, every_row, every_row_total, in_test_plan_total, rebuilt)
    if a.sub_results:
        results += compare_sub_results(a.fixture, report, sub_result_pairs(a.sub_results))
    if a.report_html:
        titles, page_rows = read_sampler_table(a.report_html)
        not_measured = read_not_measured(a.run_data) if a.run_data else frozenset()
        results += compare_table(a.fixture, titles, page_rows, read_referee_table(a.every_row), not_measured)
    ok = print_results(a.fixture, results)
    if a.output:
        write_csv(results, a.output)
    sys.exit(0 if ok else 1)


if __name__ == '__main__':
    main()
