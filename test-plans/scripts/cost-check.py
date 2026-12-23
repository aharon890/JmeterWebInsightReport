"""The cost tests' reader and judge (run-cost-tests.sh, L01-L07): what one `jmeter -g` build or one listener run cost.

usage:
  cost-check.py build <run dir>                  facts of one -g build, as key=value
  cost-check.py load <run dir>                   facts of one -n run, from JMeter's summariser, as key=value
  cost-check.py judge <case> <args...>           one verdict: "<PASS|FAIL|KNOWN>\t<note>"

A run dir holds what the runner left: jmeter.log, console.log, exit (JMeter's exit code), wall (seconds), gc.log
(-Xlog:gc), probe.json (CostProbe, a Java agent) and, for a build, report/. Nothing here reads WIR's own numbers
as the answer: the times are JMeter's own log lines, the memory the JVM's (GC log, the agent), the sizes the file
system's, the load JMeter's summariser's.

The build's two parts come from jmeter.log. JMeter's ReportGenerator reads the file and runs its consumers, then
each exporter in turn and logs "Exporting data using exporter:'<name>'" as it starts one; WIR's exporter re-reads the
file itself and logs "WEB-INSIGHT-REPORT:" when it is done. WIR's part is the time between the two lines, JMeter's
the rest of the build: the dashboard a user gets without WIR.

judge cases (limits are given by the runner, which holds them with their reasons):
  build-ok <dir> <heap>                          L01, L07: exit 0, the OK marker, a sidecar, no OutOfMemoryError
  wir-share <dir> <limit>                        L02: WIR's part / JMeter's part <= limit
  sizes <dir> <html> <sidecar> <json>            L03: each file at most its bytes
  draw <draw.json> <seconds>                     L04: median first chart and median all Summary charts <= seconds
  fixed-load <with dir> <without dir> <count share> <mean ms> <end seconds> <planned samples>   L05
  unthrottled <with dir> <without dir> <share>   L06: throughput with the listener >= share of without
"""
import datetime as dt
import json
import os
import re
import sys

STAMP = re.compile(r'^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d,\d{3}) ')
# JMeter's summariser, final line: "summary =   6000 in 00:00:30 =  199.9/s Avg:    20 Min:    20 Max:    25 Err:     0 (0.00%)"
SUMMARY = re.compile(r'summary =\s+(\d+) in (\d\d):(\d\d):(\d\d) =\s+([\d.]+)/s Avg:\s+(\d+) Min:\s+(\d+) Max:\s+(\d+) '
                     r'Err:\s+(\d+) \(([\d.]+)%\)')


def read(path):
    try:
        with open(path, encoding='utf-8', errors='replace') as f:
            return f.read()
    except OSError:
        return ''


def number(path, default=None):
    text = read(path).strip()
    try:
        return float(text)
    except ValueError:
        return default


def size(path):
    return os.path.getsize(path) if os.path.isfile(path) else None


def probe(run):
    try:
        return json.loads(read(os.path.join(run, 'probe.json')))
    except ValueError:
        return {}


def gc_after_max(run):
    """The largest heap after a collection (MB), from -Xlog:gc: what the build still held, not what it allocated."""
    best = None
    for m in re.finditer(r'(\d+)M->(\d+)M\((\d+)M\)', read(os.path.join(run, 'gc.log'))):
        best = max(best or 0, int(m.group(2)))
    return best


def out_of_memory(run):
    return sum(read(os.path.join(run, n)).count('OutOfMemoryError') for n in ('jmeter.log', 'console.log'))


def build_facts(run):
    lines = read(os.path.join(run, 'jmeter.log')).splitlines()
    stamped = []
    for line in lines:
        m = STAMP.match(line)
        if m:
            stamped.append((dt.datetime.strptime(m.group(1), '%Y-%m-%d %H:%M:%S,%f'), line))
    first = next((t for t, l in stamped if 'o.a.j.r.d.ReportGenerator' in l), None)
    wir_start = next((t for t, l in stamped if "exporter:'webinsight'" in l), None)
    wir_end = next((t for t, l in stamped if 'WEB-INSIGHT-REPORT:' in l), None)
    last = stamped[-1][0] if stamped else None
    facts = {'exit': number(os.path.join(run, 'exit')), 'wall': number(os.path.join(run, 'wall'))}
    if first and wir_start and wir_end and last:
        wir = (wir_end - wir_start).total_seconds()
        facts['wirSeconds'] = round(wir, 3)
        facts['jmeterSeconds'] = round((last - first).total_seconds() - wir, 3)
    report = os.path.join(run, 'report')
    facts['ok'] = 1 if any('WEB-INSIGHT-REPORT: OK' in l for l in lines) else 0
    facts['oom'] = out_of_memory(run)
    facts['html'] = size(os.path.join(report, 'web-insight-report.html'))
    facts['sidecar'] = size(os.path.join(report, 'web-insight-data.js'))
    facts['json'] = size(os.path.join(report, 'web-insight-report.json'))
    facts['gcAfterMaxMB'] = gc_after_max(run)
    p = probe(run)
    facts['heapPeakMB'] = p.get('heapPeakMB')
    facts['cpuSeconds'] = p.get('cpuSeconds')
    return facts


def load_facts(run):
    found = SUMMARY.findall(read(os.path.join(run, 'console.log')))
    facts = {'exit': number(os.path.join(run, 'exit')), 'wall': number(os.path.join(run, 'wall'))}
    if found:
        n, h, mi, s, rate, avg, lo, hi, err, _ = found[-1]
        facts.update({'samples': int(n), 'seconds': int(h) * 3600 + int(mi) * 60 + int(s), 'rate': float(rate),
                      'avg': int(avg), 'min': int(lo), 'max': int(hi), 'errors': int(err)})
    p = probe(run)
    facts['cpuSeconds'] = p.get('cpuSeconds')
    facts['heapPeakMB'] = p.get('heapPeakMB')
    facts['gcAfterMaxMB'] = gc_after_max(run)
    facts['oom'] = out_of_memory(run)
    return facts


def kv(facts):
    return ' '.join('%s=%s' % (k, '' if v is None else v) for k, v in facts.items())


def mb(n):
    return '%.1f MB' % (n / 1e6) if n is not None else 'none'


def verdict(ok, note):
    print('%s\t%s' % ('PASS' if ok else 'FAIL', note))


def judge(case, args):
    plant = os.environ.get('WIR_COST_PLANT', '')
    if case == 'build-ok':
        run, heap = args
        f = build_facts(run)
        built = f['exit'] == 0 and f['ok'] == 1 and f['sidecar'] and f['oom'] == 0
        how = ('built in %.1f s at -Xmx%s (heap after GC at most %s MB, %s MB at its peak); sidecar %s'
               % (f['wall'] or 0, heap, f['gcAfterMaxMB'], f['heapPeakMB'], mb(f['sidecar'])))
        why = ('not built at -Xmx%s: exit %s, %s OutOfMemoryError line(s), %s'
               % (heap, 'none' if f['exit'] is None else int(f['exit']), f['oom'], 'the OK marker printed' if f['ok'] else 'no OK marker'))
        verdict(built, how if built else why)
    elif case == 'wir-share':
        run, limit = args[0], float(args[1])
        f = build_facts(run)
        if f.get('wirSeconds') is None or not f.get('jmeterSeconds'):
            verdict(False, 'no build to time: jmeter.log has no WIR exporter start and end')
            return
        wir = f['wirSeconds'] * (5 if plant == 'slow-build' else 1)
        share = wir / f['jmeterSeconds']
        verdict(share <= limit, "WIR's part %.2f s, JMeter's own dashboard %.2f s: %.2f of it (limit %.2f)"
                % (wir, f['jmeterSeconds'], share, limit))
    elif case == 'sizes':
        run, lim = args[0], [int(a) for a in args[1:4]]
        f = build_facts(run)
        got = [f['html'], f['sidecar'], f['json']]
        names = ['HTML', 'sidecar', 'JSON']
        over = [n for n, g, l in zip(names, got, lim) if g is None or g > l]
        verdict(not over, ', '.join('%s %s (limit %s)' % (n, 'missing' if g is None else '%s bytes' % g, l) for n, g, l in zip(names, got, lim))
                + ('; over or missing: ' + ', '.join(over) if over else ''))
    elif case == 'draw':
        path, limit = args[0], float(args[1])
        try:
            d = json.loads(read(path).strip().splitlines()[-1])
        except (ValueError, IndexError):
            verdict(False, 'no measurement: %s' % read(path).strip()[:200])
            return
        if 'error' in d:
            verdict(False, 'the Summary charts did not draw: %s' % d['error'])
            return
        first, every = d['firstChart']['median'], d['median']
        verdict(first <= limit and every <= limit, 'first chart %.2f s, every Summary chart %.2f s (median of %d; limit %.1f s)'
                % (first, every, len(d['runs']), limit))
    elif case == 'fixed-load':
        w, wo = load_facts(args[0]), load_facts(args[1])
        share, mean_ms, end_s, planned = float(args[2]), float(args[3]), float(args[4]), int(args[5])
        if 'samples' not in w or 'samples' not in wo:
            verdict(False, 'no summariser total: with %s, without %s' % (w.get('samples'), wo.get('samples')))
            return
        apart = abs(w['samples'] - wo['samples']) / max(wo['samples'], 1)
        near_plan = abs(wo['samples'] - planned) / planned <= 0.05
        mean_gap = abs(w['avg'] - wo['avg'])
        end_gap = (w['wall'] or 0) - (wo['wall'] or 0)
        ok = (apart <= share and near_plan and mean_gap <= mean_ms and w['errors'] == 0 and wo['errors'] == 0
              and end_gap <= end_s)
        verdict(ok, 'summariser with the listener %d samples, %.1f/s, Avg %d ms, Err %d; without %d, %.1f/s, Avg %d ms, '
                'Err %d (plan %d); apart %.1f%% (limit %.0f%%), mean %d ms apart (limit %d); JMeter ran %.1f s longer '
                'with it (limit %.0f s); CPU %s s with, %s s without'
                % (w['samples'], w['rate'], w['avg'], w['errors'], wo['samples'], wo['rate'], wo['avg'], wo['errors'],
                   planned, apart * 100, share * 100, mean_gap, mean_ms, end_gap, end_s, w['cpuSeconds'],
                   wo['cpuSeconds']))
    elif case == 'unthrottled':
        w, wo = load_facts(args[0]), load_facts(args[1])
        share = float(args[2])
        if not w.get('rate') or not wo.get('rate'):
            verdict(False, 'no summariser rate: with %s, without %s' % (w.get('rate'), wo.get('rate')))
            return
        got = w['rate'] / wo['rate']
        per = (1 / w['rate'] - 1 / wo['rate']) * 1e6
        verdict(got >= share, 'one thread, no sleep, no timer: %.1f/s with the listener, %.1f/s without: %.2f of it '
                '(limit %.2f), %.1f us a sample' % (w['rate'], wo['rate'], got, share, per))
    else:
        print('FAIL\tunknown case %s' % case)


def main(argv):
    if len(argv) < 3:
        print(__doc__)
        return 2
    if argv[1] == 'build':
        print(kv(build_facts(argv[2])))
    elif argv[1] == 'load':
        print(kv(load_facts(argv[2])))
    elif argv[1] == 'judge':
        judge(argv[2], argv[3:])
    else:
        print(__doc__)
        return 2
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
