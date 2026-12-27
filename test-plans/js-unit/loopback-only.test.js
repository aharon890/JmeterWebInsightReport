/**
 * No test plan opens a port to the network (F-420).
 *
 * JMeter's HttpMirrorServer always listens on every interface: it opens `new ServerSocket(port)` and has no setting for
 * an address (JMeter 5.6.3, HttpMirrorServer.java line 143). E36's plan started one, so for the length of every push
 * gate anyone on the same network could reach it, while its log line said 127.0.0.1. The plan opens the socket itself
 * now, on the loopback address, and gives each connection to JMeter's own HttpMirrorThread. This reads every plan, so
 * the class cannot come back, nor a server socket or an address to listen on that names no loopback address (the JDK's
 * HttpServer and the channels take one, an InetSocketAddress), nor a plan's own words that say the opposite of what it
 * does: E36's comment still said "every interface" after its mirror had stopped listening there. A library's server class
 * that takes a bare port number (Apache HttpCore's ServerBootstrap is one) it does not see.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');

const PLANS = path.join(__dirname, '..');
const tests = [];
const test = (name, fn) => tests.push({ name, fn });

/** What a plan's text opens to every interface: one sentence a place. */
function openToTheNetwork(text) {
    const found = [];
    if (/new\s+[\w.]*HttpMirrorServer\s*\(|HttpMirrorControl/.test(text)) found.push("JMeter's HttpMirrorServer, which listens on every interface");
    for (const m of text.matchAll(/new\s+(?:java\.net\.)?(ServerSocket|InetSocketAddress)\s*\(([^;\n]*)/g)) {
        if (!/getByName\('127\.0\.0\.1'\)|getLoopbackAddress\(\)|^\s*'127\.0\.0\.1'/.test(m[2])) found.push(`a ${m[1]} that names no loopback address: ${m[0]}`);
    }
    return found;
}

test('no test plan opens a port to the network', () => {
    const plans = fs.readdirSync(PLANS).filter((f) => f.endsWith('.jmx'));
    assert.ok(plans.length > 20, plans.length + ' plans read');
    const bad = plans.flatMap((f) => openToTheNetwork(fs.readFileSync(path.join(PLANS, f), 'utf8')).map((s) => f + ': ' + s));
    assert.deepStrictEqual(bad, []);
});

test('no plan says in its comment that it listens on every interface', () => {
    const plans = fs.readdirSync(PLANS).filter((f) => f.endsWith('.jmx'));
    const comment = (f) => (fs.readFileSync(path.join(PLANS, f), 'utf8').match(/<stringProp name="TestPlan\.comments">([^<]*)</) || [])[1] || '';
    assert.ok(/mirror/i.test(comment('http-mirror-test.jmx')), 'the comment of http-mirror-test.jmx was not read');
    assert.deepStrictEqual(plans.filter((f) => /every interface|all interfaces|0\.0\.0\.0/i.test(comment(f))), []);
});

test('the rule sees each way to do it, and passes the loopback address', () => {
    for (const wrong of ['def s = new org.apache.jmeter.protocol.http.control.HttpMirrorServer(port)', '<HttpMirrorControl guiclass="HttpMirrorControlGui">',
        'def s = new ServerSocket(0)', 'new java.net.ServerSocket(port, 50)', "new java.net.ServerSocket(p, 50, java.net.InetAddress.getByName('0.0.0.0'))",
        'com.sun.net.httpserver.HttpServer.create(new InetSocketAddress(port), 0)', 'ServerSocketChannel.open().bind(new java.net.InetSocketAddress(0))',
        "HttpServer.create(new InetSocketAddress('0.0.0.0', p), 0)"]) {
        assert.strictEqual(openToTheNetwork(wrong).length, 1, wrong);
    }
    for (const right of ["new java.net.ServerSocket(p, 50, java.net.InetAddress.getByName('127.0.0.1'))",
        "HttpServer.create(new java.net.InetSocketAddress(java.net.InetAddress.getByName('127.0.0.1'), p), 0)", "new InetSocketAddress('127.0.0.1', p)"]) {
        assert.deepStrictEqual(openToTheNetwork(right), [], right);
    }
});

let failed = 0;
for (const t of tests) {
  try {
    t.fn();
    console.log('  ok   ' + t.name);
  } catch (e) {
    failed++;
    console.log('  FAIL ' + t.name);
    console.log('       ' + (e && e.message ? e.message.slice(0, 400) : e));
  }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
