#!/usr/bin/env python3
"""Hostile text (M-WIR-SECURITY-01, run-error-tests.sh N28-N32, check family W30).

Text a tester does not control (a server's answer, an address, a name in a test file, another tool's
record, a file beside the report) reaches the report through a real run, and the generator's list is the
oracle: each field carries a marker that, written into the page as markup, makes an element (an img with a
data: address, a <b>, an <svg>) or calls ws1Mark(<field>) (a function the page reader defines, which only
writes to the console). A marker is shown as text, or it is a FAIL. Nothing in a marker reaches the network.
The collector's bearer token is a dummy one, made here, recorded only by its length.

    hostile-text.py generate <dir>
        fields.json         every field: its id, where it enters, its marker
        values.json         the strings hostile-text-test.jmx reads (label, code, message, address, ...)
        body.html, body.json  the stand-in server's two answers (HTTP 500)
        annotations.json    notes, timeline markers, a client rule, a sampler note, the server side
        annotations-compare.json  the same and a client rule that cannot run (its id, description and metric hostile)
        hostile.properties  the report title (JMeter's -q), so no shell ever quotes it
        token.txt           the dummy bearer token (40 characters)

    hostile-text.py csv <dir> <results.jtl>
        metrics.csv         the server side's points over the run's window: component, query and instance hostile

    hostile-text.py serve <dir> <port from> <port to>
        a stand-in Prometheus HTTP API on 127.0.0.1 (the first free port; writes prometheus.port), until
        <dir>/prometheus.stop exists or 300 s pass. /ok/api/v1 answers query_range and targets and needs the
        token; /unauthorized/api/v1 answers 401 with a page that echoes the Authorization header it got;
        /echo/api/v1 answers 400 with Prometheus' JSON error naming it; /echo-url/api/v1 answers 400 naming the
        address it was asked. Each request is a line of prometheus-requests.jsonl: its path (no query), and of
        the Authorization header only its length and whether it carried the token.

    hostile-text.py sidecars <gen dir> <report dir> <out dir>
        foreign/            the report beside a payload of another run whose id and name are markers

    hostile-text.py k6-script <dir>
        hostile.js          the k6 script test-plans/hostile-text/k6/record.sh runs (names: the K01-K03 markers)

    hostile-text.py check <case> <gen dir> <run dir>
        N28 the listener's report, N29 the -g reports (the server side; a baseline and a rule that cannot run), N30
        the run's own sidecar report and that report beside a hostile sidecar of another run, N31 the collector's
        token, N32 a k6 run. Prints one line a check, tab-separated: case,
        sub-case, PASS|FAIL, note. A check that compared nothing is a FAIL, never a PASS.

WIR_SECURITY_PLANT=<fault> plants a fault on the side read from WIR, to show the checks red: escape-off and
banner-markup are planted by hostile-text-page.js in a copy of the page; token-printed (every console and file
the token check reads carries the token once more: N31 must fail) is planted here.
"""
import json
import os
import re
import sys
import time

PLANT = os.environ.get('WIR_SECURITY_PLANT', '')
TOKEN_LEN = 40
# The fields, in the order the page reader reports them. Where: listener and/or g (the -g report), k6, sidecar.
FIELDS = [
    ('T01', 'report title', 'listener g compare'),
    ('T02', 'sampler label', 'listener g compare'),
    ('T03', 'response code', 'listener g compare'),
    ('T04', 'response message', 'listener g compare'),
    ('T05', 'response body, HTML', 'listener'),
    ('T06', 'response body, JSON key and value', 'listener'),
    ('T07', 'address (query string)', 'listener g compare'),
    ('T08', 'response header (not kept: FEATURES.md, Error Details)', ''),
    ('T09', 'request header ("Request headers are not captured in either mode", FEATURES.md)', ''),
    ('T10', 'assertion failure message (in the payload, shown nowhere)', ''),
    ('T11', 'thread group name', 'listener g compare'),
    ('T12', 'test notes (markdown)', 'listener g compare'),
    ('T13', 'timeline marker label', 'listener g compare'),
    ('T14', 'timeline marker description', 'listener g compare'),
    ('T15', 'timeline marker type', 'listener g compare'),
    ('T16', 'client rule id', 'listener g compare'),
    ('T17', 'client rule description', 'listener g compare'),
    ('T18', 'sampler note', 'listener g compare'),
    ('T19', 'server component id', 'g compare'),
    ('T20', 'server component description', 'g compare'),
    ('T21', 'server assert id', 'g compare'),
    ('T22', 'server assert description', 'g compare'),
    ('T23', 'server assert query', 'g compare'),
    ('T24', 'server assert unit', 'g compare'),
    ('T25', 'server instance label', 'g'),
    ('T26', 'id of a client rule that cannot run', 'compare'),
    ('T27', 'description of a client rule that cannot run', 'compare'),
    ('T28', 'unknown metric a client rule names', 'compare'),
    ('K01', 'k6 request name', 'k6'),
    ('K02', 'k6 group name', 'k6'),
    ('K03', 'k6 check name', 'k6'),
    ('S01', 'foreign payload run id', 'sidecar'),
    ('S02', 'foreign payload test name', 'sidecar'),
]
# Kept short where a reader limits the length (an id, a unit): each still makes an element and calls ws1Mark
SHORT = {'T03', 'T15', 'T16', 'T19', 'T21', 'T23', 'T24', 'T25', 'T26', 'T28', 'S01'}
# Fields fixed in a file that cannot read the generator's list: the plan's thread group name, the k6 record
STATIC = {'T11'}


def marker(fid):
    """The field's marker. No comma (CSV), no backslash, no newline, ASCII only."""
    if fid in SHORT:
        return ('ws1-%s<img src="data:x" onerror="ws1Mark(\'%s\')"><b data-ws1="%s">%s</b>'
                '"><svg data-ws1="%s-q" onload="ws1Mark(\'%s-q\')">\');ws1Mark(\'%s-j\');(\'') % ((fid,) * 7)
    return ('ws1-%s <img src="data:x" onerror="ws1Mark(\'%s\')"><b data-ws1="%s">%s</b>'
            ' "><svg data-ws1="%s-q" onload="ws1Mark(\'%s-q\')"> \');ws1Mark(\'%s-j\');(\''
            ' &quot;&#39; [[${7*191}]] __${7*191}__ </script><script>ws1Mark(\'%s-s\')</script> end') % ((fid,) * 8)


def generate(d):
    os.makedirs(d, exist_ok=True)
    m = {fid: marker(fid) for fid, _, _ in FIELDS}
    fields = [{'id': fid, 'where': where, 'in': ins.split(), 'marker': m[fid]} for fid, where, ins in FIELDS]
    write_json(os.path.join(d, 'fields.json'), {'fields': fields})
    values = {fid: m[fid] for fid in ('T02', 'T03', 'T04', 'T05', 'T07', 'T08', 'T09', 'T10')}
    write_json(os.path.join(d, 'values.json'), values)
    with open(os.path.join(d, 'body.html'), 'w', encoding='utf-8', newline='\n') as f:
        f.write('<!DOCTYPE html><html><head><title>%s</title></head><body><h1>500</h1><p>%s</p></body></html>\n'
                % (m['T05'], m['T05']))
    write_json(os.path.join(d, 'body.json'), {m['T06']: m['T06'], 'n': 1, 'ok': False, 'nothing': None})
    now = int(time.time() * 1000)
    label = m['T02']
    notes = ('## %s\n\n**bold %s**\n\n- a list item %s\n\n`code %s`\n\n[a link](javascript:ws1Mark(\'T12-l\'))'
             ' <a href="javascript:ws1Mark(\'T12-a\')">raw</a>\n') % ((m['T12'],) * 4)
    ann = {
        'version': '1.0',
        'testNotes': notes,
        'samplerNotes': {label: m['T18']},
        'timelineMarkers': [
            {'timestamp': now + 4000, 'label': m['T13'], 'type': m['T15'], 'description': m['T14']},
            {'timestamp': now + 6000, 'label': m['T13'], 'type': 'warning', 'description': m['T14']},
        ],
        'assertions': [
            {'id': m['T16'], 'description': m['T17'], 'target': {'sampler': label}, 'metric': 'errorRate',
             'fail': {'gt': 10.0}},
            {'id': 'ws1-every-p95', 'description': m['T17'], 'target': {'match': '*'}, 'metric': 'p95',
             'warn': {'gt': 0.0}},
        ],
        'serverMetrics': {
            'components': {m['T19']: {'type': 'custom', 'description': m['T20']}},
            'asserts': [
                {'id': m['T21'], 'description': m['T22'], 'component': m['T19'], 'query': m['T23'],
                 'unit': m['T24'], 'reduce': {'kind': 'max'}, 'across': 'max', 'warn': {'gt': 1}, 'fail': {'gt': 2}},
            ],
        },
    }
    write_json(os.path.join(d, 'annotations.json'), ann)
    # The -g report compared with a baseline: the same file and one client rule that cannot run (an unknown metric)
    broken = json.loads(json.dumps(ann))
    broken['assertions'].append({'id': m['T26'], 'description': m['T27'], 'target': {'sampler': label},
                                 'metric': m['T28'], 'fail': {'gt': 1.0}})
    write_json(os.path.join(d, 'annotations-compare.json'), broken)
    with open(os.path.join(d, 'hostile.properties'), 'w', encoding='ascii', newline='\n') as f:
        f.write('webinsight.report.title=%s\n' % m['T01'])
    # A dummy token: letters and digits, made here, never a real one
    seed = (now % 1000003) or 7
    alphabet = 'abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789'
    tok = []
    for _ in range(TOKEN_LEN):
        seed = (seed * 48271) % 2147483647
        tok.append(alphabet[seed % len(alphabet)])
    with open(os.path.join(d, 'token.txt'), 'w', encoding='ascii', newline='') as f:
        f.write('ws1dummy' + ''.join(tok)[8:])
    print('hostile-text: %d fields, the token %d characters' % (len(fields), TOKEN_LEN))
    return 0


def write_json(path, obj):
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        json.dump(obj, f, ensure_ascii=True, indent=1)


def load(path):
    try:
        with open(path, encoding='utf-8') as f:
            return json.load(f)
    except (OSError, ValueError):
        return None


def read_text(path):
    try:
        with open(path, encoding='utf-8', errors='replace') as f:
            return f.read()
    except OSError:
        return None


def jtl_window(jtl):
    first = last = None
    with open(jtl, encoding='utf-8', errors='replace') as f:
        head = f.readline().strip().split(',')
        ts = head.index('timeStamp')
        el = head.index('elapsed')
        for line in f:
            parts = line.split(',')
            try:
                t, e = int(parts[ts]), int(parts[el])
            except (ValueError, IndexError):
                continue
            first = t if first is None else min(first, t)
            last = t + e if last is None else max(last, t + e)
    return first, last


def csv_points(d, jtl):
    m = {f['id']: f['marker'] for f in load(os.path.join(d, 'fields.json'))['fields']}
    first, last = jtl_window(jtl)
    if first is None:
        print('hostile-text: no samples in %s' % jtl, file=sys.stderr)
        return 1

    def q(s):
        return '"' + s.replace('"', '""') + '"'
    rows = ['time,component,metric,instance,value']
    t, i = first - (first % 1000), 0
    while t <= last + 1000:
        rows.append('%d,%s,%s,%s,%d' % (t, q(m['T19']), q(m['T23']), q(m['T25']), 1 + (i % 3)))
        t += 1000
        i += 1
    with open(os.path.join(d, 'metrics.csv'), 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(rows) + '\n')
    print('hostile-text: %d points from %d to %d' % (len(rows) - 1, first, last))
    return 0


def serve(d, port_from, port_to):
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
    from urllib.parse import urlsplit, parse_qs
    token = read_text(os.path.join(d, 'token.txt')) or ''
    m = {f['id']: f['marker'] for f in load(os.path.join(d, 'fields.json'))['fields']}
    log_path = os.path.join(d, 'prometheus-requests.jsonl')

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def answer(self, code, ctype, body):
            b = body.encode('utf-8')
            self.send_response(code)
            self.send_header('Content-Type', ctype)
            self.send_header('Content-Length', str(len(b)))
            self.end_headers()
            self.wfile.write(b)

        def do_GET(self):
            self.handle_one()

        def do_POST(self):
            n = int(self.headers.get('Content-Length') or 0)
            self.post = self.rfile.read(n).decode('utf-8', 'replace') if n else ''
            self.handle_one()

        def handle_one(self):
            u = urlsplit(self.path)
            auth = self.headers.get('Authorization') or ''
            args = parse_qs(u.query)
            if getattr(self, 'post', ''):
                args.update(parse_qs(self.post))
            with open(log_path, 'a', encoding='utf-8') as f:
                f.write(json.dumps({'path': u.path, 'authLength': len(auth),
                                    'authCarriesToken': bool(token) and auth == 'Bearer ' + token,
                                    'queryLength': len(u.query)}) + '\n')
            parts = u.path.split('/')
            mode = parts[1] if len(parts) > 1 else ''
            last = parts[-1]
            if mode == 'unauthorized':
                return self.answer(401, 'text/html', '<html><body><h1>401</h1><p>refused: %s</p></body></html>' % auth)
            if mode == 'echo':
                return self.answer(400, 'application/json', json.dumps(
                    {'status': 'error', 'errorType': 'bad_data', 'error': 'refused the header ' + auth}))
            if mode == 'echo-url':
                return self.answer(400, 'application/json', json.dumps(
                    {'status': 'error', 'errorType': 'bad_data', 'error': 'refused ' + self.path}))
            if mode != 'ok':
                return self.answer(404, 'text/plain', 'not here')
            if auth != 'Bearer ' + token:
                return self.answer(401, 'application/json', json.dumps(
                    {'status': 'error', 'errorType': 'unauthorized', 'error': 'no token'}))
            if last == 'targets':
                return self.answer(200, 'application/json', json.dumps({'status': 'success', 'data': {
                    'activeTargets': [{'labels': {'job': 'ws1'}, 'scrapeInterval': '1s', 'health': 'up',
                                       'scrapeUrl': 'http://127.0.0.1:1/metrics'}], 'droppedTargets': []}}))
            if last == 'query_range':
                try:
                    start = float(args['start'][0])
                    end = float(args['end'][0])
                    step = float(re.sub(r'[^0-9.]', '', args.get('step', ['1'])[0]) or 1)
                except (KeyError, ValueError):
                    return self.answer(400, 'application/json', json.dumps(
                        {'status': 'error', 'errorType': 'bad_data', 'error': 'start, end and step'}))
                values, t, i = [], start, 0
                while t <= end and i < 11000:
                    values.append([round(t, 3), str(1 + (i % 3))])
                    t += step
                    i += 1
                return self.answer(200, 'application/json', json.dumps({'status': 'success', 'data': {
                    'resultType': 'matrix', 'result': [{'metric': {'instance': m['T25'], 'job': 'ws1'},
                                                         'values': values}]}}))
            return self.answer(404, 'application/json', json.dumps({'status': 'error', 'error': 'not here'}))

    server = None
    for p in range(port_from, port_to + 1):
        try:
            server = ThreadingHTTPServer(('127.0.0.1', p), H)
            break
        except OSError:
            continue
    if server is None:
        print('hostile-text: no free port from %d to %d' % (port_from, port_to), file=sys.stderr)
        return 1
    server.timeout = 0.2
    with open(os.path.join(d, 'prometheus.port'), 'w', encoding='ascii') as f:
        f.write(str(server.server_address[1]))
    stop = os.path.join(d, 'prometheus.stop')
    t0 = time.time()
    while not os.path.exists(stop) and time.time() - t0 < 300:
        server.handle_request()
    server.server_close()
    return 0


def sidecars(gen, report_dir, out_dir):
    names = os.listdir(report_dir)
    html = [n for n in names if n.endswith('.html') and n != 'index.html' and (n[:-5] + '-data.js') in names]
    if len(html) != 1:
        print('hostile-text: want one report beside its -data.js in %s, found %s' % (report_dir, html), file=sys.stderr)
        return 1
    data = html[0][:-5] + '-data.js'
    m = {f['id']: f['marker'] for f in load(os.path.join(gen, 'fields.json'))['fields']}
    src = read_text(os.path.join(report_dir, data))
    start = src.index('{')
    end = src.rindex('}')
    payload = json.loads(src[start:end + 1])
    payload['runId'] = m['S01']
    payload['runTestName'] = m['S02']
    d = os.path.join(out_dir, 'foreign')
    os.makedirs(d, exist_ok=True)
    with open(os.path.join(report_dir, html[0]), encoding='utf-8') as f, \
            open(os.path.join(d, html[0]), 'w', encoding='utf-8', newline='') as g:
        g.write(f.read())
    with open(os.path.join(d, data), 'w', encoding='utf-8', newline='\n') as f:
        f.write(src[:start] + json.dumps(payload, ensure_ascii=False) + src[end + 1:])
    print('hostile-text: a foreign %s beside %s' % (data, html[0]))
    return 0


def k6_script(d):
    m = {fid: marker(fid) for fid in ('K01', 'K02', 'K03')}
    js = '''import http from 'k6/http';
import { check, group, sleep } from 'k6';
// M-WIR-SECURITY-01: hostile text in a k6 run's names. Generated by hostile-text.py k6-script.
export const options = { vus: 1, iterations: 6, summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)'] };
const NAME = %s;
const GROUP = %s;
const CHECK = %s;
export default function () {
  group(GROUP, function () {
    const ok = http.get('http://127.0.0.1:8080/ok', { tags: { name: NAME } });
    check(ok, { [CHECK]: (r) => r.status === 200 });
    const bad = http.get('http://127.0.0.1:8081/err', { tags: { name: NAME } });
    check(bad, { [CHECK]: (r) => r.status === 200 });
  });
  sleep(0.2);
}
export function handleSummary(data) { return { '/w/summary.json': JSON.stringify(data) }; }
''' % (json.dumps(m['K01']), json.dumps(m['K02']), json.dumps(m['K03']))
    with open(os.path.join(d, 'hostile.js'), 'w', encoding='utf-8', newline='\n') as f:
        f.write(js)
    return 0


# --- the checks --------------------------------------------------------------------------------------

def emit(case, sub, status, note):
    print('%s\t%s\t%s\t%s' % (case, sub, status, note.replace('\t', ' ').replace('\n', ' ')[:600]))
    return status != 'FAIL'


def ids_of(fields, where):
    return [f['id'] for f in fields if where in f['in']]


def check_page(case, side, page, fields, want_shown):
    """One page as hostile-text-page.js read it: nothing ran, nothing was made, each field shown as text."""
    ok = True
    if page is None:
        return emit(case, side + ' page', 'FAIL', 'the page reader wrote nothing')
    if page.get('error'):
        return emit(case, side + ' page', 'FAIL', 'the page reader failed: ' + page['error'])
    marks = page.get('marks') or []
    ok &= emit(case, side + ' ran', 'FAIL' if marks else 'PASS',
               'a marker ran: %s' % ', '.join(sorted(set(marks)))[:300] if marks
               else 'no marker ran (ws1Mark never called) over %d interactions' % page.get('interactions', 0))
    made = page.get('made') or []
    ok &= emit(case, side + ' made', 'FAIL' if made else 'PASS',
               'elements made from text: %s' % '; '.join(sorted(set('%s %s' % (e['tag'], e['ws1']) for e in made)))[:300]
               if made else 'no element made from a marker')
    raw = page.get('rawWrites') or []
    ok &= emit(case, side + ' writes', 'FAIL' if raw else 'PASS',
               'markup writes that carried a marker as markup: %s' % '; '.join(
                   sorted(set('%s %s line %s' % (w['via'], w['id'], w.get('line')) for w in raw)))[:400]
               if raw else 'of %d markup writes over %d report.js lines, none carried a marker as markup' % (
                   page.get('writes', 0), len(page.get('writeLines') or [])))
    blocked = page.get('blocked') or []
    ok &= emit(case, side + ' network', 'FAIL' if blocked else 'PASS',
               'the page asked the network: %s' % ' '.join(blocked)[:300] if blocked
               else 'the page asked nothing but file: and data: addresses')
    errs = (page.get('pageErrors') or []) + [e for e in (page.get('consoleErrors') or []) if 'ws1' in e]
    ok &= emit(case, side + ' errors', 'FAIL' if errs else 'PASS',
               'page errors: %s' % ' | '.join(errs)[:300] if errs else 'no page error')
    if page.get('thymeleaf'):
        ok &= emit(case, side + ' expressions', 'FAIL', 'a Thymeleaf expression from data was evaluated (1337 shown)')
    else:
        ok &= emit(case, side + ' expressions', 'PASS', 'no expression from data evaluated (no 1337)')
    shown = page.get('shown') or {}
    missing = [fid for fid in want_shown if not shown.get(fid)]
    ok &= emit(case, side + ' shown', 'FAIL' if missing else 'PASS',
               ('not shown as text anywhere: %s' % ', '.join(missing)) if missing else
               'each of %d fields shown as text (%s)' % (len(want_shown), ', '.join(want_shown)))
    return ok


def strings_of(node, out):
    if isinstance(node, str):
        out.append(node)
    elif isinstance(node, dict):
        for k, v in node.items():
            out.append(k)
            strings_of(v, out)
    elif isinstance(node, list):
        for v in node:
            strings_of(v, out)
    return out


def check_report_files(case, side, folder, fields, want_json, want_xml):
    """The report's JSON and JUnit XML parse, and hold each field's text unchanged in one of their strings
    (want_xml None: the run wrote no JUnit)."""
    ok = True
    m = {f['id']: f['marker'] for f in fields}
    names = os.listdir(folder) if os.path.isdir(folder) else []
    stems = [n[:-5] for n in names if n.endswith('.html') and n != 'index.html']
    rep = [n for n in names if n.endswith('.json') and n[:-5] in stems]
    if len(rep) != 1:
        return emit(case, side + ' json', 'FAIL', 'want one report JSON in %s, found %d' % (folder, len(rep)))
    try:
        with open(os.path.join(folder, rep[0]), encoding='utf-8') as f:
            got = strings_of(json.load(f), [])
    except ValueError as e:
        return emit(case, side + ' json', 'FAIL', 'the report JSON does not parse: %s' % e)
    missing = [fid for fid in want_json if not any(m[fid] in s for s in got)]
    ok &= emit(case, side + ' json', 'FAIL' if missing else 'PASS',
               'the report JSON lacks, unchanged: %s' % ', '.join(missing) if missing
               else 'the report JSON parses and holds %s unchanged' % ', '.join(want_json))
    if want_xml is None:
        return ok
    xml = [n for n in names if n.endswith('.xml') and n[:-4] in stems]
    if len(xml) != 1:
        return emit(case, side + ' junit', 'FAIL', 'want one JUnit XML in %s, found %d' % (folder, len(xml))) and ok
    import xml.etree.ElementTree as ET
    try:
        root = ET.parse(os.path.join(folder, xml[0])).getroot()
    except ET.ParseError as e:
        return emit(case, side + ' junit', 'FAIL', 'the JUnit XML does not parse: %s' % e) and False
    got = []
    for e in root.iter():
        got.extend(e.attrib.values())
        got.append(e.text or '')
    missing = [fid for fid in want_xml if not any(m[fid] in s for s in got)]
    ok &= emit(case, side + ' junit', 'FAIL' if missing else 'PASS',
               'the JUnit XML lacks, unchanged: %s' % ', '.join(missing) if missing
               else 'the JUnit XML parses and holds %s unchanged' % ', '.join(want_xml))
    return ok


def check_token(case, gen, run):
    """N31: the token reached the stand-in whole and is in nothing the collector or the report wrote."""
    ok = True
    token = read_text(os.path.join(gen, 'token.txt')) or ''
    if len(token) != TOKEN_LEN:
        return emit(case, 'setup', 'FAIL', 'no %d-character dummy token in gen/token.txt' % TOKEN_LEN)
    reqs = []
    for line in (read_text(os.path.join(gen, 'prometheus-requests.jsonl')) or '').splitlines():
        try:
            reqs.append(json.loads(line))
        except ValueError:
            pass
    ok_reqs = [r for r in reqs if r['path'].startswith('/ok/')]
    carried = [r for r in ok_reqs if r.get('authCarriesToken')]
    ok &= emit(case, 'sent', 'PASS' if ok_reqs and len(carried) == len(ok_reqs) else 'FAIL',
               '%d of %d requests to the stand-in carried the token whole (Authorization: %d characters)' % (
                   len(carried), len(ok_reqs), len('Bearer ') + TOKEN_LEN))
    # Every file the collector, JMeter and the report wrote under the run folder
    looked, holding = 0, []
    for root, _, files in os.walk(run):
        for n in files:
            p = os.path.join(root, n)
            if os.path.basename(root) == 'gen' and n in ('token.txt',):
                continue
            if os.path.getsize(p) > 50 * 1024 * 1024:
                continue
            try:
                with open(p, 'rb') as f:
                    b = f.read()
            except OSError:
                continue
            looked += 1
            text = b.decode('utf-8', 'replace')
            if PLANT == 'token-printed' and n.endswith('.console'):
                text += '\n' + token
            if token in text:
                holding.append(os.path.relpath(p, run))
    ok &= emit(case, 'written', 'FAIL' if holding or not looked else 'PASS',
               'the token is in: %s' % ', '.join(sorted(holding))[:400] if holding
               else 'the token is in none of %d files the run wrote' % looked)
    # The echo answers: the stand-in put the token in its answer; the collector's line masks it
    for mode, what in (('unauthorized', 'a 401 page that echoes the header'),
                       ('echo', "Prometheus' JSON error that names the header"),
                       ('echo-url', "a JSON error naming the address its ${secret.NAME} filled")):
        con = read_text(os.path.join(run, 'collect-%s.console' % mode))
        if con is None:
            ok &= emit(case, mode, 'FAIL', 'no collect-%s.console' % mode)
            continue
        if PLANT == 'token-printed':
            con += '\n' + token
        hit = [r for r in reqs if r['path'].startswith('/%s/' % mode)]
        if token in con:
            ok &= emit(case, mode, 'FAIL', 'after %s the console prints the token' % what)
        elif not hit:
            ok &= emit(case, mode, 'FAIL', 'the collector never asked the stand-in (%s)' % what)
        else:
            ok &= emit(case, mode, 'PASS', 'after %s (%d requests) the console does not print the token%s' % (
                what, len(hit), '; it reads ***' if '***' in con else ''))
    for mode, what, needle in (('userinfo', 'an address with user:password@', 'carries credentials'),
                               ('literal', 'an address with a literal token= parameter', "parameter 'token'")):
        con = read_text(os.path.join(run, 'collect-%s.console' % mode)) or ''
        if PLANT == 'token-printed':
            con += '\n' + token
        rc = (read_text(os.path.join(run, 'collect-%s.rc' % mode)) or '').strip()
        good = rc not in ('', '0') and needle in con and token not in con
        ok &= emit(case, mode, 'PASS' if good else 'FAIL',
                   '%s is refused (exit %s), naming %s and not the value' % (what, rc, needle) if good
                   else '%s: exit %s, refusal %s, token %s' % (what, rc or '?', 'named' if needle in con else 'not named',
                                                               'printed' if token in con else 'not printed'))
    return ok


def check(case, gen, run):
    fields = (load(os.path.join(gen, 'fields.json')) or {}).get('fields')
    if not fields:
        return 0 if emit(case, 'setup', 'FAIL', 'no fields.json in ' + gen) else 1
    ok = True
    if case == 'N28':
        want = [f for f in ids_of(fields, 'listener')]
        ok &= check_page(case, 'listener', load(os.path.join(run, 'page-listener.json')), fields, want)
        ok &= check_report_files(case, 'listener', os.path.join(run, 'listener'), fields,
                                 ['T01', 'T02', 'T16', 'T17', 'T19'], ['T01', 'T02', 'T16', 'T17'])
    elif case == 'N29':
        want = [f for f in ids_of(fields, 'g')]
        ok &= check_page(case, 'g', load(os.path.join(run, 'page-g.json')), fields, want)
        ok &= check_report_files(case, 'g', os.path.join(run, 'g'), fields,
                                 ['T01', 'T02', 'T16', 'T17', 'T19', 'T21'], ['T01', 'T02', 'T16', 'T17', 'T19', 'T21'])
        want = [f for f in ids_of(fields, 'compare')]
        ok &= check_page(case, 'compare', load(os.path.join(run, 'page-compare.json')), fields, want)
        ok &= check_report_files(case, 'compare', os.path.join(run, 'compare'), fields,
                                 ['T01', 'T02', 'T16', 'T17', 'T26', 'T27', 'T28'], None)
    elif case == 'N30':
        # The run's own report with its chart data in a sidecar (externaldata=true): the run's text in a script file
        own = load(os.path.join(run, 'page-ext.json'))
        want = [f for f in ids_of(fields, 'listener') if f in ids_of(fields, 'g')]
        ok &= check_page(case, 'own sidecar', own, fields, want)
        loaded = bool(own) and own.get('hasData') and (own.get('chartsDrawn') or 0) > 0 and not own.get('banner')
        ok &= emit(case, 'own sidecar charts', 'PASS' if loaded else 'FAIL',
                   '%s charts drawn from the run\'s own sidecar, no banner' % own.get('chartsDrawn') if loaded
                   else 'the own sidecar was not drawn: %s charts, banner %r' % ((own or {}).get('chartsDrawn'),
                                                                                  ((own or {}).get('banner') or '')[:120]))
        page = load(os.path.join(run, 'page-foreign.json'))
        ok &= check_page(case, 'foreign', page, fields, ['S01', 'S02'])
        banner = (page or {}).get('banner') or ''
        m = {f['id']: f['marker'] for f in fields}
        named = m['S01'] in banner and m['S02'] in banner
        ok &= emit(case, 'foreign banner', 'PASS' if named else 'FAIL',
                   'the banner names both runs, the foreign id and name as text' if named
                   else 'the banner does not name the foreign run as text: %s' % banner[:200])
        withheld = (page or {}).get('chartsDrawn')
        ok &= emit(case, 'foreign charts', 'PASS' if withheld == 0 else 'FAIL',
                   'no chart drawn from the foreign payload' if withheld == 0
                   else '%s charts drawn from the foreign payload' % withheld)
    elif case == 'N31':
        ok &= check_token(case, gen, run)
    elif case == 'N32':
        want = ids_of(fields, 'k6')
        ok &= check_page(case, 'k6', load(os.path.join(run, 'page-k6.json')), fields, want)
    else:
        return 0 if emit(case, 'setup', 'FAIL', 'no such case') else 1
    return 0 if ok else 1


def main(argv):
    if len(argv) >= 2 and argv[0] == 'generate':
        return generate(argv[1])
    if len(argv) >= 3 and argv[0] == 'csv':
        return csv_points(argv[1], argv[2])
    if len(argv) >= 4 and argv[0] == 'serve':
        return serve(argv[1], int(argv[2]), int(argv[3]))
    if len(argv) >= 4 and argv[0] == 'sidecars':
        return sidecars(argv[1], argv[2], argv[3])
    if len(argv) >= 2 and argv[0] == 'k6-script':
        return k6_script(argv[1])
    if len(argv) >= 4 and argv[0] == 'check':
        return check(argv[1], argv[2], argv[3])
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
