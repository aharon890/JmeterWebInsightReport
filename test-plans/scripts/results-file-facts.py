#!/usr/bin/env python3
"""Facts about a JMeter results file and the reports made from it, for run-error-tests.sh N10-N20.

Every number here is read from the file itself or from JMeter's own output, never from a WIR report, so a
WIR report can be held to it (M-WIR-ROBUSTNESS-01, check family W24).

  rows <file> [--delimiter D] [--no-header] [--encoding E]
      records and failures in a CSV results file, read by Python's csv module with the file's own
      delimiter: "records=N failures=N headers=N utf8=valid|invalid" (headers counts lines that start
      with timeStamp; utf8 says whether the bytes are UTF-8 at all)
  cut <in> <out> <how>
      a copy of a CSV results file (with a header, delimiter ",") cut at a chosen byte. <how> is
      row-boundary (after the 100th record), mid-row (20 bytes into the 101st record),
      in-quoted-message (after the first line of a two-line quoted message after the 80th record) or in-last-field (a
      record whose last field is 12, cut to 1, with no line end after it)
  drop-last <in> <out>
      a copy with its last record removed (a planted fault: a reader that lost a row)
  page <report.html>
      the comparison a WIR page carries: "hasComparison=true|false baselineSamples=N baselineErrors=N newRequests=N"
      (newRequests counts the requests that the baseline has not)
  labels <wir report.json> <jmeter statistics.json>
      the sampler names WIR wrote that JMeter's own dashboard did not read from the same file:
      "differ=N" then one "wir=<name>" line for each
  total <report.json>
      "samples=N errors=N" of a WIR report's CI/CD JSON
"""
import csv
import importlib.util
import io
import json
import os
import re
import sys


def records(data, delimiter):
    """Record boundaries (byte offsets just after each record's line end) of CSV bytes."""
    ends, in_quote = [], False
    for i, byte in enumerate(data):
        if byte == 0x22:
            in_quote = not in_quote
        elif byte == 0x0A and not in_quote:
            ends.append(i + 1)
    return ends


def cmd_rows(args):
    path, delimiter, header, encoding = args[0], ',', True, 'utf-8'
    i = 1
    while i < len(args):
        if args[i] == '--delimiter':
            delimiter = args[i + 1].replace('\\t', '\t'); i += 2
        elif args[i] == '--no-header':
            header = False; i += 1
        elif args[i] == '--encoding':
            encoding = args[i + 1]; i += 2
        else:
            raise SystemExit('rows: unknown argument ' + args[i])
    data = open(path, 'rb').read()
    try:
        data.decode('utf-8')
        utf8 = 'valid'
    except UnicodeDecodeError:
        utf8 = 'invalid'
    text = data.decode(encoding, errors='replace')
    rows = list(csv.reader(io.StringIO(text, newline=''), delimiter=delimiter))
    headers = sum(1 for r in rows if r and r[0] == 'timeStamp')
    if header:
        names = rows[0]
        body = [r for r in rows[1:] if r and r[0] != 'timeStamp']
        success = names.index('success')
    else:
        body = [r for r in rows if r]
        success = 7  # JMeter's default column order: timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success
    failures = sum(1 for r in body if len(r) > success and r[success] == 'false')
    print('records=%d failures=%d headers=%d utf8=%s' % (len(body), failures, headers, utf8))


def cmd_cut(args):
    src, dst, how = args
    data = open(src, 'rb').read()
    ends = records(data, ',')
    if how == 'row-boundary':
        out = data[:ends[100]]
    elif how == 'mid-row':
        out = data[:ends[100] + 20]
    elif how == 'in-quoted-message':
        # the first line end inside a quoted field after the 80th record: a message of two lines, cut
        # after its first, where a file still being written can stop
        in_quote, at = False, None
        for i in range(ends[80], len(data)):
            if data[i] == 0x22:
                in_quote = not in_quote
            elif data[i] == 0x0A and in_quote:
                at = i + 1
                break
        if at is None:
            raise SystemExit('cut: no quoted field holding a line end after record 80')
        out = data[:at]
    elif how == 'in-last-field':
        for k, end in enumerate(ends[91:], start=91):
            line = data[ends[k - 1]:end].rstrip(b'\r\n')
            if line.endswith(b',12'):
                out = data[:ends[k - 1]] + line[:-1]
                break
        else:
            raise SystemExit('cut: no record ending in ,12 after record 90')
    else:
        raise SystemExit('cut: unknown way ' + how)
    open(dst, 'wb').write(out)
    print('bytes=%d of %d' % (len(out), len(data)))


def cmd_drop_last(args):
    src, dst = args
    data = open(src, 'rb').read()
    ends = records(data, ',')
    open(dst, 'wb').write(data[:ends[-2]])


def chart_data(path):
    """A WIR page's chartData, decoded by R06's own reader (canonicalise-artifact.py), not a second one."""
    spec = importlib.util.spec_from_file_location(
        'canonicalise_artifact', os.path.join(os.path.dirname(os.path.abspath(__file__)), 'canonicalise-artifact.py'))
    canon = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(canon)
    text = open(path, encoding='utf-8').read()
    m = re.search(r'var chartData = (["\'])', text)
    if not m:
        raise SystemExit('page: no inline chartData in ' + path)
    return json.loads(canon._js_string_at(text, m.start(1)))


def cmd_page(args):
    data = chart_data(args[0])
    total = data.get('comparisonTotal') or {}
    base = total.get('baselineOverall') or {}
    print('hasComparison=%s baselineSamples=%s baselineErrors=%s newRequests=%d' % (
        'true' if data.get('hasComparison') else 'false', base.get('totalSamples', ''), base.get('totalErrors', ''),
        sum(1 for d in data.get('comparisonDiffs') or [] if d.get('isNew'))))


def cmd_labels(args):
    wir = json.load(open(args[0], encoding='utf-8'))
    jmeter = json.load(open(args[1], encoding='utf-8'))
    read = set(k for k in jmeter if k != 'Total')
    differ = [s['name'] for s in wir['samplers'] if s['name'] not in read]
    print('differ=%d' % len(differ))
    for name in differ:
        print('wir=' + name.encode('ascii', 'backslashreplace').decode('ascii'))


def cmd_total(args):
    d = json.load(open(args[0], encoding='utf-8'))
    print('samples=%s errors=%s' % (d.get('totalSamples'), d.get('totalErrors')))


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    commands = {'rows': cmd_rows, 'cut': cmd_cut, 'drop-last': cmd_drop_last, 'page': cmd_page,
                'labels': cmd_labels, 'total': cmd_total}
    if sys.argv[1] not in commands:
        raise SystemExit(__doc__)
    commands[sys.argv[1]](sys.argv[2:])


if __name__ == '__main__':
    main()
