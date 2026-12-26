/**
 * No committed file links to a page a stranger cannot open (CLAUDE.md, Conventions).
 *
 * The repository is public, and four planning files once linked to private design pages: anyone could read the file and
 * nobody could follow the link. What such a page showed is written in words instead. The two kinds of address that are
 * always private to their owner are looked for: a page, chat or session of claude.ai (its product pages, like
 * claude.ai/code, and what was shared open for everyone), and a repository of this account that is not public. A new public repository is
 * added to PUBLIC_REPOSITORIES.
 *
 * Reads what git tracks, so a scratch folder is not a finding; no DOM, no browser, no network.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.resolve(__dirname, '../..');
const PUBLIC_REPOSITORIES = ['JmeterWebInsightReport', 'JmeterLiveInsightDashboard'];

const PRIVATE = [
    { what: 'a private claude.ai page', re: /claude\.ai\/(?:artifact|chat|project|code\/session)[\w/-]*/gi },
    { what: 'a repository that is not public', re: /github\.com\/aharon890\/([\w.-]+)/gi, allow: (m) => PUBLIC_REPOSITORIES.indexOf(m[1].replace(/\.+$/, '').replace(/\.git$/, '')) !== -1 },
];

/** Every private address in a text, as "line: what". */
function privateLinks(text) {
    const out = [];
    text.split('\n').forEach((line, i) => {
        for (const p of PRIVATE) {
            for (const m of line.matchAll(p.re)) {
                if (!p.allow || !p.allow(m)) out.push((i + 1) + ': ' + p.what);
            }
        }
    });
    return out;
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('no tracked file links to a page a stranger cannot open', () => {
    const files = execFileSync('git', ['ls-files', '-z'], { cwd: ROOT, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 }).split('\0')
        .filter((f) => f && f !== 'test-plans/js-unit/private-links.test.js');
    assert.ok(files.length > 500, 'git ls-files named ' + files.length + ' files: the check read nothing');
    const found = [];
    for (const f of files) {
        const p = path.join(ROOT, f);
        if (!fs.existsSync(p) || !fs.statSync(p).isFile()) continue;
        const bytes = fs.readFileSync(p);
        if (bytes.includes(0)) continue;   // a picture, a jar
        privateLinks(bytes.toString('utf8')).forEach((l) => found.push(f + ':' + l));
    }
    assert.deepStrictEqual(found, [], found.length + ' links a stranger cannot open; say in words what the page showed');
});

test('the check finds each kind, and passes what everyone can open', () => {
    const id = 'x'.repeat(22);
    for (const bad of ['https://claude.ai/artifact/' + id, 'https://claude.ai/code/session_' + id, 'https://claude.ai/chat/' + id,
        'https://github.com/aharon890/some-private-repo/issues/1', 'https://github.com/aharon890/some-private-repo.']) {
        assert.strictEqual(privateLinks('see ' + bad + ' for it').length, 1, bad);
    }
    for (const good of ['https://claude.ai/code', 'https://github.com/aharon890/JmeterWebInsightReport/issues', 'https://github.com/apache/jmeter',
        'https://github.com/aharon890/JmeterWebInsightReport.', 'https://github.com/aharon890/JmeterWebInsightReport.git.']) {
        assert.deepStrictEqual(privateLinks('see ' + good), [], good);
    }
});

let failed = 0;
for (const t of tests) {
    try { t.fn(); console.log('  ok   ' + t.name); } catch (e) {
        failed++;
        console.log('  FAIL ' + t.name + '\n       ' + String(e.message).split('\n').slice(0, 14).join('\n       '));
    }
}
console.log('\n' + (tests.length - failed) + '/' + tests.length + ' passed');
process.exit(failed === 0 ? 0 : 1);
