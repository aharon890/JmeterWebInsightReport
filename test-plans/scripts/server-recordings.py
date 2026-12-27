#!/usr/bin/env python3
"""The server side held to Prometheus' own answers (M-WIR-ROBUSTNESS-04, run-config-tests.sh C54, check family W32).

A set is a folder of test-plans/server-recordings/: set.json (the window, the step, the rate window, what the targets
report, where it came from) and one file a component type, holding for every catalogue metric with a Prometheus query
the question, Prometheus' answer to it and Prometheus' own numbers over the same window. Recorded once from a real
Prometheus, replayed by a stand-in that answers only the questions it holds, so a replay also proves what was asked.

    server-recordings.py record <set dir> --url <.../api/v1> --origin TEXT --end EPOCH [--length 600] [--step 15]
            [--scrape 15] [--jobs a,b] [--exporter type=TEXT ...] --component id=type:match ...
        plain GETs only: one range query and one instant query a metric. Every target of --jobs must be up.

    server-recordings.py hand-made <sets dir> --url <.../api/v1>
        writes the hand-made sets: pushes the samples below to an empty Prometheus (remote write) and records them.
        record-hand-made.sh starts that Prometheus and calls this.

    server-recordings.py prepare <set dir> <work dir>
        run.jtl (a run of exactly the set's window), annotations.json (each metric under each reducer, its limits a
        billionth away from Prometheus' number), recording/ (one file a query, as wir-collect --recording reads them)

    server-recordings.py serve <sets dir> <work dir> [<port from> <port to>]
        the stand-in Prometheus on 127.0.0.1, /<set>/api/v1, until <work dir>/stop exists or 600 s pass; its port in
        <work dir>/port, each request a line of <work dir>/requests.jsonl

    server-recordings.py check <set dir> <work dir> <requests.jsonl>
        holds <work dir>'s live.json and replayed.json (the two payloads) and report/ (jmeter -g) to the set

WIR_SERVER_PLANT=<fault> shows the checks red: value (the stand-in moves one point of every answer), lost-points (it
leaves out three points in a row), lost-instance (it leaves out the last instance), rate-window (its targets report
twice the scrape interval, so WIR asks for another rate window than the recording's), lost-row (the check reads the
payload without its first series and the report's JSON without its first assert).

Prometheus' own numbers: <across>(<reduce>_over_time((((Q) > -Inf) < +Inf)[<window>:<step>])) at the window's end. The
comparison drops NaN and infinity, which WIR does not judge. The window starts on a whole step, so the subquery reads
the instants the range query does. A percentile is the one number taken here, over Prometheus' own points: the one JMeter's
Aggregate Report takes, as Tutorial 16 states it; quantile_over_time, which interpolates, is recorded beside it.
"""
import argparse
import hashlib
import http.server
import importlib.util
import json
import math
import os
import re
import shutil
import struct
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
CATALOGUE = os.path.join(HERE, '..', '..', 'jmeter-report-core', 'src', 'main', 'resources', 'com', 'jmeterwebinsightreport',
                         'core', 'servermetrics', 'catalogue')
KINDS = ['max', 'min', 'avg', 'last', 'slope', 'p95']
SUSTAINED = 60          # sustainedFor 60s, where every instance holds every point
BUDGET = 0.1            # breachBudget 0.1: the 90th percentile, nearest rank


def load(path):
    with open(path, encoding='utf-8') as f:
        return json.load(f)


def save(path, obj, indent=1):
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        json.dump(obj, f, indent=indent, ensure_ascii=False)
        f.write('\n')


def catalogue(kind):
    return load(os.path.join(CATALOGUE, kind + '.json'))


# ---- the questions, by the documented rules (Tutorial 16 "The rate window", the catalogue's index.json) --------------

def duration(seconds):
    """A whole number of seconds as Prometheus writes it, in the largest whole unit: 60 is 1m, 90 is 90s."""
    for unit, size in (('d', 86400), ('h', 3600), ('m', 60)):
        if seconds % size == 0:
            return '%d%s' % (seconds // size, unit)
    return '%ds' % seconds


def rate_window(scrape, step):
    return duration(max(4 * scrape, step + scrape))


def seconds_of(window):
    """duration() read back: 4m is 240."""
    return int(window[:-1]) * {'s': 1, 'm': 60, 'h': 3600, 'd': 86400}[window[-1]]


def fill(template, match, window, unit=''):
    match = (match or '').strip()
    if unit == '/min' and seconds_of(window) < 60:
        window = '1m'    # a count is taken over a whole minute at least
    elif unit == '/min' and seconds_of(window) > 60:
        # increase() is the growth over the whole window: a count per minute is that, times 60 over its seconds
        template = template.replace('[${rateWindow}])', '[${rateWindow}]) * 60 / %d' % seconds_of(window))
    return (template.replace('${rateWindow}', window)
            .replace('${match}', '{' + match + '}' if match else '')
            .replace('${andMatch}', ',' + match if match else ''))


def finite(query):
    return '((%s) > -Inf) < +Inf' % query


def own_numbers_query(query, across, length, step):
    """One instant query: every reducer over the window's points, folded across the instances."""
    over = '(%s)[%ds:%ds]' % (finite(query), length + 1, step)
    parts = [('max', '%s(max_over_time(%s))'), ('min', '%s(min_over_time(%s))'), ('avg', '%s(avg_over_time(%s))'),
             ('last', '%s(last_over_time(%s))'), ('slope', '60 * %s(deriv(%s))'),
             ('interpolated95', '%s(quantile_over_time(0.95, %s))')]
    asked = ['label_replace(%s, "number", "%s", "", "")' % (form % (across, over), name) for name, form in parts]
    asked.append('label_replace(sum(count_over_time(%s)), "number", "points", "", "")' % over)
    asked.append('label_replace(count(count_over_time(%s)), "number", "instances", "", "")' % over)
    held = 'min_over_time((%s)[%ds:%ds])' % (finite(query), SUSTAINED + 1, step)
    asked.append('label_replace(%s(max_over_time((%s)[%ds:%ds])), "number", "sustained", "", "")'
                 % (across, held, length - SUSTAINED + 1, step))
    return ' or '.join(asked)


def get(url, params=None):
    if params:
        url += '?' + urllib.parse.urlencode(params)
    try:
        with urllib.request.urlopen(url, timeout=60) as r:
            body = json.load(r)
    except urllib.error.HTTPError as e:
        raise SystemExit('%s answered %d: %s' % (url[:200], e.code, e.read().decode('utf-8', 'replace')[:400]))
    if body.get('status') != 'success':
        raise SystemExit('%s: %s' % (url[:200], body))
    return body


# ---- recording ---------------------------------------------------------------------------------------------------------

def record_metric(url, component, kind, metric, match, window, start, end, step):
    across = metric.get('across') or 'max'
    query = fill(metric['queries']['prometheus'], match, window, metric.get('unit'))
    answer = get(url + '/query_range', {'query': query, 'start': start, 'end': end, 'step': '%ds' % step})
    own = get(url + '/query', {'query': own_numbers_query(query, across, end - start, step), 'time': end})
    numbers = {}
    for r in own['data']['result']:
        numbers[r['metric']['number']] = float(r['value'][1])
    result = sorted(answer['data']['result'], key=lambda r: json.dumps(r['metric'], sort_keys=True))
    return {'component': component, 'type': kind, 'metric': metric['name'], 'reduce': metric['reduce'], 'across': across,
            'query': query, 'result': result, 'prometheus': numbers}


def write_set(directory, header, metrics):
    os.makedirs(directory, exist_ok=True)
    save(os.path.join(directory, 'set.json'), header)
    types = []
    for m in metrics:
        if m['type'] not in types:
            types.append(m['type'])
    for kind in types:
        lines = ['{"type": %s, "metrics": [' % json.dumps(kind)]
        rows = [json.dumps(m, ensure_ascii=False, separators=(',', ':')) for m in metrics if m['type'] == kind]
        lines.append(',\n'.join(rows))
        lines.append(']}')
        with open(os.path.join(directory, kind + '.json'), 'w', encoding='utf-8', newline='\n') as f:
            f.write('\n'.join(lines) + '\n')


def record_set(directory, url, header, components, start, end, step, scrape):
    window = header['rateWindow'] = rate_window(scrape, step)
    header.update(window={'start': start, 'end': end}, step=step, scrape=scrape,
                  components={c: {'type': t, 'match': m} for c, t, m in components})
    metrics = []
    for component, kind, match in components:
        for metric in catalogue(kind)['metrics']:
            if (metric.get('queries') or {}).get('prometheus'):
                metrics.append(record_metric(url, component, kind, metric, match, window, start, end, step))
    write_set(directory, header, metrics)
    held = sum(1 for m in metrics if m['prometheus'])
    print('%s: %d metrics recorded, %d with data' % (os.path.basename(directory), len(metrics), held))
    for m in metrics:
        if not m['prometheus']:
            print('  no data: %s/%s' % (m['component'], m['metric']))


def cmd_record(args):
    a = argparse.ArgumentParser(prog='server-recordings.py record')
    a.add_argument('dir')
    a.add_argument('--url', required=True)
    a.add_argument('--origin', required=True)
    a.add_argument('--end', type=int, required=True)
    a.add_argument('--length', type=int, default=600)
    a.add_argument('--step', type=int, default=15)
    a.add_argument('--scrape', type=int, default=15)
    a.add_argument('--jobs', default='')
    a.add_argument('--exporter', action='append', default=[])
    a.add_argument('--component', action='append', required=True)
    o = a.parse_args(args)
    end = o.end - o.end % o.step
    start = end - o.length
    if o.length % o.step:
        raise SystemExit('--length must be a whole number of steps')
    # Asked about a time still to come, Prometheus repeats the newest sample it has: a point nothing measured.
    now = float(get(o.url + '/query', {'query': 'time()'})['data']['result'][0])
    if now < end + o.scrape:
        raise SystemExit('the window ends at %s and Prometheus\' clock says %s: record it %d s after its end - nothing recorded'
                         % (iso(end * 1000), iso(int(now) * 1000), o.scrape))
    targets = get(o.url + '/targets', {'state': 'active'})['data']['activeTargets']
    for job in [j for j in o.jobs.split(',') if j]:
        mine = [t for t in targets if t['labels'].get('job') == job]
        down = [t['labels'].get('instance') for t in mine if t['health'] != 'up']
        if not mine or down:
            raise SystemExit('job %s: %d targets, not up: %s - nothing recorded' % (job, len(mine), down))
    components = []
    for text in o.component:
        name, rest = text.split('=', 1)
        kind, match = rest.split(':', 1)
        components.append((name, kind, match))
    header = {
        'origin': o.origin,
        'prometheus': get(o.url + '/status/buildinfo')['data']['version'],
        'exporters': dict(e.split('=', 1) for e in o.exporter),
        'targets': sorted([{'job': t['labels'].get('job'), 'health': t['health'], 'scrapeInterval': t['scrapeInterval']}
                           for t in targets], key=lambda t: json.dumps(t, sort_keys=True)),
    }
    record_set(o.dir, o.url, header, components, start, end, o.step, o.scrape)


# ---- the hand-made sets ------------------------------------------------------------------------------------------------

T0 = 1700000040         # a whole minute; every hand-made run is T0 .. T0 + 600
STALE = 'stale'         # Prometheus' own marker for a target that went away, a NaN of these very bits
STALE_BITS = struct.pack('<Q', 0x7ff0000000000002)


def by_hand_rate(samples, t, window):
    """Prometheus' documented rate() over (t - window, t], written out: the increase with each reset's last value added
    back, stretched to the window's edges when the first and last sample are within 1.1 sample spacings of them, else by
    half a spacing, and never further back than where the counter would have been 0."""
    inside = [(a, b) for a, b in samples if t - window < a <= t]
    if len(inside) < 2:
        return None
    increase = inside[-1][1] - inside[0][1]
    for (_, before), (_, after) in zip(inside, inside[1:]):
        if after < before:
            increase += before
    sampled = inside[-1][0] - inside[0][0]
    spacing = sampled / (len(inside) - 1)
    left = inside[0][0] - (t - window)
    right = t - inside[-1][0]
    if left >= spacing * 1.1:
        left = spacing / 2
    if increase > 0 and inside[0][1] >= 0:
        left = min(left, sampled * inside[0][1] / increase)
    if right >= spacing * 1.1:
        right = spacing / 2
    return increase * (sampled + left + right) / sampled / window


def rates(samples, window, step=15):
    out = [(t, by_hand_rate(samples, t, window)) for t in range(0, 601, step)]
    return [v for _, v in out if v is not None]


def mean(values):
    return sum(values) / len(values)


class Series:
    """Samples at offsets from T0, by name and labels."""

    def __init__(self):
        self.all = {}

    def add(self, name, labels, samples):
        key = (name, tuple(sorted(labels.items())))
        self.all.setdefault(key, []).extend(samples)

    def http(self, labels, times, per_scrape, first, slow_from=None):
        """One route of a service: per_scrape requests between two samples of 100 ms each on average, half of them under
        100 ms and all under 200 ms, so the 95th percentile by its buckets is 100 + 100 x (0.95 - 0.5) / 0.5 = 190 ms."""
        count = [(t, first + per_scrape(t)) for t in times]
        base = dict(labels, uri='/orders', status='200')
        self.add('http_server_requests_seconds_count', base, count)
        self.add('http_server_requests_seconds_sum', base, [(t, v / 10.0) for t, v in count])
        self.add('http_server_requests_seconds_max', base, [(t, 0.25) for t in times])
        for le, share in (('0.1', 0.5), ('0.2', 1.0), ('+Inf', 1.0)):
            self.add('http_server_requests_seconds_bucket', dict(base, le=le), [(t, v * share) for t, v in count])
        return count

    def stale(self, name_prefix, instance, at):
        for (name, labels), samples in self.all.items():
            if name.startswith(name_prefix) and instance in dict(labels).values():
                samples.append((at, STALE))


def varint(n):
    out = bytearray()
    while True:
        b = n & 0x7f
        n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def field(number, body):
    return varint(number << 3 | 2) + varint(len(body)) + body


def snappy_plain(data):
    """The snappy block format with nothing compressed: the length, then literal runs of up to 64 KiB."""
    out = bytearray(varint(len(data)))
    for i in range(0, len(data), 65536):
        part = data[i:i + 65536]
        out += bytes([61 << 2]) + struct.pack('<H', len(part) - 1) + part
    return bytes(out)


def push(url, series):
    body = bytearray()
    for (name, labels), samples in sorted(series.all.items()):
        one = bytearray()
        for k, v in sorted(list(labels) + [('__name__', name)]):
            one += field(1, field(1, k.encode()) + field(2, v.encode()))
        for offset, value in sorted(samples, key=lambda s: s[0]):
            bits = STALE_BITS if value is STALE else struct.pack('<d', value)
            one += field(2, varint(1 << 3 | 1) + bits + varint(2 << 3 | 0) + varint((T0 + offset) * 1000))
        body += field(1, bytes(one))
    r = urllib.request.Request(url + '/write', data=snappy_plain(bytes(body)), method='POST', headers={
        'Content-Encoding': 'snappy', 'Content-Type': 'application/x-protobuf', 'X-Prometheus-Remote-Write-Version': '0.1.0'})
    try:
        with urllib.request.urlopen(r, timeout=60) as answer:
            answer.read()
    except urllib.error.HTTPError as e:
        raise SystemExit('remote write answered %d: %s' % (e.code, e.read().decode('utf-8', 'replace')[:400]))


def every(first, last, spacing):
    return list(range(first, last + 1, spacing))


def hand_sets():
    """Each hand-made set: its components, its samples, what the targets report at the end, the numbers by hand."""
    out = []

    # A counter reset: 2 requests a second (30 a scrape); at 300 s the process restarts at the same address and its
    # counter, counted from 0, reads 12.
    s = Series()
    api = {'set': 'counter-reset', 'app': 'api', 'instance': '10.1.0.1:8080'}
    before, after = every(-300, 285, 15), every(300, 600, 15)
    count = (s.http(api, before, lambda t: 2 * (t + 300), 1000) + s.http(api, after, lambda t: 2 * (t - 300), 12))
    pauses = [(t, 500 + (t + 300) // 15) for t in before] + [(t, (t - 300) // 15) for t in after]
    s.add('jvm_gc_pause_seconds_count', dict(api, action='end of minor GC'), pauses)
    s.add('jvm_gc_pause_seconds_sum', dict(api, action='end of minor GC'), [(t, v / 100.0) for t, v in pauses])
    s.add('jvm_gc_pause_seconds_max', dict(api, action='end of minor GC'), [(t, 0.02) for t in before + after])
    s.add('jvm_memory_used_bytes', dict(api, area='heap', id='G1 Eden Space'),
          [(t, 100e6 + 4e5 * ((t + 300) % 120)) for t in before] + [(t, 40e6 + 1e5 * (t - 300)) for t in after])
    s.add('jvm_memory_max_bytes', dict(api, area='heap', id='G1 Eden Space'), [(t, 256e6) for t in before + after])
    s.add('jvm_gc_live_data_size_bytes', api, [(t, 30e6 + 1e4 * (t + 300)) for t in before] + [(t, 22e6 + 2e4 * (t - 300)) for t in after])
    s.add('jvm_threads_live_threads', api, [(t, 40) for t in before] + [(t, 31) for t in after])
    s.add('process_cpu_usage', api, [(t, 0.1 + 0.001 * ((t + 300) // 15 % 7)) for t in before + after])
    out.append({
        'name': 'counter-reset', 'scrape': 15, 'targets': ['15s'], 'series': s,
        'origin': 'hand-made: 2 requests a second scraped every 15 s; at minute 5 the process restarts at the same '
                  'address and its counter reads 12',
        'components': [('api', 'http-service', 'set="counter-reset",app="api"'),
                       ('api-jvm', 'jvm', 'set="counter-reset",app="api"')],
        'byHand': {
            'api/requests.rate avg': [80.5 / 41, '37 steps at 2.0; 1.6 three times (72 in 45 s: the 60 before the reset '
                                     'and the 12 after it); 1.7 once (90 stretched from 45 s to 51 s, where the counter '
                                     'was 0, in 60 s): 80.5 / 41'],
            'api/requests.rate min': [1.6, '72 in 45 s'],
            'api/requests.rate max': [2.0, '90 in 45 s'],
            'api/latency.mean max': [100.0, 'every request 100 ms, before and after'],
            'api/latency.p95 max': [190.0, 'half under 100 ms, all under 200 ms: 100 + 100 x 0.45 / 0.5'],
            'api/errors.5xx.pct max': [0.0, 'no 5xx series: 0 x the request rate'],
        },
        'rules': {'api/requests.rate avg': mean(rates(count, 60)), 'api/requests.rate min': min(rates(count, 60)),
                  'api-jvm/gc.pauses.rate max': 60 * max(rates(pauses, 60))},
    })

    # A restarted pod: the old one last scraped at 270 s and marked stale at 285 s, the new one, at another address,
    # first scraped at 330 s with 15 requests on its counter. Beside it, a worker whose container is killed for its
    # memory at 300 s and started again in place: its restart counter goes from 0 to 1.
    s = Series()
    name = {'set': 'restarted-pod', 'app': 'api'}
    old_t, new_t = every(-300, 270, 15), every(330, 600, 15)
    old = s.http(dict(name, instance='10.1.0.1:8080', pod='api-5d9c-old'), old_t, lambda t: 2 * (t + 300), 1000)
    new = s.http(dict(name, instance='10.1.0.2:8080', pod='api-5d9c-new'), new_t, lambda t: 2 * (t - 330), 15)
    s.stale('http_', '10.1.0.1:8080', 285)
    pods = {'set': 'restarted-pod', 'namespace': 'shop'}
    for pod, container, times, cpu, memory in (
            ('api-5d9c-old', 'api', old_t, 0.2, lambda t: 200 * 2 ** 20),
            ('api-5d9c-new', 'api', new_t, 0.3, lambda t: 150 * 2 ** 20),
            ('worker-0', 'worker', every(-300, 600, 15), 0.1,
             lambda t: (100 + (t + 300) // 15 * 10 if t < 300 else 80) * 2 ** 20)):
        c = dict(pods, pod=pod, container=container, image='shop/' + container)
        s.add('container_cpu_usage_seconds_total', c, [(t, 50 + cpu * (t + 300)) for t in times])
        s.add('container_memory_working_set_bytes', c, [(t, memory(t)) for t in times])
        k = dict(pods, pod=pod, container=container)
        s.add('kube_pod_container_resource_limits', dict(k, resource='cpu', unit='core'), [(t, 1) for t in times])
        s.add('kube_pod_container_resource_limits', dict(k, resource='memory', unit='byte'), [(t, 512 * 2 ** 20) for t in times])
        s.add('kube_pod_container_status_restarts_total', k, [(t, 1 if pod == 'worker-0' and t >= 300 else 0) for t in times])
        s.add('container_cpu_cfs_periods_total', c, [(t, 10 * (t + 300)) for t in times])
        s.add('container_cpu_cfs_throttled_periods_total', c, [(t, (t + 300)) for t in times])
        if pod == 'api-5d9c-old':
            for prefix in ('container_', 'kube_'):
                s.stale(prefix, pod, 285)
    s.add('kube_pod_container_status_last_terminated_reason', dict(pods, pod='worker-0', container='worker', reason='OOMKilled'),
          [(t, 1) for t in every(300, 600, 15)])
    out.append({
        'name': 'restarted-pod', 'scrape': 15, 'targets': ['15s'], 'series': s,
        'origin': 'hand-made: a pod replaced at minute 5 (last scraped at 4:30, stale at 4:45, the new one at another '
                  'address first scraped at 5:30), and a container killed for its memory and restarted in place at 5:00',
        'components': [('api', 'http-service', 'set="restarted-pod",app="api"'),
                       ('pods', 'kubernetes-pod', 'set="restarted-pod"')],
        'byHand': {
            'api/requests.rate avg': [1.875, 'the new pod: 0.75, 1.25 and 1.75 while its first minute fills, then 15 '
                                     'steps at 2.0: 33.75 / 18; the old pod is higher, 41.25 / 21, and the catalogue '
                                     'folds a request rate by min'],
            'api/latency.mean max': [100.0, 'every request 100 ms on both pods'],
            'pods/restarts max': [1.0, 'the counter from 0 to 1, stretched to no earlier than where it was 0'],
            'pods/restarts.oom max': [1.0, 'the same restart, its last reason OOMKilled'],
            'pods/memory.limit.used.pct max': [100 * 490 / 512.0, 'the worker at 285 s: 100 MiB and 39 scrapes of 10 MiB more, '
                                          'of 512 MiB'],
        },
        'rules': {'api/requests.rate avg': min(mean(rates(old, 60)), mean(rates(new, 60)))},
        'figures': {'api/requests.rate': {'instances': 2, 'points': 39, 'expected': 41, 'gap': [300, 345]}},
    })

    # A topic's first failed writes: five at 130 s. Kafka makes the topic's counter with the first of them, so its first
    # scrape, at 135 s, holds all five already; the broker's total stood at 2 (the other topic's old failures) all along.
    s = Series()
    broker = {'set': 'kafka-first-failures', 'instance': '10.1.0.9:9404'}
    all_t = every(-300, 600, 15)
    failed, messages = ('kafka_server_brokertopicmetrics_%s_total' % n for n in ('failedproducerequests', 'messagesin'))
    s.add(failed, broker, [(t, 7 if t > 130 else 2) for t in all_t])
    s.add(failed, dict(broker, topic='payments'), [(t, 2) for t in all_t])
    s.add(failed, dict(broker, topic='orders'), [(t, 5) for t in all_t if t > 130])
    for topic, a_second in ((None, 3), ('orders', 1), ('payments', 2)):
        s.add(messages, dict(broker, topic=topic) if topic else broker, [(t, 1000 + a_second * (t + 300)) for t in all_t])
    total = [(t, 7 if t > 130 else 2) for t in all_t]
    out.append({
        'name': 'kafka-first-failures', 'scrape': 15, 'targets': ['15s'], 'series': s,
        'origin': 'hand-made: five writes to a topic fail at 2:10, the first of that topic, between two scrapes; Kafka '
                  'makes the topic\'s counter with them, and the broker\'s total was there before',
        'components': [('kafka', 'kafka', 'set="kafka-first-failures"'),
                       ('orders', 'kafka', 'set="kafka-first-failures",topic="orders"')],
        'byHand': {
            'kafka/requests.produce.failed max': [5 * 60 / 45.0, 'the broker\'s total from 2 to 7: 5 in 45 s, stretched to the minute'],
            'orders/requests.produce.failed max': [0.0, 'the topic\'s counter holds 5 at its first scrape and stays there: '
                                                  'what came before a series\' first sample is not counted'],
            'kafka/messages.in.rate max': [3.0, '1 a second to orders and 2 to payments, the broker\'s own total not added'],
        },
        'rules': {'kafka/requests.produce.failed max': 60 * max(rates(total, 60))},
    })

    # Other scrape intervals than 15 s; in the first three it changed at minute 5. Prometheus' targets report only today's.
    def interval(name, times, scrape, targets, origin, by_hand, figures, flags=None):
        s = Series()
        labels = {'set': name, 'app': 'api', 'instance': '10.1.0.1:8080'}
        count = s.http(labels, times, lambda t: 2 * (t + 300), 1000)
        s.add('jvm_threads_live_threads', labels, [(t, 40 + (t + 300) // 60) for t in times])
        s.add('jvm_memory_used_bytes', dict(labels, area='heap', id='G1 Old Gen'), [(t, 64e6 + 1e4 * (t + 300)) for t in times])
        s.add('jvm_memory_max_bytes', dict(labels, area='heap', id='G1 Old Gen'), [(t, 256e6) for t in times])
        # One pause more every 15 s, however often it is scraped: 4 in any minute
        pauses = [(t, 500 + (t + 300) // 15) for t in times]
        s.add('jvm_gc_pause_seconds_count', dict(labels, action='end of minor GC'), pauses)
        window = max(4 * scrape, 2 * scrape)
        by_hand = dict({'api-jvm/gc.pauses.rate max': [4.0, 'one pause every 15 s is 4 a minute']}, **by_hand)
        out.append({
            'name': name, 'scrape': scrape, 'targets': targets, 'series': s, 'origin': origin, 'flags': flags or [],
            'components': [('api', 'http-service', 'set="%s",app="api"' % name), ('api-jvm', 'jvm', 'set="%s",app="api"' % name)],
            'byHand': by_hand, 'figures': figures,
            'rules': {'api/requests.rate avg': mean(rates(count, window, scrape)),
                      'api-jvm/gc.pauses.rate avg': 60 * mean(rates(pauses, max(window, 60), scrape))},
        })

    faster = every(-300, 300, 60) + every(315, 600, 15)
    interval('interval-slower', every(-300, 300, 15) + every(360, 600, 60), 60, ['1m'],
             'hand-made: scraped every 15 s, then every 60 s from minute 5; the targets report 1m at the end',
             {'api/requests.rate avg': [2.0, 'every 4-minute window reaches both its edges, so each step reads 2.0']},
             {'api/requests.rate': {'instances': 1, 'points': 11, 'expected': 11, 'gap': None}})
    interval('interval-faster', faster, 15, ['15s'],
             'hand-made: scraped every 60 s, then every 15 s from minute 5; the targets report 15s at the end',
             {'api/requests.rate avg': [1.9, 'a 1-minute window holds one sample of the first half, so no rate; then 0.75, '
                                       '1.25 and 18 steps at 2.0: 38 / 20']},
             {'api/requests.rate': {'instances': 1, 'points': 20, 'expected': 41, 'gap': [0, 315]},
              'api-jvm/threads.live': {'instances': 1, 'points': 41, 'expected': 41, 'gap': None}})
    interval('interval-faster-given', faster, 60, ['15s'],
             'the same samples as interval-faster, collected with --scrape-interval 60s, the interval the run began with',
             {'api/requests.rate avg': [mean([2, 2, 2, 2, 2, 2, 1.625, 19 / 12.0, 1.5625, 2, 2]),
                                       'eight steps at 2.0; 1.625, 1.5833 and 1.5625 in the three 4-minute windows that hold '
                                       'both spacings, which Prometheus stretches by half the mean spacing only']},
             {'api/requests.rate': {'instances': 1, 'points': 11, 'expected': 11, 'gap': None}},
             ['--scrape-interval', '60s'])
    interval('interval-short', every(-300, 600, 5), 5, ['5s'],
             'hand-made: scraped every 5 s, so a rate reads 20 s and a count a whole minute',
             {'api/requests.rate avg': [2.0, 'steady, so every 20-second window reads 2.0'],
              'api-jvm/gc.pauses.rate max': [4 * 60 / 55.0, 'at most 4 of the pauses, one every 15 s, lie between the first and '
                                             'the last of a minute\'s 12 scrapes, 55 s apart; Prometheus stretches them to 60 s']},
             {'api/requests.rate': {'instances': 1, 'points': 121, 'expected': 121, 'gap': None}})
    return out


def cmd_hand_made(args):
    a = argparse.ArgumentParser(prog='server-recordings.py hand-made')
    a.add_argument('dir')
    a.add_argument('--url', required=True)
    o = a.parse_args(args)
    version = get(o.url + '/status/buildinfo')['data']['version']
    sets = hand_sets()
    # Every series in one write, so the store takes the whole span at once.
    everything = Series()
    for h in sets:
        everything.all.update(h['series'].all)
    push(o.url, everything)
    for h in sets:
        directory = os.path.join(o.dir, h['name'])
        header = {'origin': h['origin'], 'prometheus': version, 'flags': h.get('flags', []),
                  'targets': [{'job': 'hand-made', 'health': 'up', 'scrapeInterval': i} for i in h['targets']],
                  'byHand': h['byHand'], 'figures': h.get('figures', {})}
        record_set(directory, o.url, header, h['components'], T0, T0 + 600, h['scrape'], h['scrape'])
        # Hand, rule written out, and Prometheus: the three agree, or nothing is worth replaying.
        numbers = {(m['component'] + '/' + m['metric']): m['prometheus'] for m in set_metrics(directory)}
        for source in (h['rules'].items(), [(k, v[0]) for k, v in h['byHand'].items()]):
            for key, value in source:
                metric, number = key.rsplit(' ', 1)
                got = numbers[metric].get(number)
                if got is None or not close(got, value):
                    raise SystemExit('%s: %s is %r by hand and %r from Prometheus' % (h['name'], key, value, got))


# ---- replaying ---------------------------------------------------------------------------------------------------------

def set_metrics(directory):
    out = []
    for name in sorted(os.listdir(directory)):
        if name.endswith('.json') and name != 'set.json':
            out.extend(load(os.path.join(directory, name))['metrics'])
    return out


def close(a, b, size=1e-9):
    return abs(a - b) <= max(size * max(abs(a), abs(b)), 1e-12)


def points_of(result):
    """Each instance's finite points, as WIR states it reads them: NaN and infinity are a gap."""
    return [[(int(round(float(t) * 1000)), float(v)) for t, v in r['values'] if math.isfinite(float(v))] for r in result]


def nearest_rank(values, percent):
    ordered = sorted(values)
    # In whole thousandths of a percent, so 90% of 10 points is the 9th and not, by a rounding of 0.9 x 10, the 10th.
    rank = -(-len(ordered) * int(round(percent * 1000)) // 100000)
    return ordered[max(1, rank) - 1]


def percentile(values, percent):
    """JMeter's StatCalculator.getPercentPoint, the Aggregate Report's: the value at rank round(n x p), p a 32-bit float."""
    def single(x):
        return struct.unpack('<f', struct.pack('<f', x))[0]
    rank = math.floor(len(values) * single(single(percent) / 100) + 0.5)
    return sorted(values)[max(1, min(len(values), rank)) - 1]


def fold(values, across):
    return min(values) if across == 'min' else max(values) if across == 'max' else mean(values)


def expected_of(metric, header):
    """What each assert of this metric must state, by reducer; None where there is nothing to reduce."""
    instances = [p for p in points_of(metric['result']) if p]
    own = metric['prometheus']
    if not instances:
        return dict.fromkeys(KINDS)
    out = {k: own.get(k) for k in ('max', 'min', 'avg', 'last', 'slope')}
    out['p95'] = fold([percentile([v for _, v in p], 95) for p in instances], metric['across'])
    steps = (header['window']['end'] - header['window']['start']) // header['step'] + 1
    if header['step'] >= SUSTAINED:
        out['sustained'] = own.get('max')       # Tutorial 16: "One no longer than a step is the plain reducer"
    elif SUSTAINED % header['step'] == 0 and all(len(p) == steps for p in instances):
        out['sustained'] = own.get('sustained')
    out['budget'] = fold([nearest_rank([v for _, v in p], 100 - 100 * BUDGET) for p in instances], metric['across'])
    return out


def reduce_of(kind):
    if kind == 'sustained':
        return {'kind': 'max', 'over': {'sustainedFor': '%ds' % SUSTAINED}}
    if kind == 'budget':
        return {'kind': 'max', 'over': {'breachBudget': BUDGET}}
    return {'kind': kind}


def asserts_of(metrics, header):
    """One assert a metric and reducer. Its limits sit a billionth beside Prometheus' number: between them on the
    catalogue's own reducer (PASS), under it on every other (FAIL), so each verdict is a second reading of the number."""
    out = []
    for m in metrics:
        component = m['component']
        expected = expected_of(m, header)
        for kind, value in [('', expected.get(m['reduce']))] + sorted(expected.items()):
            a = {'id': '%s--%s%s' % (component, m['metric'], '--' + kind if kind else ''), 'component': component, 'metric': m['metric']}
            margin = max(1e-9 * abs(value), 1e-12) if value is not None else 0
            if kind:
                a['reduce'] = reduce_of(kind)
                a['fail'] = {'gt': (value or 0) - margin}
            else:
                a['warn'] = {'lt': (value or 0) - margin}
                a['fail'] = {'gt': (value or 0) + margin}
            out.append((a, kind, value, m))
    return out


def cmd_prepare(args):
    directory, work = args
    header = load(os.path.join(directory, 'set.json'))
    metrics = set_metrics(directory)
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(os.path.join(work, 'recording'))
    start, end = header['window']['start'] * 1000, header['window']['end'] * 1000
    rows = ['timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,bytes,sentBytes,'
            'grpThreads,allThreads,URL,Latency,IdleTime,Connect']
    for t in list(range(start, end - 10000, 10000)) + [end - 100]:
        rows.append('%d,100,GET /orders,200,OK,Thread-1,text,true,,512,64,1,1,null,50,0,10' % t)
    with open(os.path.join(work, 'run.jtl'), 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(rows) + '\n')
    asserts = [a for a, _, _, _ in asserts_of(metrics, header)]
    save(os.path.join(work, 'annotations.json'), {'serverMetrics': {'components': header['components'], 'asserts': asserts}})
    for m in metrics:
        digest = hashlib.sha256(m['query'].encode('utf-8')).hexdigest()[:16]
        save(os.path.join(work, 'recording', digest + '.json'), envelope(m['result']), None)
    with open(os.path.join(work, 'flags.txt'), 'w', encoding='utf-8', newline='\n') as f:
        f.write(' '.join(header.get('flags', [])) + '\n')
    # A recording is replayed under the window it was recorded at (Tutorial 16), and at its step.
    with open(os.path.join(work, 'recording-flags.txt'), 'w', encoding='utf-8', newline='\n') as f:
        f.write('--scrape-interval %ds --step %ds\n' % (header['scrape'], header['step']))


def envelope(result):
    return {'status': 'success', 'data': {'resultType': 'matrix', 'result': result}}


def planted(result, plant):
    result = json.loads(json.dumps(result))
    if plant == 'value':
        for r in result[:1]:
            finite_at = [i for i, (_, v) in enumerate(r['values']) if math.isfinite(float(v))]
            if finite_at:
                i = finite_at[len(finite_at) // 2]
                r['values'][i][1] = repr(float(r['values'][i][1]) * 1.5 + 1)
    elif plant == 'lost-points':
        for r in result:
            middle = len(r['values']) // 2
            del r['values'][middle:middle + 3]
    elif plant == 'lost-instance' and result:
        result.pop()
    return result


def cmd_serve(args):
    sets_dir, work = args[0], args[1]
    port_from, port_to = (int(args[2]), int(args[3])) if len(args) > 3 else (0, 0)
    plant = os.environ.get('WIR_SERVER_PLANT', '')
    held = {}
    for name in sorted(os.listdir(sets_dir)):
        directory = os.path.join(sets_dir, name)
        if os.path.isfile(os.path.join(directory, 'set.json')):
            header = load(os.path.join(directory, 'set.json'))
            held[name] = (header, {m['query']: m['result'] for m in set_metrics(directory)})
    log = open(os.path.join(work, 'requests.jsonl'), 'w', encoding='utf-8', newline='\n')
    lock = threading.Lock()

    class Handler(http.server.BaseHTTPRequestHandler):
        protocol_version = 'HTTP/1.1'

        def log_message(self, *a):
            pass

        def do_GET(self):
            url = urllib.parse.urlsplit(self.path)
            asked = {k: v[0] for k, v in urllib.parse.parse_qs(url.query, keep_blank_values=True).items()}
            parts = url.path.strip('/').split('/')
            code, body, known = answer(held, parts, asked, plant)
            with lock:
                log.write(json.dumps({'set': parts[0], 'path': '/'.join(parts[1:]), 'asked': asked, 'held': known, 'code': code}) + '\n')
                log.flush()
            data = json.dumps(body).encode('utf-8')
            self.send_response(code)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            self.wfile.write(data)

    server = listen(Handler, port_from, port_to)
    with open(os.path.join(work, 'port'), 'w', encoding='utf-8') as f:
        f.write(str(server.server_address[1]))
    threading.Thread(target=server.serve_forever, daemon=True).start()
    wait_for_stop(work)
    server.shutdown()


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request, client_address):
        if not isinstance(sys.exc_info()[1], OSError):      # a client that hung up is no fault of the stand-in
            super().handle_error(request, client_address)


def listen(handler, port_from, port_to):
    for port in range(port_from, port_to + 1):
        try:
            return Server(('127.0.0.1', port), handler)
        except OSError:
            continue
    raise SystemExit('no free port from %d to %d' % (port_from, port_to))


def wait_for_stop(work, seconds=600):
    until = time.time() + seconds
    while time.time() < until and not os.path.exists(os.path.join(work, 'stop')):
        time.sleep(0.2)


def answer(held, parts, asked, plant):
    """Prometheus' answer to a question the set holds, and an error naming any other: (code, body, held)."""
    if len(parts) != 4 or parts[0] not in held or parts[1:3] != ['api', 'v1']:
        return 404, {'status': 'error', 'errorType': 'not_found', 'error': 'the stand-in has no ' + '/'.join(parts)}, False
    header, answers = held[parts[0]]
    if parts[3] == 'targets' and asked == {'state': 'active'}:
        return 200, {'status': 'success', 'data': {'activeTargets': [
            {'labels': {'job': t['job']}, 'health': t['health'],
             'scrapeInterval': duration(2 * header['scrape']) if plant == 'rate-window' else t['scrapeInterval']}
            for t in header['targets']], 'droppedTargets': []}}, True
    window = header['window']
    wanted = {'start': str(window['start']), 'end': str(window['end']), 'step': '%ds' % header['step']}
    if parts[3] == 'query_range' and asked.get('query') in answers and {k: asked.get(k) for k in wanted} == wanted:
        return 200, envelope(planted(answers[asked['query']], plant)), True
    return 400, {'status': 'error', 'errorType': 'bad_data', 'error': 'not in the recording: ' + json.dumps(asked)}, False


# ---- the check ---------------------------------------------------------------------------------------------------------

def coverage(instances, start, end, step_ms):
    """Tutorial 13, "Coverage is of the judged time", written again: the spacing is the most common gap between a
    series' points (the smaller on a tie), from three points up, else the step asked; the grid starts at the first point
    and repeats both ways; covered is the grid times holding a point. A hole is two or more empty grid times in a row."""
    gaps = {}
    for points in instances:
        for (a, _), (b, _) in zip(points, points[1:]):
            gaps[b - a] = gaps.get(b - a, 0) + 1
    spacing = step_ms
    if gaps:
        most = max(gaps.values())
        if most >= 2 and most * 2 >= sum(gaps.values()):
            spacing = min(g for g, n in gaps.items() if n == most)
    times = sorted({t for points in instances for t, _ in points})
    first = times[0]
    grid = list(range(first, start - 1, -spacing))[::-1] + list(range(first + spacing, end + 1, spacing))
    held = {min(grid, key=lambda g: abs(g - t)) for t in times}
    longest, hole, run = 1, None, []
    for g in grid + [None]:
        if g is not None and g not in held:
            run.append(g)
            continue
        if len(run) > longest:
            longest = len(run)
            left = [t for t in times if t < run[0]]
            right = [t for t in times if t > run[-1]]
            hole = (left[-1] if left else start, right[0] if right else end)
        run = []
    return {'points': len(held), 'expected': len(grid), 'spacing': spacing, 'first': first, 'last': times[-1], 'hole': hole}


def iso(ms):
    text = time.strftime('%Y-%m-%dT%H:%M:%S', time.gmtime(ms // 1000))
    return text + ('.%03dZ' % (ms % 1000) if ms % 1000 else 'Z')


def page_data(path):
    spec = importlib.util.spec_from_file_location('canonicalise_artifact', os.path.join(HERE, 'canonicalise-artifact.py'))
    canon = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(canon)
    with open(path, encoding='utf-8') as f:
        text = f.read()
    m = re.search(r'var chartData = (["\'])', text)
    return json.loads(canon._js_string_at(text, m.start(1)))


class Checks:
    def __init__(self, name):
        self.name, self.rows = name, []

    def hold(self, what, expected, actual, ok=None, note=''):
        ok = expected == actual if ok is None else ok
        self.rows.append(('PASS' if ok else 'FAIL', what, expected, actual, note))

    def number(self, what, expected, actual, size=1e-9, note=''):
        ok = actual is not None and expected is not None and close(float(expected), float(actual), size)
        self.hold(what, expected, actual, ok, note)

    def print(self):
        for status, what, expected, actual, note in self.rows:
            print('\t'.join([self.name, status, what, 'expected ' + str(expected), 'actual ' + str(actual), note]))
        failed = sum(1 for r in self.rows if r[0] == 'FAIL')
        print('%s: %d checks, %d pass, %d fail' % (self.name, len(self.rows), len(self.rows) - failed, failed))
        return 1 if failed or not self.rows else 0


def cmd_check(args):
    directory, work, requests = args
    name = os.path.basename(os.path.abspath(directory))
    header = load(os.path.join(directory, 'set.json'))
    metrics = set_metrics(directory)
    checks = Checks(name)
    start, end, step_ms = header['window']['start'] * 1000, header['window']['end'] * 1000, header['step'] * 1000

    # 1. The questions: each of the set's, once, and no other.
    with open(requests, encoding='utf-8') as f:
        asked = [r for r in map(json.loads, f) if r['set'] == name]
    ranges = [r['asked'].get('query') for r in asked if r['path'].endswith('query_range')]
    checks.hold('questions the recording does not hold', [], [r['asked'] for r in asked if not r['held']])
    # Two metrics of a component may read one query (Kafka's peak and final lag): that is one question.
    questions = sorted(query for _, query in {(m['component'], m['query']) for m in metrics})
    checks.hold('questions asked once each', len(questions), len(ranges), sorted(ranges) == questions)

    # 2. The two payloads: each series point for point what Prometheus answered, by either route.
    live, replayed = load(os.path.join(work, 'live.json')), load(os.path.join(work, 'replayed.json'))
    lost_row = os.environ.get('WIR_SERVER_PLANT') == 'lost-row'
    if lost_row:
        del live['series'][0]
    for route, payload in (('--prometheus-url', live), ('--recording', replayed)):
        # A series is known by its component and its query, so Kafka's total and final lag, one query, are one series.
        by_key = {(s.get('component'), s.get('resolvedQuery')): s for s in payload['series']}
        same = 0
        for m in metrics:
            s = by_key.get((m['component'], m['query']))
            if s is None:
                checks.hold('%s: a series for %s/%s' % (route, m['component'], m['metric']), 'one', 'none')
                continue
            got = sorted([json.dumps(i['labels'], sort_keys=True), points_in(i)] for i in (s or {}).get('instances') or [])
            want = sorted([json.dumps(r['metric'], sort_keys=True), p] for r, p in zip(m['result'], points_of(m['result'])))
            if got == want:
                same += 1
            else:
                checks.hold('%s: the points of %s/%s' % (route, m['component'], m['metric']), 'as Prometheus answered', 'other points')
        checks.hold('%s: series held point for point' % route, len(metrics), same)

    # 3. The report: every number, its verdict and what it stands on.
    json_rows = {a['id']: a for a in load(os.path.join(work, 'report', 'web-insight-report.json'))['serverAsserts']}
    page_rows = {a['id']: a for a in page_data(os.path.join(work, 'report', 'web-insight-report.html'))['serverKpis']}
    asserts = asserts_of(metrics, header)
    if lost_row:
        del json_rows[asserts[0][0]['id']]
    checks.hold('server asserts in the JSON', len(asserts), len(json_rows))
    for a, kind, value, m in asserts:
        key = a['id']
        row, page = json_rows.get(key), page_rows.get(key)
        if row is None or page is None:
            checks.hold(key, 'a row in the JSON and on the page', 'none')
            continue
        instances = [p for p in points_of(m['result']) if p]
        if value is None:
            wanted = 'NO_VALUE' if m['result'] else 'NO_MATCH'
            checks.hold(key + ': no data', ['NOT_JUDGED', wanted, None], [row['status'], row.get('notJudged'), row['actual']])
            continue
        checks.number(key + ': the number on the page', value, page['actual'],
                      note='Prometheus' if kind != 'p95' and kind != 'budget' and not (not kind and m['reduce'].startswith('p')) else 'ranked here')
        checks.number(key + ': the number in the JSON', value, row['actual'], max(1e-9, 1.1e-4 / max(abs(value), 1e-12)))
        checks.hold(key + ': the verdict', 'FAIL' if kind else 'PASS', row['status'])
        if kind:
            continue
        own = m['prometheus']
        figures = coverage(instances, start, end, step_ms)
        checks.hold(key + ': instances', int(own['instances']), row['instances'])
        checks.hold(key + ': points', figures['points'], row['pointsJudged'])
        checks.number(key + ': coverage', round(figures['points'] / figures['expected'], 4), row['coverage'], 1e-4)
        checks.hold(key + ': first and last point', [iso(figures['first']), iso(figures['last'])], [row['firstPointTime'], row['lastPointTime']])
        hole = figures['hole'] and {'from': iso(figures['hole'][0]), 'to': iso(figures['hole'][1])}
        checks.hold(key + ': the longest hole', hole, row['dataGap'])

    # 4. The numbers by hand, where the set carries them.
    for key, (value, why) in header.get('byHand', {}).items():
        metric, kind = key.rsplit(' ', 1)
        page = page_rows.get(metric.replace('/', '--') + '--' + kind)
        checks.number('by hand: ' + key, value, page and page['actual'], note=why)
    for metric, want in header.get('figures', {}).items():
        row = json_rows.get(metric.replace('/', '--'))
        if row is None:
            continue                                        # said above: a row in the JSON and on the page
        gap = want['gap'] and {'from': iso(start + want['gap'][0] * 1000), 'to': iso(start + want['gap'][1] * 1000)}
        checks.hold('by hand: what %s stands on' % metric,
                    [want['instances'], want['points'], round(want['points'] / want['expected'], 4), gap],
                    [row['instances'], row['pointsJudged'], row['coverage'], row['dataGap']])
    return checks.print()


def points_in(instance):
    out = []
    for p in instance.get('points') or []:
        out.append((p[0], p[1]) if isinstance(p, list) else (p.get('ts', p.get('t')), p.get('value', p.get('v'))))
    return out


def main(argv):
    commands = {'record': cmd_record, 'hand-made': cmd_hand_made, 'prepare': cmd_prepare, 'serve': cmd_serve, 'check': cmd_check}
    if len(argv) < 2 or argv[1] not in commands:
        print(__doc__)
        return 2
    return commands[argv[1]](argv[2:]) or 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
