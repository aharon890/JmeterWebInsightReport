#!/usr/bin/env python3
"""Distributed runs (M-WIR-ROBUSTNESS-03, run-error-tests.sh N26 and N27, check family W28).

Two jmeter-server engines on 127.0.0.1 and a controller with -R run test-plans/distributed-runs-test.jmx. Each
engine writes every sample it made to its own file, with JMeter's own CSVSaveService, before anything crosses RMI
(the plan's JSR223 Listener, which JMeter leaves on the engine). Those two files are the oracle: JMeter's Aggregate
Report over each (R07's referee) is that engine's own report, and over their union the whole run's. WIR's output is
never the expected value.

    distributed-runs.py prepare <run dir>
        engine-a.read.csv, engine-b.read.csv  each engine's own file as the checks read it (CR removed)
        engines-union.csv                     the header and every row of both, ordered by time stamp
        results-whole-rows.jtl                the controller's results.jtl less a last row cut short
        Under WIR_ROBUSTNESS_PLANT=lose-row each engine's file is read less its first row.

    distributed-runs.py check N26|N27 <run dir> <threads> <loops>
        Prints one line a check, tab-separated: case, sub-case, PASS|FAIL|KNOWN, note; the runner reads the
        FAIL lines. A check that compared nothing is a FAIL, never a PASS. It reads what run-error-tests.sh left in <run dir>:
        the files above, ref-a.csv, ref-b.csv and ref-controller.csv (the referee's tables), *.referee.txt (the
        summary line of each referee_check), console.log and jmeter.log (the controller's), g/report.html,
        kill.txt and controller.txt (N27), g-cut.said.txt (what -g over the cut file told its reader, N27).

The plan's shape: each engine runs threads x loops iterations of GET fast, GET slow and POST order, and engine a a
fourth sampler; POST order fails on every 4th iteration of each thread. So engine a makes threads x loops x 4 rows
and engine b threads x loops x 3, with threads x (loops // 4) errors each.
"""
import csv
import io
import os
import re
import sys

# Known differences, each a candidate of M-WIR-ROBUSTNESS-03: the case stays green while today's behaviour is seen,
# says so, and FAILs the day it changes (the known-difference pattern of run-family-fh-tests.sh H12). Empty a marker
# once its difference is gone. WIR_ROBUSTNESS_PLANT=known-gone reads every one as gone.
KNOWN = {
    'one-report-per-engine': 'C-0339',  # each engine has its own listener clone: one report each, to one path
    'max-threads-one-engine': 'C-0340',  # Max Threads is the busiest engine's count, not every engine's together
}
PLANT = os.environ.get('WIR_ROBUSTNESS_PLANT', '')
KILL_AT = 150   # N27 kills engine b once it wrote this many rows of its own


def out(case, sub, status, note):
    print('%s\t%s\t%s\t%s' % (case, sub, status, ' '.join(str(note).split())))


def known(key, seen):
    """KNOWN or GONE when the marker is set, NONE when empty; known-gone reads every difference as gone."""
    if PLANT == 'known-gone':
        seen = False
    if not KNOWN.get(key):
        return 'NONE'
    return 'KNOWN' if seen else 'GONE'


def read_text(path):
    try:
        with open(path, 'rb') as f:
            return f.read().decode('utf-8', 'replace')
    except OSError:
        return None


def rows_of(path):
    """(header, [row lines]) of a results file, CR removed, a last line with no newline left out."""
    text = read_text(path)
    if text is None:
        return None, None
    text = text.replace('\r', '')
    lines = text.split('\n')
    if lines and lines[-1] == '':
        lines.pop()
    elif lines:
        lines.pop()   # cut short: no newline after it
    if not lines:
        return None, []
    return lines[0], lines[1:]


def write_rows(path, header, rows):
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        f.write(header + '\n')
        for r in rows:
            f.write(r + '\n')


def time_of(row):
    try:
        return int(row.split(',', 1)[0])
    except ValueError:
        return 0


def prepare(run):
    header = None
    union = []
    for e in ('a', 'b'):
        h, rows = rows_of(os.path.join(run, 'engine-%s.csv' % e))
        if h is None:
            print('no engine-%s.csv in %s' % (e, run), file=sys.stderr)
            return 1
        if PLANT == 'lose-row' and rows:
            rows = rows[1:]
        write_rows(os.path.join(run, 'engine-%s.read.csv' % e), h, rows)
        header = header or h
        union.extend(rows)
    union.sort(key=lambda r: (time_of(r), r))
    write_rows(os.path.join(run, 'engines-union.csv'), header, union)
    raw = read_text(os.path.join(run, 'results.jtl'))
    if raw is not None:
        h, rows = rows_of(os.path.join(run, 'results.jtl'))
        if h is not None:
            # the controller's own bytes, less a cut last row: the line ends JMeter wrote are kept
            text = raw
            if not text.endswith('\n'):
                text = text[:text.rfind('\n') + 1]
            with open(os.path.join(run, 'results-whole-rows.jtl'), 'w', encoding='utf-8', newline='') as f:
                f.write(text)
    return 0


def table(path):
    """The referee's table: {label: row dict}, TOTAL included."""
    text = read_text(path)
    if text is None:
        return None
    return {r['label']: r for r in csv.DictReader(io.StringIO(text))}


def referred(run, name):
    """(passes, fails, line) of a referee_check summary, or None."""
    text = read_text(os.path.join(run, name + '.referee.txt'))
    if text is None:
        return None
    m = re.search(r'(\d+) checks: (\d+) pass, (\d+) fail', text)
    if not m:
        return None
    return int(m.group(2)), int(m.group(3)), m.group(0)


def whole(ref):
    return ref is not None and ref[0] > 0 and ref[1] == 0


def multiset(rows):
    m = {}
    for r in rows:
        m[r] = m.get(r, 0) + 1
    return m


def peak_together(files):
    """The most threads running at once, every engine together: at each sample's time stamp, the sum over engines
    of the thread count (allThreads) of that engine's latest sample, an engine counting 0 after its last one."""
    events = []
    last = {}
    for i, path in enumerate(files):
        text = read_text(path)
        if text is None:
            return None
        reader = csv.DictReader(io.StringIO(text.replace('\r', '')))
        for r in reader:
            try:
                t, n = int(r['timeStamp']), int(r['allThreads'])
            except (KeyError, TypeError, ValueError):
                continue
            events.append((t, i, n))
            last[i] = max(last.get(i, t), t)
    if not events:
        return None
    events.sort()
    now, best = {}, 0
    for t, i, n in events:
        now[i] = n
        for j in list(now):
            if last[j] < t:
                del now[j]
        best = max(best, sum(now.values()))
    return best


def peak_each(path):
    text = read_text(path)
    if text is None:
        return None
    best = None
    for r in csv.DictReader(io.StringIO(text.replace('\r', ''))):
        try:
            n = int(r['allThreads'])
        except (KeyError, TypeError, ValueError):
            continue
        best = n if best is None else max(best, n)
    return best


def tile(page, label):
    """The value a Summary tile shows above its label, as the page's HTML writes it."""
    text = read_text(page)
    if text is None:
        return None
    m = re.search(r'<div class="card-value"[^>]*>\s*([^<]*?)\s*</div>\s*<div class="card-label"[^>]*>\s*'
                  + re.escape(label) + r'\s*</div>', text)
    return m.group(1) if m else None


def count(path, needle):
    text = read_text(path)
    return None if text is None else text.count(needle)


def check_engines(case, run, threads, loops, full_b):
    _, a = rows_of(os.path.join(run, 'engine-a.read.csv'))
    _, b = rows_of(os.path.join(run, 'engine-b.read.csv'))
    if a is None or b is None:
        out(case, 'engines', 'FAIL', 'no engine file to read (prepare did not run)')
        return None, None
    want_a, want_b = threads * loops * 4, threads * loops * 3
    errors_a = sum(1 for r in a if ',false,' in r)
    errors_b = sum(1 for r in b if ',false,' in r)
    want_err = threads * (loops // 4)
    if full_b:
        ok = len(a) == want_a and len(b) == want_b and errors_a == want_err and errors_b == want_err
        out(case, 'engines', 'PASS' if ok else 'FAIL',
            'engine a %d rows (%d errors), engine b %d (%d), where the plan makes %d (%d) and %d (%d)'
            % (len(a), errors_a, len(b), errors_b, want_a, want_err, want_b, want_err))
    return a, b


def check_n26(run, threads, loops):
    a, b = check_engines('N26', run, threads, loops, True)
    if a is None:
        return
    # every row each engine made reached the controller, and nothing else did
    _, ctl = rows_of(os.path.join(run, 'results.jtl'))
    _, itp = rows_of(os.path.join(run, 'in-test-plan.jtl'))
    if ctl is None or itp is None:
        out('N26', 'delivery', 'FAIL', 'no results.jtl or in-test-plan.jtl from the controller')
    else:
        same = multiset(ctl) == multiset(a + b)
        out('N26', 'delivery', 'PASS' if same and multiset(itp) == multiset(ctl) else 'FAIL',
            'the controller wrote %d rows, the in-test-plan writer %d; the engines made %d%s'
            % (len(ctl), len(itp), len(a) + len(b),
               '' if same else ': not the same rows'))
    # the totals against the sum of both engines' own Aggregate Reports
    ta, tb, tc = (table(os.path.join(run, n)) for n in ('ref-a.csv', 'ref-b.csv', 'ref-controller.csv'))
    if not ta or not tb or not tc:
        out('N26', 'sums', 'FAIL', 'a referee table is missing')
    else:
        bad = []
        for label in sorted(set(ta) | set(tb) | set(tc)):
            for col in ('samples', 'errors'):
                s = int((ta.get(label) or {}).get(col, 0)) + int((tb.get(label) or {}).get(col, 0))
                c = int((tc.get(label) or {}).get(col, 0))
                if s != c:
                    bad.append('%s %s %d+%d=%d, the controller %d' % (label, col, int((ta.get(label) or {}).get(col, 0)),
                                                                      int((tb.get(label) or {}).get(col, 0)), s, c))
        tot = tc.get('TOTAL', {})
        out('N26', 'sums', 'FAIL' if bad or len(tc) < 2 else 'PASS',
            ('; '.join(bad[:3])) if bad else
            'each label and TOTAL: engine a + engine b = the controller (TOTAL %s samples, %s errors), %d table rows compared'
            % (tot.get('samples'), tot.get('errors'), len(tc)))
    # -g over the controller's file, held to JMeter's Aggregate Report over both engines' own rows
    g = referred(run, 'g-vs-engines')
    out('N26', 'g', 'PASS' if whole(g) else 'FAIL',
        ('-g of the controller\'s file against both engines\' own rows: ' + (g[2] if g else 'the referee said nothing')))
    # the listener's report, held to the same
    lw, la, lb = (referred(run, n) for n in ('listener-vs-engines', 'listener-vs-a', 'listener-vs-b'))
    oks = count(os.path.join(run, 'console.log'), 'WEB-INSIGHT-REPORT: OK')
    if lw is None or oks is None:
        out('N26', 'listener', 'FAIL', 'no listener report or console to read')
    else:
        one = 'a' if whole(la) else ('b' if whole(lb) else None)
        seen = one is not None and not whole(lw) and oks == 2
        k = known('one-report-per-engine', seen)
        if k == 'KNOWN':
            out('N26', 'listener', 'KNOWN',
                'known: %s, %d reports written to one path; the one kept is engine %s\'s own run only (%s), not '
                'the whole run (%s)' % (KNOWN['one-report-per-engine'], oks, one,
                                        (la if one == 'a' else lb)[2], lw[2]))
        elif k == 'GONE':
            out('N26', 'listener', 'FAIL',
                'the known difference is gone (%d report(s) announced; whole run: %s): empty '
                'KNOWN one-report-per-engine and expect one report of the whole run' % (oks, lw[2]))
        else:
            out('N26', 'listener', 'PASS' if whole(lw) and oks == 1 else 'FAIL',
                '%d report(s) announced; against both engines\' own rows: %s' % (oks, lw[2]))
    # Max Threads: every engine's threads together, as the docs count every thread group together
    want = peak_together([os.path.join(run, 'engine-a.read.csv'), os.path.join(run, 'engine-b.read.csv')])
    each = [peak_each(os.path.join(run, 'engine-%s.read.csv' % e)) for e in ('a', 'b')]
    shown = tile(os.path.join(run, 'g', 'report.html'), 'Max Threads')
    if want is None or shown is None or None in each:
        out('N26', 'max-threads', 'FAIL', 'no Max Threads tile or no thread counts to compare')
    else:
        seen = shown == str(max(each)) and want > max(each)
        k = known('max-threads-one-engine', seen)
        what = ('the -g page\'s Max Threads tile reads %s; the engines ran %d and %d, %d at once together'
                % (shown, each[0], each[1], want))
        if k == 'KNOWN':
            out('N26', 'max-threads', 'KNOWN', 'known: %s, %s' % (KNOWN['max-threads-one-engine'], what))
        elif k == 'GONE':
            out('N26', 'max-threads', 'FAIL', what + ': the known difference is gone, empty KNOWN '
                'max-threads-one-engine and expect every engine together')
        else:
            out('N26', 'max-threads', 'PASS' if shown == str(want) else 'FAIL', what)


def check_n27(run, threads, loops):
    a, b = check_engines('N27', run, threads, loops, False)
    if a is None:
        return
    full_a, full_b = threads * loops * 4, threads * loops * 3
    kill = (read_text(os.path.join(run, 'kill.txt')) or '').strip()
    ctl_said = (read_text(os.path.join(run, 'controller.txt')) or 'nothing recorded').strip()
    m = re.search(r'killed at (\d+)', kill)
    at = int(m.group(1)) if m else None
    ok = at is not None and at >= KILL_AT and len(b) < full_b and len(a) == full_a
    out('N27', 'kill', 'PASS' if ok else 'FAIL',
        'engine b %s, %d own rows by its end of %d; engine a %d of %d; the controller: %s'
        % ('killed at %d own rows' % at if at is not None else 'not killed (%s)' % (kill or 'no kill.txt'),
           len(b), full_b, len(a), full_a, ctl_said))
    # every whole row the controller wrote is a row an engine made
    _, ctl = rows_of(os.path.join(run, 'results.jtl'))
    if not ctl:
        out('N27', 'delivery', 'FAIL', 'no row in the controller\'s results.jtl')
        ctl = []
    else:
        made = multiset(a + b)
        got = multiset(ctl)
        own_a = set(a)
        extra = sum(n - made.get(r, 0) for r, n in got.items() if n > made.get(r, 0))
        from_a = sum(n for r, n in got.items() if r in own_a)
        out('N27', 'delivery', 'PASS' if extra == 0 else 'FAIL',
            'the controller wrote %d whole rows, %d of them engine a\'s, %d engine b\'s; %d not made by an engine'
            % (len(ctl), from_a, len(ctl) - from_a - extra, extra))
    # the listener: the docs say no report and a WARN naming the host it waits on
    report = os.path.join(run, 'listener', 'report.json')
    has_report = os.path.exists(report)
    waits = count(os.path.join(run, 'jmeter.log'), 'waiting on 1 more host(s)')
    la = referred(run, 'listener-vs-a')
    own_a = set(a)
    b_in_ctl = sum(1 for r in ctl if r not in own_a)
    seen = has_report and whole(la) and not waits
    k = known('one-report-per-engine', seen)
    if k == 'KNOWN':
        out('N27', 'listener', 'KNOWN',
            'known: %s, a report of engine a\'s own run only (%s) and no WARN, where FEATURES.md says no report and '
            'a WARN; engine b\'s %d rows that reached the controller are in no report'
            % (KNOWN['one-report-per-engine'], la[2], b_in_ctl))
    elif k == 'GONE':
        out('N27', 'listener', 'FAIL',
            'the known difference is gone (report %s, WARN %s time(s)): empty KNOWN one-report-per-engine and '
            'expect no report and the WARN once' % ('written' if has_report else 'not written', waits))
    else:
        out('N27', 'listener', 'PASS' if not has_report and waits == 1 else 'FAIL',
            'report %s; the WARN "waiting on 1 more host(s)" %s time(s)'
            % ('written' if has_report else 'not written', waits))
    # the controller's file: a last row cut short is refused by JMeter's reader, naming the line
    raw = read_text(os.path.join(run, 'results.jtl')) or ''
    cut = bool(raw) and not raw.endswith('\n')
    if cut:
        said = read_text(os.path.join(run, 'g-cut.said.txt')) or ''
        lines = raw.replace('\r', '').count('\n') + 1
        named = re.search(r'line %d\b' % lines, said) is not None
        out('N27', 'cut', 'PASS' if named and not os.path.exists(os.path.join(run, 'g-cut', 'report.html'))
            else 'FAIL',
            '-g over the controller\'s file, its line %d cut short: %s'
            % (lines, 'refused, naming the line' if named else 'not refused naming the line'))
    # -g over the controller's whole rows, held to JMeter's Aggregate Report over the same rows
    g = referred(run, 'g-vs-whole-rows')
    out('N27', 'g', 'PASS' if whole(g) else 'FAIL',
        '-g of the controller\'s whole rows (%s): %s' % ('its file less the cut row' if cut else 'its file',
                                                         g[2] if g else 'the referee said nothing'))


def main(argv):
    if len(argv) >= 2 and argv[0] == 'prepare':
        return prepare(argv[1])
    if len(argv) == 5 and argv[0] == 'check' and argv[1] in ('N26', 'N27'):
        threads, loops = int(argv[3]), int(argv[4])
        (check_n26 if argv[1] == 'N26' else check_n27)(argv[2], threads, loops)
        return 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
