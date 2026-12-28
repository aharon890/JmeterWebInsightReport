/**
 * The judge of run-config-tests.sh's C52 and C53 (test-plans/scripts/builder-machine.js), held to planted faults: a
 * report built in another language or zone that differs in one digit, one time or one file name must fail there, and
 * the two things two builds may differ by (when, and in which folder) must not. Without this, a comparison that
 * compares nothing would pass on every machine. (M-WIR-COMPATIBILITY-01.)
 *
 * No JMeter, no report: the files are written here.
 */
'use strict';

const assert = require('assert');
const machine = require('../scripts/builder-machine.js');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const PAGE = 'out/web-insight-report.html';
const page = (times, markers, extra = '') => '<p id="reportGeneratedAt" data-generated-at="2026-12-23T22:00:00Z">Generated: 2026</p>'
    + times.map((t) => `<tr><td>${t}.000</td><td>1234.50</td><td><button aria-label="Details of GET /a, ${t}.000"></button></td></tr>`).join('')
    + markers.map((t) => `<span class="timeline-marker-time">${t}</span>`).join('')
    + '<script>var x = "{\\"reportTimeZone\\":\\"UTC\\",\\"reportTimeZoneOffsetMinutes\\":0}"</script>' + extra;
const build = (html, json = '{"generatedAt" : "2026-12-23 22:00:00 UTC", "mean" : 1234.5}', dir = '/a/one') =>
    ({ dir, files: { [PAGE]: html, 'out/web-insight-report.json': json } });
const failures = (checks) => checks.filter((c) => !c.ok).map((c) => c.id);
const wall = machine.expectedTimes('utc');

test('two builds of one run, at another moment and in another folder, are the same', () => {
    const a = build(page(wall.first, wall.markers, '/a/one/out'));
    const b = build(page(wall.first, wall.markers, '/b/two/out').replace('T22:00', 'T23:11').replace('Generated: 2026', 'Generated: 2027'),
        '{"generatedAt" : "2026-12-23 23:11:00 UTC", "mean" : 1234.5}', '/b/two');
    assert.deepStrictEqual(failures(machine.compareBuilds('x', a, b)), []);
});

test('a Windows folder is taken out however it is written: with / or \\, and escaped once for JSON', () => {
    for (const write of [(d) => d.replace(/\\/g, '/'), (d) => d, (d) => d.replace(/\\/g, '\\\\'), (d) => d.replace(/\\/g, '\\/')]) {
        const at = (dir) => build(page(wall.first, wall.markers, write(dir + '\\out')), undefined, dir);
        assert.deepStrictEqual(failures(machine.compareBuilds('x', at('D:\\a\\one'), at('D:\\a\\two'))), [], write('D:\\a\\one'));
    }
});

test('a decimal comma, another alphabet\'s digit and a thousands separator each fail, naming the place', () => {
    const a = build(page(wall.first, wall.markers));
    for (const wrong of ['1234,50', '\u0661\u0662\u0663\u0664.50', '1\u202f234.50', '1,234.50']) {
        const checks = machine.compareBuilds('x', a, build(page(wall.first, wall.markers).replace('1234.50', wrong)));
        assert.deepStrictEqual(failures(checks), ['x ' + PAGE], wrong);
        assert.match(checks.find((c) => !c.ok).actual, /^at character \d+: /);
    }
    assert.deepStrictEqual(failures(machine.compareBuilds('x', a, build(page(wall.first, wall.markers), '{"generatedAt" : "x", "mean" : 1234,5}'))),
        ['x out/web-insight-report.json']);
});

test('a file that is missing, or that only one build wrote, fails; so does a build with no file at all', () => {
    const a = build(page(wall.first, wall.markers));
    const less = build(page(wall.first, wall.markers));
    delete less.files['out/web-insight-report.json'];
    assert.deepStrictEqual(failures(machine.compareBuilds('x', a, less)), ['x files']);
    assert.deepStrictEqual(failures(machine.compareBuilds('x', { dir: '/a', files: {} }, { dir: '/b', files: {} })), ['x files']);
});

test('a zone moves the times and nothing else', () => {
    const utc = build(page(wall.first, wall.markers));
    const ny = machine.expectedTimes('newyork');
    const other = page(ny.first, ny.markers).replace('\\"UTC\\"', '\\"America\\/New_York\\"').replace('Minutes\\":0', 'Minutes\\":-300');
    assert.deepStrictEqual(failures(machine.compareBuilds('x', utc, build(other), machine.withoutTimes)), []);
    assert.deepStrictEqual(failures(machine.zoneTimes('x', other, ny)), []);
    // a number that moved with the zone is seen
    assert.deepStrictEqual(failures(machine.compareBuilds('x', utc, build(other.replace('1234.50', '1234.51')), machine.withoutTimes)), ['x ' + PAGE]);
    // times left in UTC are seen, in both places
    assert.deepStrictEqual(failures(machine.zoneTimes('x', utc.files[PAGE], ny)), ['x Errors tab times', 'x marker times']);
    // so is a button that names another time than its row
    const button = ', ' + ny.first[0] + '.000"';
    assert.deepStrictEqual(failures(machine.zoneTimes('x', other.replace(button, ', ' + wall.first[0] + '.000"'), ny)), ["x each error's button names its row's time"]);
});

test('after a clock change, times that keep the offset of the run\'s start fail', () => {
    const back = machine.expectedTimes('clocks-back');
    assert.deepStrictEqual(back.first, ['01:58:00', '01:59:59', '01:00:00', '01:00:01', '01:01:59']);
    assert.deepStrictEqual(failures(machine.zoneTimes('x', page(back.first, back.markers), back)), []);
    const kept = ['01:58:00', '01:59:59', '02:00:00', '02:00:01', '02:01:59'];
    assert.deepStrictEqual(failures(machine.zoneTimes('x', page(kept, ['01:58:00', '01:59:59', '02:00:00']), back)), ['x Errors tab times', 'x marker times']);
});

test('${timestamp} in another alphabet or another calendar\'s year fails', () => {
    assert.ok(machine.stampedName('x', 'stamped-20261223_221324.html', '2026').ok);
    for (const wrong of ['stamped-25691223_221324.html', 'stamped-\u0662\u0660\u0662\u0666\u0661\u0662\u0662\u0663_\u0662\u0662\u0661\u0663\u0662\u0664.html', undefined]) {
        assert.ok(!machine.stampedName('x', wrong, '2026').ok, String(wrong));
    }
});

test('the known Turkish badge is put aside, only itself, and fails the day it is gone', () => {
    const turkish = build(page(wall.first, wall.markers, '<span class="assert-badge-mini assert-badge-fa\u0131l">FAIL</span>'));
    const english = build(page(wall.first, wall.markers, '<span class="assert-badge-mini assert-badge-fail">FAIL</span>'));
    turkish.id = 'turkish-jmeter';
    const known = machine.knownDifference('turkish', turkish);
    assert.strictEqual(known.length, 1);
    assert.ok(known[0].ok && /^C-\d{4}$/.test(known[0].known));
    assert.deepStrictEqual(failures(machine.compareBuilds('x', english, turkish)), []);
    assert.deepStrictEqual(failures(machine.knownDifference('turkish', turkish)), ['turkish-jmeter the FAIL badge has its class']);
    // a page that only names the class, in its styles and scripts, has no badge to judge; one with a badge between them has
    const names = '<style>.assert-badge-fail { }</style>', script = '<script>x = "assert-badge-" + y</script>';
    const none = Object.assign(build(names + '<p>no rule</p>' + script + '<script>'), { id: 'turkish-jmeter' });
    assert.deepStrictEqual(machine.knownDifference('turkish', none), []);
    const between = Object.assign(build(names + '<b class="assert-badge-fa\u0131l"></b>' + script), { id: 'turkish-jmeter' });
    assert.deepStrictEqual(machine.knownDifference('turkish', between).map((c) => [c.known, c.ok]), [['C-9010', true]]);
    assert.deepStrictEqual(machine.knownDifference('german', turkish), []);
});

let failed = 0;
for (const t of tests) {
  try {
    t.fn();
    console.log('  ok   ' + t.name);
  } catch (e) {
    failed++;
    console.log('  FAIL ' + t.name);
    console.log('       ' + (e && e.message ? e.message.split('\n')[0] : e));
  }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
