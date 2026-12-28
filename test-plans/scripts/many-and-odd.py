#!/usr/bin/env python3
"""Many and odd (M-WIR-ROBUSTNESS-02, run-error-tests.sh N21-N25, check family W26).

The generator writes what many-and-odd-test.jmx runs, and its own list is the oracle: every name, how
many samples and failures each gets, which body each HTTP error answers with, and which verdict each
sampler earns from each rule. WIR's output is never the expected value.

    many-and-odd.py generate <dir>
        names.jsonl         one line a sampler name, in list order: label, its two samples' outcomes
        bodies/<case>.bin   the bytes the plan's small server answers /body/<case> with (HTTP 500)
        bodies.json         each case's content type
        annotations.json    two rules: errorRate over every sampler (match "*"), p95 over a list of 201
        expected.json       per label: samples, errors, each rule's verdict; the totals

    many-and-odd.py check <case> <gen dir> <run dir>
        N21 names, N22 errors, N23 bodies, N24 binary body, N25 the rules over more than 200 samplers, over
        <run dir>'s results.jtl, listener/ and g/ reports and page-listener.json and page-g.json (what
        many-and-odd-page.js read off each page). Prints one line a check, tab-separated: case, sub-case,
        PASS|FAIL|KNOWN, note. Exit 0 when no FAIL. A check that compared nothing is a FAIL, never a PASS.

The plan's run also writes decoded/<case>.utf16be: JMeter's own reading of each body
(SampleResult.getResponseDataAsString, as UTF-16 code units), the oracle of what the listener receives.
"""
import json
import os
import re
import sys

LIMIT = 16384            # webinsight.error.body.maxsize's default, "characters" (FEATURES.md)
DETAIL_CAP = 500         # "The report keeps the details of the first 500 failed samples" (FEATURES.md)
PAYLOAD_CAP = 200        # the page payload keeps the worst 200 matches of a rule (CLAUDE.md, GatePayloadBuilder)
BAND_WARN, BAND_FAIL = 25.0, 75.0   # rule 1: errorRate warn gt 25, fail gt 75 (percent)

# Known differences, each a candidate of M-WIR-ROBUSTNESS-02: the case stays green while today's behaviour is
# seen, says so, and FAILs the day it changes (the known-difference pattern of run-family-fh-tests.sh H12).
# Empty a marker once its difference is gone. WIR_ROBUSTNESS_PLANT=known-gone reads every one as gone.
KNOWN = {
    'legend-cut': '',          # F-309, repaired: a legend name cut at 27 UTF-16 code units kept half of an emoji there
    'dots-marker': 'C-0310',   # a body that was not cut but ends in "..." is marked "(truncated)"
    'body-cut': 'C-0311',      # a body cut at 16,384 UTF-16 code units keeps half of an emoji there
    'matches-plus': 'C-0312',  # the Asserts tab's matches cell reads "509+" where exactly 509 matched
    'total-name': 'C-0316',    # a sampler named "\u03a3 Total" shares the virtual \u03a3 Total's switch
}


def _names():
    """The 500 names, in list order, each distinct as a string."""
    out = []
    # A. non-ASCII: right-to-left, CJK, astral emoji and ZWJ sequences, combining marks, invisible characters
    pool = ['\u05e9\u05dc\u05d5\u05dd \u05e2\u05d5\u05dc\u05dd', '\u0645\u0631\u062d\u0628\u0627 \u0628\u0627\u0644\u0639\u0627\u0644\u0645',
            '\u4f60\u597d\uff0c\u4e16\u754c', '\u3053\u3093\u306b\u3061\u306f\u4e16\u754c', '\uc548\ub155\ud558\uc138\uc694',
            '\u041f\u0440\u0438\u0432\u0435\u0442, \u043c\u0438\u0440', '\u0393\u03b5\u03b9\u03ac \u03c3\u03bf\u03c5 \u039a\u03cc\u03c3\u03bc\u03b5',
            '\u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35\u0e0a\u0e32\u0e27\u0e42\u0e25\u0e01', '\u0928\u092e\u0938\u094d\u0924\u0947 \u0926\u0941\u0928\u093f\u092f\u093e',
            '\U0001F600 grin', '\U0001F469\u200d\U0001F4BB dev', '\U0001F1EE\U0001F1F1 flag', 'e\u0301 combining',
            '\U0001D400\U0001D401\U0001D402 math', 'zero\u200bwidth', '\u202ereversed', 'ltr\u200emark',
            '\u00df stra\u00dfe', '\u0130stanbul', '\u03a9mega \u2126']
    for i in range(120):
        out.append('%s %d' % (pool[i % 20], i // 20))
    # B. markup-like: each one would make an element or run a script if written into the page as HTML
    marks = ['<b>bold</b>', '<script>window.__wirPwned="script"</script>',
             '<img src=x onerror="window.__wirPwned=\'img\'">', '"><svg onload="window.__wirPwned=\'svg\'">',
             '</td></tr></table><b>out</b>', '&amp; &lt;b&gt; &#60;i&#62;', '{{7*7}} ${__time()}',
             '</script><script>window.__wirPwned="end"</script>', '<a href="javascript:window.__wirPwned=1">x</a>',
             '<!-- comment --> ]]>', "' OR '1'='1", '\\u003cb\\u003e backslash', '%3Cscript%3E',
             '<style>body{display:none}</style>', '<iframe src="about:blank"></iframe>',
             '<input autofocus onfocus="window.__wirPwned=\'focus\'">',
             '<details open ontoggle="window.__wirPwned=\'toggle\'">', '`${1+1}` backtick', '<<>> & " \'',
             '<math><mi>x</mi></math>']
    for i in range(120):
        out.append('%s #%d' % (marks[i % 20], i // 20))
    # C. 300 characters long (300 code points): ASCII, beyond Latin-1, and an astral character at UTF-16 unit 26,
    # where the legend's 27-unit cut falls inside it
    for k in range(60):
        head = 'long %02d ' % k
        out.append((head + 'abcdefghij' * 30)[:300])
    for k in range(20):
        head = '\u05d0\u05e8\u05d5\u05da %02d ' % k
        out.append((head + '\u05d0\u05d1\u05d2\u05d3 \u4e2d\u6587\u5b57 ' * 40)[:300])
    for k in range(20):
        head = ('astral %02d ' % k + 'x' * 26)[:26]
        name = head + '\U0001F680' + ('y' * 300)
        out.append(name[:300])
    # D. lookalikes: two names a reader may take for one, which must stay two rows
    for k in range(4):
        out += ['caf\u00e9 %d' % k, 'cafe\u0301 %d' % k,
                'Name %d' % k, 'name %d' % k,
                'trail %d' % k, 'trail %d ' % k,
                ' lead %d' % k, 'lead %d' % k,
                'tab\t%d' % k, 'tab %d' % k,
                'Latin a %d' % k, 'Latin \u0430 %d' % k,
                'double  space %d' % k, 'double space %d' % k,
                '\uff21BC %d' % k, 'ABC %d' % k]
    # E. punctuation a results file has to quote, and two names the report uses itself
    puncts = ['GET /api/items?id=1&sort=a,b', 'say "hello"', "it's", 'a;b;c', 'a|b', 'C:\\temp\\file.txt',
              '50% off', '#hash', 'a=b&c=d', 'a,b,c', '"quoted"', '""', ',leading comma', 'trailing comma,',
              '[bracket] star*glob?', '(paren) back\\slash']
    out += ['Whole run', '\u03a3 Total']
    for i in range(94):
        out.append('%s %d' % (puncts[i % 16], i // 16))
    if len(out) != 500 or len(set(out)) != 500:
        raise SystemExit('generator: %d names, %d distinct' % (len(out), len(set(out))))
    return out


# Failure kinds: response code, message, an assertion failure message (the failed 2xx), by (i // 5) % 5
KINDS = [
    ('500', 'Internal Server Error <b>bold</b> \u05e9\u05d2\u05d9\u05d0\u05d4', None),
    ('503', 'Service Unavailable', None),
    ('404', 'Not Found: <img src=x onerror="window.__wirPwned=\'msg\'">', None),
    ('Non HTTP response code: java.net.SocketTimeoutException', 'Non HTTP response message: Read timed out', None),
    ('200', 'OK', 'Expected <i>ok</i> \u2014 \u5f97\u5230 \u043e\u0448\u0438\u0431\u043a\u0430'),
]


def _outcomes(i):
    """The two samples of name i: (failed first, failed second)."""
    mode = i % 5
    if mode in (0, 1, 2):
        return (True, True)
    if mode == 3:
        return (True, False)
    return (False, False)


def _bodies():
    """Each case: (bytes, content type). Sizes sit on WIR's documented 16,384-character limit."""
    def pattern(n):
        return ('abcdefghijklmnopqrstuvwxyz0123456789' * (n // 36 + 1))[:n]
    utf8 = 'text/plain; charset=utf-8'
    json_text = '[' + ','.join('{"id":%d,"name":"item <%d>"}' % (n, n) for n in range(700)) + ']'
    return {
        'ascii-under': (pattern(LIMIT - 1).encode('ascii'), utf8),
        'ascii-at': (pattern(LIMIT).encode('ascii'), utf8),
        'ascii-over': (pattern(LIMIT + 1).encode('ascii'), utf8),
        'two-byte-at': (('\u00e9' * LIMIT).encode('utf-8'), utf8),
        'two-byte-over': (('\u00e9' * (LIMIT + 1)).encode('utf-8'), utf8),
        'astral-at-cut': (('a' * (LIMIT - 1) + '\U0001F600' + 'z' * 10).encode('utf-8'), utf8),
        'ends-with-dots': ('Gateway timeout, please retry later...'.encode('ascii'), utf8),
        'json-over': (json_text.encode('ascii'), 'application/json; charset=utf-8'),
        'binary': (bytes(range(256)) * 16, 'application/octet-stream'),
    }


def generate(d):
    names = _names()
    os.makedirs(os.path.join(d, 'bodies'), exist_ok=True)
    with open(os.path.join(d, 'names.jsonl'), 'w', encoding='utf-8', newline='\n') as f:
        for i, label in enumerate(names):
            first, second = _outcomes(i)
            code, message, assertion = KINDS[(i // 5) % 5]
            f.write(json.dumps({'i': i, 'label': label, 'fail': [first, second], 'code': code,
                                'message': message, 'assertion': assertion, 'sleep': 1 + i % 4},
                               ensure_ascii=True) + '\n')
    types = {}
    for case, (data, ctype) in _bodies().items():
        with open(os.path.join(d, 'bodies', case + '.bin'), 'wb') as f:
            f.write(data)
        types[case] = ctype
    with open(os.path.join(d, 'bodies.json'), 'w', encoding='utf-8', newline='\n') as f:
        json.dump({'cases': list(types.keys()), 'types': types}, f, indent=1)
    list201 = [names[i] for i in range(500) if i % 5 in (3, 4)] + [names[0]]
    annotations = {'version': '1.0', 'assertions': [
        {'id': 'every-sampler-error-rate', 'target': {'match': '*'}, 'metric': 'errorRate',
         'warn': {'gt': BAND_WARN}, 'fail': {'gt': BAND_FAIL}},
        {'id': 'list-of-201-p95', 'target': {'samplers': list201}, 'metric': 'p95', 'fail': {'gt': 100000}},
    ]}
    with open(os.path.join(d, 'annotations.json'), 'w', encoding='utf-8', newline='\n') as f:
        json.dump(annotations, f, indent=1, ensure_ascii=True)
    # The oracle: what each label must read, from the list alone
    per = {}
    for i, label in enumerate(names):
        o = _outcomes(i)
        errors = sum(o)
        rate = 100.0 * errors / 2
        per[label] = {'samples': 2, 'errors': errors,
                      'rule1': 'FAIL' if rate > BAND_FAIL else ('WARN' if rate > BAND_WARN else 'PASS'),
                      'rule2': 'PASS' if label in list201 else None}
    for case in types:
        per['body ' + case] = {'samples': 1, 'errors': 1, 'rule1': 'FAIL', 'rule2': None}
    expected = {'names': names, 'bodyCases': list(types.keys()), 'per': per, 'list201': list201,
                'samples': sum(p['samples'] for p in per.values()),
                'errors': sum(p['errors'] for p in per.values())}
    with open(os.path.join(d, 'expected.json'), 'w', encoding='utf-8', newline='\n') as f:
        json.dump(expected, f, ensure_ascii=True)
    print('generated %d names, %d body cases, %d samples, %d errors' % (
        len(names), len(types), expected['samples'], expected['errors']))


def main(argv):
    if len(argv) >= 2 and argv[0] == 'generate':
        generate(argv[1])
        return 0
    if len(argv) >= 4 and argv[0] == 'check':
        return check(*argv[1:])
    sys.stderr.write(__doc__)
    return 2


# ---- check -----------------------------------------------------------------------------------------------
#
#   check <case> <gen dir> <run dir>
#
# <run dir> holds results.jtl, listener/report.{json,html}, g/report.{json,html} and page-listener.json and
# page-g.json (many-and-odd-page.js). WIR_ROBUSTNESS_PLANT plants a fault on the side read from WIR, to show the
# checks red: trim-names (every name WIR wrote is read trimmed, as a reader that trims labels: the names checks
# must fail), lose-error (one error fewer per surface: the error checks must fail), cut-bytes (each body read
# as if cut at 16,384 UTF-8 bytes: the body checks must fail), drop-bodies (no body read as kept: the body
# and binary checks must fail), capped-badges (a Samplers badge only for as many samplers as the page's
# payload carries: the badge checks must fail) and known-gone (each known difference reads as gone: each
# KNOWN check must fail).

PLANT = os.environ.get('WIR_ROBUSTNESS_PLANT', '')
LINES = []


def emit(case, sub, status, note):
    LINES.append((case, sub, status, note))


def known(case, sub, marker, seen, note_seen, note_gone):
    """The known-difference rule: KNOWN while seen, FAIL once gone (or under the known-gone plant)."""
    if PLANT == 'known-gone':
        seen = False
    if not marker:
        emit(case, sub, 'PASS' if not seen else 'FAIL', note_gone if not seen else note_seen)
    elif seen:
        emit(case, sub, 'KNOWN', 'known: %s, %s' % (marker, note_seen))
    else:
        emit(case, sub, 'FAIL', 'known %s is gone (%s): empty its marker and expect it' % (marker, note_gone))


def load(path):
    with open(path, encoding='utf-8') as f:
        return json.load(f)


def cu(hexs):
    return None if hexs is None else [int(hexs[k:k + 4], 16) for k in range(0, len(hexs), 4)]


def units_of(s):
    b = s.encode('utf-16-be', 'surrogatepass')
    return [int.from_bytes(b[k:k + 2], 'big') for k in range(0, len(b), 2)]


def broken(us):
    """Whether a list of UTF-16 code units holds half of a character (a lone surrogate)."""
    for k, c in enumerate(us):
        if 0xD800 <= c <= 0xDBFF and not (k + 1 < len(us) and 0xDC00 <= us[k + 1] <= 0xDFFF):
            return True
        if 0xDC00 <= c <= 0xDFFF and not (k > 0 and 0xD800 <= us[k - 1] <= 0xDBFF):
            return True
    return False


def name_read(s):
    return s.strip() if (PLANT == 'trim-names' and isinstance(s, str)) else s


def first_failures(results_file, n):
    """The first n failed samples by start, from JMeter's own results file: (label, timeStamp)."""
    import csv
    with open(results_file, encoding='utf-8', newline='') as f:
        rows = list(csv.DictReader(f))
    failed = [(int(r['timeStamp']), k, r['label']) for k, r in enumerate(rows) if r['success'] != 'true']
    failed.sort()
    return [(label, ts) for ts, _, label in failed[:n]]


def check_names(exp, run, path):
    case = 'N21'
    j = load(os.path.join(run, path, 'report.json'))
    p = load(os.path.join(run, 'page-%s.json' % ('listener' if path == 'listener' else 'g')))
    per = exp['per']
    labels = set(per)
    got = {name_read(s['name']): s for s in j['samplers']}
    wrong = [l for l in labels if l not in got or got[l]['sampleCount'] != per[l]['samples']
             or got[l]['errorCount'] != per[l]['errors']]
    extra = [l for l in got if l not in labels]
    if not j['samplers']:
        emit(case, 'json-labels-' + path, 'FAIL', 'no sampler in the JSON: nothing compared')
    elif wrong or extra:
        emit(case, 'json-labels-' + path, 'FAIL', '%d of %d labels missing or miscounted, %d not in the list: %r' % (
            len(wrong), len(labels), len(extra), (wrong + extra)[:3]))
    else:
        emit(case, 'json-labels-' + path, 'PASS', '%d labels as the list wrote them, samples and errors each' % len(labels))
    rows = p['samplers']
    bad = [r for r in rows if not (name_read(r['dataSampler']) == name_read(r['text']) == name_read(r['title']))
           or name_read(r['text']) not in labels]
    shown = set(name_read(r['text']) for r in rows)
    if not rows:
        emit(case, 'rows-' + path, 'FAIL', 'no Samplers row read')
    elif bad or shown != labels or len(rows) != len(labels):
        emit(case, 'rows-' + path, 'FAIL', '%d rows, %d unlike the list (text, title or data-sampler): %r' % (
            len(rows), len(bad), [r['text'] for r in bad[:3]]))
    else:
        emit(case, 'rows-' + path, 'PASS', '%d Samplers rows, text, title and data-sampler each the list\'s name' % len(rows))
    pairs = [(exp['names'][k], exp['names'][k + 1]) for k in range(340, 404, 2)]
    split = [a for a, b in pairs if not (a in shown and b in shown)]
    emit(case, 'lookalikes-' + path, 'FAIL' if split or not pairs else 'PASS',
         '%d of %d lookalike pairs kept apart%s' % (len(pairs) - len(split), len(pairs),
                                                    (': ' + repr(split[:2])) if split else ''))
    chips = [c for c in p['chips'] if c['title'] is not None]
    cbad = [c for c in chips if not (name_read(c['text']) == name_read(c['title']) == name_read(c['value']))
            or name_read(c['text']) not in labels]
    if len(chips) != len(labels) or cbad:
        emit(case, 'chips-' + path, 'FAIL', '%d sampler chips for %d names, %d unlike the list: %r' % (
            len(chips), len(labels), len(cbad), [c['text'] for c in cbad[:3]]))
    else:
        emit(case, 'chips-' + path, 'PASS', '%d sampler chips, text, title and value each the list\'s name' % len(chips))
    unticked = sorted(c['text'] for c in chips if not c['checked'])
    known(case, 'chips-ticked-' + path, KNOWN['total-name'], unticked == ['\u03a3 Total'],
          'every sampler chip ticked at load but the sampler named "\u03a3 Total", which shares the virtual '
          '\u03a3 Total entry\'s key', 'every sampler chip ticked at load (unticked: %r)' % unticked[:3])
    lg = p['legend']
    if not lg or not lg['entries']:
        emit(case, 'legend-' + path, 'FAIL', 'no legend read: nothing compared')
    else:
        mism, split = [], []
        for e in lg['entries']:
            shown_u = cu(e['shownUnits'])
            u = units_of(e['name'])
            # an emoji across the cut is left out whole (F-309)
            want = u if len(u) <= 30 else u[:26 if 0xDC00 <= u[27] <= 0xDFFF else 27] + [46, 46, 46]
            if shown_u != want:
                mism.append(e['name'])
            if broken(shown_u):
                split.append(e['name'])
        emit(case, 'legend-' + path, 'FAIL' if mism else 'PASS',
             '%d legend entries of %s, each the name or its first 27 code units and "..." as FEATURES.md says%s' % (
                 len(lg['entries']), lg['chart'], (': %d differ' % len(mism)) if mism else ''))
        known(case, 'legend-whole-characters-' + path, KNOWN['legend-cut'], len(split) == 20,
              '%d names with an emoji at the cut are drawn with half of it' % len(split),
              'no legend entry shows half a character (%d did)' % len(split))
    inj = p['injected']
    harm = inj['made'] or inj['boldOrItalicFromText'] or inj['pwned'] or inj['bodyHidden'] \
        or p['pageErrors'] or p['consoleErrors']
    emit(case, 'markup-' + path, 'FAIL' if harm else 'PASS',
         'no element made and no script run by a name or message, no page or console error' if not harm else
         'made %r, pwned %r, page errors %r, console %r' % (inj['made'][:3], inj['pwned'], p['pageErrors'][:2],
                                                            p['consoleErrors'][:2]))


def check_errors(exp, run, path):
    case = 'N22'
    j = load(os.path.join(run, path, 'report.json'))
    p = load(os.path.join(run, 'page-%s.json' % ('listener' if path == 'listener' else 'g')))
    per = exp['per']
    lose = 1 if PLANT == 'lose-error' else 0
    total = j['totalErrors'] - lose
    per_json = {s['name']: s['errorCount'] for s in j['samplers']}
    first_err = next(l for l in exp['names'] if per[l]['errors'])
    per_json[first_err] -= lose
    wrong = [l for l in per if per_json.get(l) != per[l]['errors']]
    ok = total == exp['errors'] and j['totalSamples'] == exp['samples'] and not wrong
    emit(case, 'json-errors-' + path, 'PASS' if ok else 'FAIL', '%d errors of %d samples (the list: %d of %d)%s' % (
        total, j['totalSamples'], exp['errors'], exp['samples'], (', %d labels miscounted' % len(wrong)) if wrong else ''))
    e = p['errors']
    sums = {}
    for r in e['summary']:
        sums[r['sampler']] = sums.get(r['sampler'], 0) + int(r['count'])
    if sums:
        sums[first_err] = sums.get(first_err, 0) - lose
    wrong = [l for l in per if per[l]['errors'] != sums.get(l, 0)]
    stotal = sum(sums.values())
    emit(case, 'summary-' + path, 'PASS' if e['summary'] and stotal == exp['errors'] and not wrong else 'FAIL',
         'Error Summary: %d rows, %d errors (the list: %d), %d labels miscounted' % (
             len(e['summary']), stotal, exp['errors'], len(wrong)))
    want = first_failures(os.path.join(run, 'results.jtl'), DETAIL_CAP)
    details = e['details'][:-1] if lose else e['details']
    got = sorted((d['sampler'], d['time']) for d in details)
    emit(case, 'details-' + path, 'PASS' if details and got == sorted(want) else 'FAIL',
         'Error Details: %d rows, the first %d failed samples by start in results.jtl: %s' % (
             len(details), len(want), 'the same' if got == sorted(want) else 'not the same'))
    kinds = {}
    for k in range(len(exp['names'])):
        kinds[exp['names'][k]] = KINDS[(k // 5) % 5]
    msg_bad = [d for d in details if d['sampler'] in kinds and kinds[d['sampler']][2] is None
               and d['message'] != kinds[d['sampler']][1]]
    emit(case, 'messages-' + path, 'FAIL' if msg_bad or not details else 'PASS',
         'each kept message as the list wrote it, markup and non-ASCII included%s' % (
             (': %d differ, %r' % (len(msg_bad), msg_bad[0]['message'][:60])) if msg_bad else ''))
    notes = [n['text'] for n in e['notes']]
    kept = [t for t in notes if 'The first %d of %d errors' % (DETAIL_CAP, exp['errors'] - lose) in t]
    plotted = [t for t in notes if 'first %d errors are plotted' % DETAIL_CAP in t]
    breakdown = [t for t in notes if 'Showing all errors' in t]
    ok = e['truncated'] and e['recordsKept'] == DETAIL_CAP and e['requestErrorCount'] == exp['errors'] - lose \
        and kept and plotted and len(breakdown) == 2
    emit(case, 'notes-' + path, 'PASS' if ok else 'FAIL',
         'kept %d of %d, truncated %s; said over the list (%d), under the timeline (%d) and by both breakdowns (%d)' % (
             e['recordsKept'], e['requestErrorCount'], e['truncated'], len(kept), len(plotted), len(breakdown)))


def stored_read(us):
    if PLANT != 'cut-bytes' or us is None:
        return us
    s = bytes(b for c in us for b in c.to_bytes(2, 'big')).decode('utf-16-be', 'surrogatepass')
    raw = s[:-3] if s.endswith('...') else s
    b = raw.encode('utf-8', 'surrogatepass')
    if len(b) <= LIMIT:
        return us
    return units_of(b[:LIMIT].decode('utf-8', 'ignore') + '...')


def check_bodies(exp, gen, run, binary):
    case = 'N24' if binary else 'N23'
    p = load(os.path.join(run, 'page-listener.json'))
    got = {b['sampler'][len('body '):]: b for b in p['bodies']}
    cases = ['binary'] if binary else [c for c in exp['bodyCases'] if c != 'binary']
    for c in cases:
        with open(os.path.join(gen, 'decoded', c + '.utf16be'), 'rb') as f:
            d = f.read()
        dec = [int.from_bytes(d[k:k + 2], 'big') for k in range(0, len(d), 2)]
        cut = len(dec) > LIMIT
        want = dec[:LIMIT] + [46, 46, 46] if cut else dec
        b = got.get(c)
        if not b or b['storedUnits'] is None or PLANT == 'drop-bodies':
            emit(case, 'stored-' + c, 'FAIL', 'no body kept for this error: nothing compared')
            continue
        stored = stored_read(cu(b['storedUnits']))
        emit(case, 'stored-' + c, 'PASS' if stored == want else 'FAIL',
             '%d code units kept of JMeter\'s %d%s' % (len(stored), len(dec),
                                                     ', cut at 16384 and "..."' if cut else ', whole') +
             ('' if stored == want else ' (the documented cut gives %d)' % len(want)))
        if c == 'astral-at-cut':
            known(case, 'whole-characters-' + c, KNOWN['body-cut'], broken(stored),
                  'the cut at 16384 code units keeps half of the emoji there',
                  'the kept body holds no half character')
        panel = b['panel'] or {}
        if not panel.get('opened'):
            emit(case, 'panel-' + c, 'FAIL', 'the row did not open its details')
            continue
        if binary:
            raw = cu(panel['rawUnits'])
            html_held = [0xFFFD if u == 0 else (0x0A if u == 0x0D else u) for u in (stored or [])]
            emit(case, 'panel-' + c, 'PASS' if raw == html_held else 'FAIL',
                 'the panel holds the kept body, NUL and CR as HTML holds them (U+FFFD, LF): %s' % (
                     'the same' if raw == html_held else 'not the same'))
        else:
            raw = cu(panel['rawUnits'])
            emit(case, 'panel-' + c, 'PASS' if raw == stored else 'FAIL',
                 'the panel\'s Raw text is the kept body: %s' % ('the same' if raw == stored else 'not the same'))
            if c == 'ends-with-dots':
                known(case, 'marker-' + c, KNOWN['dots-marker'], panel['truncatedMarker'],
                      'a %d-character body that ends in "..." is shown "(truncated)"' % len(dec),
                      'no "(truncated)" on a body that was not cut')
            else:
                emit(case, 'marker-' + c, 'PASS' if panel['truncatedMarker'] == cut else 'FAIL',
                     '"(truncated)" %s, the body %s' % ('shown' if panel['truncatedMarker'] else 'not shown',
                                                        'cut' if cut else 'whole'))
    if binary:
        with open(os.path.join(run, 'listener', 'report.html'), 'rb') as f:
            html = f.read()
        json_ok = True
        try:
            load(os.path.join(run, 'listener', 'report.json'))
        except ValueError:
            json_ok = False
        emit(case, 'files', 'PASS' if b'\x00' not in html and json_ok else 'FAIL',
             'the HTML holds no NUL byte (%d bytes) and the JSON reads' % len(html))
    else:
        g = load(os.path.join(run, 'page-g.json'))
        bodies = [b for b in g['bodies'] if b['storedUnits'] is not None]
        emit(case, 'g-no-body', 'PASS' if g['bodies'] and not bodies else 'FAIL',
             '-g keeps no body for its %d body errors, as FEATURES.md says (a results file carries none)%s' % (
                 len(g['bodies']), (': %d have one' % len(bodies)) if bodies else ''))


def worst(*vs):
    order = {'FAIL': 3, 'WARN': 2, 'PASS': 1}
    vs = [v for v in vs if v]
    return max(vs, key=lambda v: order[v]) if vs else None


def check_rules(exp, run, path):
    case = 'N25'
    j = load(os.path.join(run, path, 'report.json'))
    p = load(os.path.join(run, 'page-%s.json' % ('listener' if path == 'listener' else 'g')))
    per = exp['per']
    rules = {a['id']: a for a in j['assertions']}
    r1 = rules.get('every-sampler-error-rate')
    want1 = {l: per[l]['rule1'] for l in per}
    got1 = {m['sampler']: m['status'] for m in (r1 or {}).get('results', [])}
    ok = r1 and r1['matched'] == len(per) and got1 == want1 and r1['status'] == 'FAIL'
    emit(case, 'json-rule1-' + path, 'PASS' if ok else 'FAIL', 'errorRate over match "*": matched %s, %d results, '
         'each the list\'s verdict: %s' % (r1 and r1['matched'], len(got1), 'yes' if got1 == want1 else 'no'))
    r2 = rules.get('list-of-201-p95')
    got2 = {m['sampler']: m['status'] for m in (r2 or {}).get('results', [])}
    want2 = {l: 'PASS' for l in exp['list201']}
    ok = r2 and r2['matched'] == 201 and got2 == want2 and r2['status'] == 'PASS'
    emit(case, 'json-rule2-' + path, 'PASS' if ok else 'FAIL', 'p95 over a list of 201: matched %s, %d results, all '
         'PASS: %s' % (r2 and r2['matched'], len(got2), 'yes' if got2 == want2 else 'no'))
    want = {l: worst(per[l]['rule1'], per[l]['rule2']) for l in per}
    gotj = {s['name']: s['assertStatus'] for s in j['samplers']}
    viol = sorted(v['sampler'] for v in j['assertViolations'])
    wantv = sorted(l for l in per if want[l] != 'PASS')
    ok = gotj == want and viol == wantv
    emit(case, 'json-samplers-' + path, 'PASS' if ok else 'FAIL', 'samplers[].assertStatus the list\'s for %d, '
         'assertViolations %d (the list: %d)' % (sum(1 for l in per if gotj.get(l) == want[l]), len(viol), len(wantv)))
    pay = {a['id']: a for a in p['asserts']['payload']}
    ok = pay.get('every-sampler-error-rate', {}).get('matched') == len(per) and \
        pay['every-sampler-error-rate']['results'] == PAYLOAD_CAP and pay['every-sampler-error-rate']['resultsCapped'] and \
        pay.get('list-of-201-p95', {}).get('matched') == 201 and pay['list-of-201-p95']['results'] == PAYLOAD_CAP
    # the worst kept: rule 1 has more FAILs (309) than the page carries, so every one of its 200 is a FAIL
    fails1 = sum(1 for l in per if per[l]['rule1'] == 'FAIL')
    kept1 = pay.get('every-sampler-error-rate', {}).get('statuses', {})
    worst_ok = fails1 >= PAYLOAD_CAP and kept1 == {'FAIL': PAYLOAD_CAP}
    ok = ok and worst_ok
    emit(case, 'payload-' + path, 'PASS' if ok else 'FAIL', 'the page carries the worst %d of each, said capped: %r; '
         'rule 1 keeps %r of its %d FAILs' % (PAYLOAD_CAP, [(a['matched'], a['results'], a['resultsCapped'])
                                                         for a in p['asserts']['payload']], kept1, fails1))
    carried = set()
    if PLANT == 'capped-badges':
        # the planted reader badges only as many samplers as the page's payload carries a rule
        carried = set(exp['names'][:PAYLOAD_CAP])
    rows = p['samplers']
    shown = {r['text']: (r['badge'] if (not carried or r['text'] in carried) else None) for r in rows}
    bad = [l for l in per if shown.get(l) != want[l]]
    emit(case, 'badges-' + path, 'PASS' if rows and not bad else 'FAIL',
         'each Samplers row\'s badge the list\'s verdict, past the 200 the page carries: %d of %d%s' % (
             len(per) - len(bad), len(per), (', first wrong: %r' % bad[0]) if bad else ''))
    ed = p['asserts']['edit']
    names = [r['text'] for r in rows]
    after = [dict(zip(names, ed.get(k) or [])) for k in ('disabled', 'enabled')]
    bad = [k for k, a in zip(('disabled', 'enabled'), after) if any(a.get(l) != want[l] for l in per)]
    emit(case, 'badges-after-edit-' + path, 'PASS' if ed.get('enabled') and not bad else 'FAIL',
         'the badges read the same after the 201 rule is disabled and enabled again%s' % (
             (': not after ' + ', '.join(bad)) if bad else ''))
    cells = [r['matchesCell'] for r in p['asserts']['rows']]
    known(case, 'matches-cell-' + path, KNOWN['matches-plus'], cells == ['%d+' % len(per), '201+'],
          'the matches cells read %r where exactly %d and 201 matched' % (cells, len(per)),
          'the matches cells read %r' % cells)
    ex = [(r['expandedRows'], r['moreText']) for r in p['asserts']['rows']]
    ok = len(ex) == 2 and ex[0][0] == PAYLOAD_CAP and ex[1][0] == PAYLOAD_CAP and \
        '%d more' % (len(per) - PAYLOAD_CAP) in (ex[0][1] or '') and '1 more' in (ex[1][1] or '')
    emit(case, 'expanded-' + path, 'PASS' if ok else 'FAIL', 'each rule\'s list shows %d and says how many more: %r' % (
        PAYLOAD_CAP, ex))


def check(case, gen, run):
    exp = load(os.path.join(gen, 'expected.json'))
    try:
        if case == 'N21':
            for path in ('listener', 'g'):
                check_names(exp, run, path)
        elif case == 'N22':
            for path in ('listener', 'g'):
                check_errors(exp, run, path)
        elif case == 'N23':
            check_bodies(exp, gen, run, False)
        elif case == 'N24':
            check_bodies(exp, gen, run, True)
        elif case == 'N25':
            for path in ('listener', 'g'):
                check_rules(exp, run, path)
        else:
            emit(case, 'case', 'FAIL', 'no such case')
    except (OSError, ValueError, KeyError, TypeError) as e:
        emit(case, 'checker', 'FAIL', 'the checker could not read what it compares: %s: %s' % (type(e).__name__, e))
    for line in LINES:
        print('\t'.join(line))
    return 1 if any(s == 'FAIL' for _, _, s, _ in LINES) else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
