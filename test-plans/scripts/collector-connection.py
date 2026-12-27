#!/usr/bin/env python3
"""How wir-collect reaches a Prometheus: TLS, a proxy, a redirect and the token's edges (M-WIR-ROBUSTNESS-04,
run-config-tests.sh C55, check family W32). run-error-tests.sh N28-N32 hold the ordinary token cases.

    collector-connection.py <work dir> <the plugin jar in lib/ext> [<port from> <port to>]

Starts its stand-ins on 127.0.0.1, runs `java -jar <the jar>` once a case against them, and holds each run to its case:
the exit code, whether the series came back, what the console says, which stand-in was asked, and that the token is on
no line and in no file. The certificates (keytool, openssl) and the token are made by the run and deleted by it.

The expected values are not WIR's: RFC 9110 and RFC 9525 (a certificate of an unknown issuer, of another host or out of
its dates is refused), RFC 9110 9.3.6 (CONNECT carries nothing meant for the origin), the Fetch standard and curl (an
Authorization header is not sent on to another origin), Java's networking properties (http.proxyHost, and no
HTTP_PROXY variable).

WIR_CONNECTION_PLANT=<fault> shows the checks red: accepted (the refused certificates are good ones), no-proxy (the proxy
options are left out), token-shown (the token is written to each console), followed (what may not be followed is answered),
leaks (the token is read at the other host, on each CONNECT and in each payload, and the proxy variables' proxy is asked),
stopped (each run is read as one that ended with exit 1 and no payload).
"""
import http.client
import http.server
import json
import os
import re
import secrets
import select
import shutil
import socket
import ssl
import subprocess
import sys
import threading
from concurrent.futures import ThreadPoolExecutor

START = 1700000040          # a whole minute; the run is START .. START + 60, five points at 15 s
QUERIES = ['up', 'process_open_fds']
HOST = 'prometheus.test'    # a name nothing resolves but the proxy
PLANT = os.environ.get('WIR_CONNECTION_PLANT', '')
TOKEN = secrets.token_urlsafe(24)
VARIABLE = 'WIR_TEST_PROMETHEUS_TOKEN'
# Never with what was given: it may be the token itself (F-831)
NOT_SET = 'the environment variable that --prometheus-token-env names is not set'
GO_ANSWER = b'HTTP/1.0 400 Bad Request\r\n\r\nClient sent an HTTP request to an HTTPS server.\n'   # Go's net/http, so Prometheus'


# ---- the stand-ins ---------------------------------------------------------------------------------------------------

LOG, LOCK = [], threading.Lock()


def note(server, case, what, headers):
    leaked = PLANT == 'leaks' and (server == 'other' or what.startswith('CONNECT'))
    with LOCK:
        LOG.append({'server': server, 'case': case, 'what': what, 'token': leaked or headers.get('Authorization') == 'Bearer ' + TOKEN,
                    'authorization': leaked or 'Authorization' in headers, 'host': headers.get('Host')})


class Quiet(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, *a):
        pass

    def answer(self, code, body, headers=()):
        data = body if isinstance(body, bytes) else json.dumps(body).encode('utf-8')
        self.send_response(code)
        for k, v in headers:
            self.send_header(k, v.replace('\r', '').replace('\n', ''))     # a redirect repeats the path it was asked for
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)


class Prometheus(Quiet):
    """/<case>/api/v1/...: two series for any case, but where the case's name asks for something else."""

    def do_GET(self):
        path, _, query = self.path.partition('?')
        case, rest = path.lstrip('/').split('/', 1)
        name = self.server.name
        note(name, case, rest.rsplit('/', 1)[-1], self.headers)
        ports = self.server.ports
        away = {('redirect-other-host', 'plain'): 'http://localhost:%d' % ports['other'],
                ('redirect-same-host', 'plain'): 'http://127.0.0.1:%d/moved' % ports['plain'],
                ('redirect-to-https', 'plain'): 'https://localhost:%d' % ports['tls'],
                ('redirect-to-http', 'tls'): 'http://127.0.0.1:%d' % ports['plain']}.get((case, name))
        if PLANT == 'followed' and case == 'redirect-to-http':
            away = None
        if away:
            return self.answer(302, b'', [('Location', away + self.path)])
        if case == 'token-refused-for-one' and 'process_open_fds' in query:
            return self.answer(401, b'Unauthorized\n')
        if rest.endswith('/targets'):
            return self.answer(200, {'status': 'success', 'data': {'activeTargets': [
                {'labels': {'job': 'app'}, 'health': 'up', 'scrapeInterval': '15s'}]}})
        self.answer(200, {'status': 'success', 'data': {'resultType': 'matrix', 'result': [
            {'metric': {'instance': 'app:9090'}, 'values': [[START + t, str(1 + t / 15)] for t in range(0, 61, 15)]}]}})


class Proxy(Quiet):
    def refused(self, what):
        note(self.server.name, 'any', what, self.headers)
        if self.server.name == 'proxy-asks':
            self.answer(407, b'', [('Proxy-Authenticate', 'Basic realm="proxy"'), ('Connection', 'close')])
            return True
        return False

    def do_GET(self):
        if self.refused('GET ' + self.path.split('?')[0]):
            return
        onward = http.client.HTTPConnection('127.0.0.1', self.server.ports['plain'], timeout=20)
        onward.request('GET', re.sub(r'^http://[^/]+', '', self.path), headers=dict(self.headers.items()))
        r = onward.getresponse()
        self.answer(r.status, r.read())
        onward.close()

    def do_CONNECT(self):
        if self.refused('CONNECT ' + self.path):
            return
        onward = socket.create_connection(('127.0.0.1', self.server.ports['tls']), timeout=20)
        self.wfile.write(b'HTTP/1.1 200 Connection established\r\n\r\n')
        pair = [self.connection, onward]
        while True:
            ready, _, _ = select.select(pair, [], [], 20)
            if not ready:
                break
            data = ready[0].recv(65536)
            if not data:
                break
            pair[1 - pair.index(ready[0])].sendall(data)
        onward.close()
        self.close_connection = True


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True
    tls = None

    def finish_request(self, request, client_address):
        if self.tls is None:
            return super().finish_request(request, client_address)
        if request.recv(1, socket.MSG_PEEK) != b'\x16':     # not a TLS greeting
            request.recv(65536)
            request.sendall(GO_ANSWER)
            return
        note(self.name, 'any', 'greeting', {})
        with self.tls.wrap_socket(request, server_side=True) as secure:
            super().finish_request(secure, client_address)

    def handle_error(self, request, client_address):
        if not isinstance(sys.exc_info()[1], OSError):      # a client that hung up, or refused the certificate
            super().handle_error(request, client_address)


def start(name, handler, ports, span, certificate=None):
    for port in range(span[0], span[1] + 1):
        if port in ports.values():
            continue
        try:
            server = Server(('127.0.0.1', port), handler)
            break
        except OSError:
            continue
    else:
        raise SystemExit('no free port from %d to %d' % span)
    server.name, server.ports = name, ports
    if certificate:
        server.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        server.tls.load_cert_chain(*certificate)
    ports[name] = port
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


# ---- the certificates ------------------------------------------------------------------------------------------------

def certificates(folder):
    """An authority of the test's own, three certificates it signed over one key, and a trust store that holds it."""
    os.makedirs(folder)
    password = secrets.token_hex(12)
    env = dict(os.environ, STOREPASS=password)

    def run(*command):
        r = subprocess.run(command, cwd=folder, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                           stderr=subprocess.STDOUT, timeout=60)
        if r.returncode:
            raise SystemExit('%s failed: %s' % (' '.join(command[:2]), r.stdout.decode('utf-8', 'replace')[-400:]))

    def keytool(*args):
        run('keytool', *args, '-storetype', 'PKCS12', '-storepass:env', 'STOREPASS')

    key = ('-keyalg', 'RSA', '-keysize', '2048')
    keytool('-genkeypair', '-alias', 'ca', *key, '-dname', 'CN=wir-test-authority', '-ext', 'bc:critical=ca:true',
            '-validity', '3', '-keystore', 'ca.p12')
    keytool('-exportcert', '-rfc', '-alias', 'ca', '-keystore', 'ca.p12', '-file', 'ca.pem')
    keytool('-importcert', '-noprompt', '-alias', 'ca', '-file', 'ca.pem', '-keystore', 'trust.p12')
    keytool('-genkeypair', '-alias', 'server', *key, '-dname', 'CN=wir-test-server', '-validity', '3', '-keystore', 'server.p12')
    keytool('-certreq', '-alias', 'server', '-keystore', 'server.p12', '-file', 'server.csr')
    run('openssl', 'pkcs12', '-in', 'server.p12', '-nocerts', '-nodes', '-passin', 'env:STOREPASS', '-out', 'server.key')
    ours = 'san=dns:localhost,dns:%s,ip:127.0.0.1' % HOST
    out = {}
    for name, san, dates in (('tls', ours, ('-validity', '3')), ('other-name', 'san=dns:other.test', ('-validity', '3')),
                             ('expired', ours, ('-startdate', '-10d', '-validity', '5'))):
        if PLANT == 'accepted':
            san, dates = ours, ('-validity', '3')
        keytool('-gencert', '-rfc', '-alias', 'ca', '-keystore', 'ca.p12', '-infile', 'server.csr', '-outfile', name + '.pem',
                '-ext', san, *dates)
        out[name] = (os.path.join(folder, name + '.pem'), os.path.join(folder, 'server.key'))
    return out, password


# ---- the cases -------------------------------------------------------------------------------------------------------

def cases(ports, trust, password):
    """name, url, options, then what must hold: the series that came back, words of the console, the stand-ins asked."""
    trusted = ['-Djavax.net.ssl.trustStore=' + trust, '-Djavax.net.ssl.trustStorePassword=' + password,
               '-Djavax.net.ssl.trustStoreType=PKCS12']

    def proxy(scheme, name):
        port = ports.get(name, name)
        return [] if PLANT == 'no-proxy' else ['-D%s.proxyHost=127.0.0.1' % scheme, '-D%s.proxyPort=%d' % (scheme, port)]

    def at(scheme, host, server, case):
        return '%s://%s%s/%s/api/v1' % (scheme, host, ':%d' % ports[server] if server else '', case)

    with socket.socket() as s:                              # a port nobody listens on
        s.bind(('127.0.0.1', 0))
        nobody = s.getsockname()[1]
    all_, none = QUERIES, []
    return [
        dict(name='plain-http', url=at('http', '127.0.0.1', 'plain', 'plain-http'), series=all_, asked={'plain': 3}),
        dict(name='unknown-issuer', url=at('https', 'localhost', 'tls', 'unknown-issuer'),
             java=trusted if PLANT == 'accepted' else [], series=none,
             says=r'unable to find valid certification path', asked={'tls': 0}),
        dict(name='trust-store', url=at('https', 'localhost', 'tls', 'trust-store'), java=trusted, series=all_, asked={'tls': 3}),
        dict(name='trust-store-by-variable', url=at('https', 'localhost', 'tls', 'trust-store-by-variable'), series=all_,
             env={'JAVA_TOOL_OPTIONS': ' '.join('"%s"' % t for t in trusted)}, asked={'tls': 3}),
        dict(name='other-host-name', url=at('https', 'localhost', 'other-name', 'other-host-name'), java=trusted, series=none,
             says=r'name matching localhost', asked={'other-name': 0}),
        dict(name='expired', url=at('https', 'localhost', 'expired', 'expired'), java=trusted, series=none,
             says=r'certificate_expired|validity check failed', asked={'expired': 0}),
        dict(name='https-to-http-port', url=at('https', '127.0.0.1', 'plain', 'https-to-http-port'), java=trusted, series=none,
             says=r'plaintext connection', asked={'plain': 0}),
        dict(name='http-to-https-port', url=at('http', '127.0.0.1', 'tls', 'http-to-https-port'), series=none,
             says=r'HTTP 400.*HTTP request to an HTTPS server', asked={'tls': 0}),
        dict(name='proxy', url=at('http', HOST, None, 'proxy'), java=proxy('http', 'proxy'), token=TOKEN, series=all_,
             asked={'plain': 3}, by_token={'plain': 3}, through='GET http://%s/proxy/' % HOST),
        dict(name='proxy-tunnel', url=at('https', HOST, None, 'proxy-tunnel'), java=trusted + proxy('https', 'tunnel'),
             token=TOKEN, series=all_, asked={'tls': 3}, by_token={'tls': 3}, through='CONNECT %s:443' % HOST),
        dict(name='proxy-asks-a-password', url=at('http', HOST, None, 'proxy-asks-a-password'), java=proxy('http', 'proxy-asks'),
             series=none, says=r'HTTP 407', asked={'plain': 0}),
        dict(name='proxy-not-there', url=at('http', HOST, None, 'proxy-not-there'), java=proxy('http', nobody), series=none,
             says=r'could not connect', asked={'plain': 0}),
        dict(name='proxy-variables', url=at('http', '127.0.0.1', 'plain', 'proxy-variables'), series=all_, asked={'plain': 3},
             java=proxy('http', 'proxy-unasked') + ['-Dhttp.nonProxyHosts='] if PLANT == 'leaks' else [],
             env={v: 'http://127.0.0.1:%d' % ports['proxy-unasked'] for v in ('HTTP_PROXY', 'http_proxy', 'HTTPS_PROXY', 'ALL_PROXY')}),
        dict(name='token-not-set', url=at('http', '127.0.0.1', 'plain', 'token-not-set'), token=None, series=none,
             says=NOT_SET, never=VARIABLE, asked={'plain': 0}),
        dict(name='token-empty', url=at('http', '127.0.0.1', 'plain', 'token-empty'), token='', series=none,
             says=NOT_SET, never=VARIABLE, asked={'plain': 0}),
        dict(name='token-refused-for-one', url=at('http', '127.0.0.1', 'plain', 'token-refused-for-one'), token=TOKEN,
             series=['up'], says=r'HTTP 401.*--prometheus-token-env', asked={'plain': 3}, by_token={'plain': 3}),
        dict(name='redirect-same-host', url=at('http', '127.0.0.1', 'plain', 'redirect-same-host'), token=TOKEN, series=all_,
             asked={'plain': 3}),
        dict(name='redirect-other-host', url=at('http', '127.0.0.1', 'plain', 'redirect-other-host'), token=TOKEN,
             asked={'plain': 3}, by_token={'other': 0}),
        dict(name='redirect-to-https', url=at('http', '127.0.0.1', 'plain', 'redirect-to-https'), java=trusted, series=all_,
             asked={'tls': 3}),
        dict(name='redirect-to-http', url=at('https', 'localhost', 'tls', 'redirect-to-http'), java=trusted, token=TOKEN,
             series=none, says=r'HTTP 302', asked={'tls': 3, 'plain': 0}),
    ]


def run_case(case, work, jar):
    folder = os.path.join(work, case['name'])
    os.makedirs(folder)
    payload = os.path.join(folder, 'payload.json')
    command = ['java'] + case.get('java', []) + [
        '-jar', jar, '--jtl', os.path.join(work, 'run.jtl'), '--annotations', os.path.join(work, 'annotations.json'),
        '--out', payload, '--no-wait', '--prometheus-url', case['url']]
    env = {k: v for k, v in os.environ.items() if k.upper() not in
           ('HTTP_PROXY', 'HTTPS_PROXY', 'ALL_PROXY', 'NO_PROXY', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', VARIABLE)}
    env.update(case.get('env', {}))
    if 'token' in case:
        command += ['--prometheus-token-env', VARIABLE]
        if case['token'] is not None:
            env[VARIABLE] = case['token']
    r = subprocess.run(command, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=120)
    console = r.stdout.decode('utf-8', 'replace')
    if PLANT == 'token-shown':
        console += TOKEN
    with open(os.path.join(folder, 'console.txt'), 'w', encoding='utf-8') as f:
        f.write(console.replace(TOKEN, '<THE TOKEN>'))
    body = ''
    if os.path.isfile(payload):
        with open(payload, encoding='utf-8') as f:
            body = f.read()
        if TOKEN in body:
            os.remove(payload)
    if PLANT == 'leaks':
        body = body.replace('{', '{"planted": "%s", ' % TOKEN, 1)
    return (1, console, '') if PLANT == 'stopped' else (r.returncode, console, body)


def judge(case, result, rows):
    code, console, body = result
    name = case['name']

    def hold(what, expected, actual, ok=None):
        rows.append(('PASS' if (expected == actual if ok is None else ok) else 'FAIL', name + ': ' + what, expected, actual))

    # Without the URLs: they hold the case's name, which says the words by itself
    said = [re.sub(r'https?://[^\s)]+', '<url>', line) for line in console.splitlines() if line.strip()]
    hold('exit code', 0, code)
    hold('the payload written', True, bool(body))
    hold('no Java stack trace on the console', 0, sum(1 for line in said if re.match(r'\s+at [\w.$/]+\(', line)))
    if 'series' in case and body:
        came = sorted(s['resolvedQuery'] for s in json.loads(body)['series'] if s['status'] == 'OK'
                      and [p[1] for p in s['instances'][0]['points']] == [1, 2, 3, 4, 5])
        hold('the series that came back', sorted(case['series']), came)
    if 'says' in case:
        hold('a line that says /%s/' % case['says'], True, any(re.search(case['says'], line) for line in said))
    if 'never' in case:
        hold('lines that repeat what was given', 0, sum(1 for line in said if case['never'] in line))
    mine = [r for r in LOG if r['case'] == name]
    for server, times in case.get('asked', {}).items():
        hold('requests the %s stand-in answered' % server, times, sum(1 for r in mine if r['server'] == server))
    for server, times in case.get('by_token', {}).items():
        hold('requests with the token at the %s stand-in' % server, times, sum(1 for r in mine if r['server'] == server and r['token']))
    if 'through' in case:
        asked = [r for r in LOG if r['server'] in ('proxy', 'tunnel') and r['what'].startswith(case['through'])]
        hold('asked through the proxy', True, bool(asked))
        if case['through'].startswith('CONNECT'):
            hold('CONNECT without the Authorization header', 0, sum(1 for r in asked if r['authorization']))
    if name == 'proxy-variables':
        hold('requests at the proxy the variables name', 0, sum(1 for r in LOG if r['server'] == 'proxy-unasked'))
    if case.get('token'):
        hold('the token on the console', False, TOKEN in console)
        hold('the token in the payload', False, TOKEN in body)


def main(argv):
    if len(argv) not in (3, 5):
        print(__doc__)
        return 2
    work, jar = os.path.abspath(argv[1]), os.path.abspath(argv[2])
    span = (int(argv[3]), int(argv[4])) if len(argv) == 5 else (48300, 48399)
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work)
    ms = START * 1000
    with open(os.path.join(work, 'run.jtl'), 'w', encoding='utf-8', newline='\n') as f:
        f.write('timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,bytes,'
                'sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect\n')
        for t in (0, 30000, 59900):
            f.write('%d,100,GET /,200,OK,Thread-1,text,true,,512,64,1,1,null,50,0,10\n' % (ms + t))
    with open(os.path.join(work, 'annotations.json'), 'w', encoding='utf-8', newline='\n') as f:
        json.dump({'serverMetrics': {'components': {'app': {'type': 'custom'}}, 'asserts': [
            {'id': 'a%d' % i, 'component': 'app', 'query': q, 'reduce': {'kind': 'max'}, 'fail': {'gt': 100}}
            for i, q in enumerate(QUERIES)]}}, f)
    folder = os.path.join(work, 'certificates')
    try:
        pems, password = certificates(folder)
        ports = {}
        for name, handler in (('plain', Prometheus), ('other', Prometheus), ('tls', Prometheus), ('other-name', Prometheus),
                              ('expired', Prometheus), ('proxy', Proxy), ('tunnel', Proxy), ('proxy-asks', Proxy),
                              ('proxy-unasked', Proxy)):
            start(name, handler, ports, span, pems.get(name))
        table = cases(ports, os.path.join(folder, 'trust.p12'), password)
        with ThreadPoolExecutor(int(os.environ.get('WIR_JOBS', '4'))) as pool:
            results = list(pool.map(lambda c: run_case(c, work, jar), table))
    finally:
        shutil.rmtree(folder, ignore_errors=True)       # the private keys
    rows = []
    for case, result in zip(table, results):
        judge(case, result, rows)
    with open(os.path.join(work, 'requests.jsonl'), 'w', encoding='utf-8', newline='\n') as f:
        f.writelines(json.dumps(r) + '\n' for r in LOG)
    for status, what, expected, actual in rows:
        print('\t'.join(['connection', status, what, 'expected ' + str(expected), 'actual ' + str(actual)]))
    failed = sum(1 for r in rows if r[0] == 'FAIL')
    print('connection: %d cases, %d checks, %d pass, %d fail' % (len(table), len(rows), len(rows) - failed, failed))
    return 1 if failed else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
