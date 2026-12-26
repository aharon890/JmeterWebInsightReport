/**
 * LICENSE, NOTICE and the example bundle's page say what is true, before a release packs them.
 *
 * test-plans/scripts/check-release-package.sh judges the same of a published release (WIR-W90 checks 8, 9 and 18), so
 * a fault it finds is already out. These hold the repository's own files, offline:
 *
 *  - LICENSE's terms are the Apache License 2.0's, word for word: three words of them had been changed (F-614);
 *  - NOTICE lists the libraries the shaded JAR bundles, no other, and Thymeleaf at the version the pom asks for: it
 *    named t-digest two months after it left, and five old versions (F-320). The other libraries' versions come with
 *    Thymeleaf's, so only the release check, which opens the JAR, can hold those;
 *  - examples/server-data/README.md links to nothing outside its own folder, which is all its zip holds (F-616).
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const R = require('../scripts/release-package.js');

const ROOT = path.resolve(__dirname, '../..');
const read = rel => fs.readFileSync(path.join(ROOT, rel), 'utf8');

/** sha256 of the words of https://www.apache.org/licenses/LICENSE-2.0.txt up to the end of its terms, one space between. */
const APACHE_2_TERMS = '09ae9bf1886f530f7338889ef805f37b288ec6adedd1e1e32058921acf05a782';

const cases = {
    "LICENSE's terms are the Apache License 2.0's, word for word"() {
        const terms = R.licenceTerms(read('LICENSE'));
        assert.ok(terms && terms.length > 1000, 'LICENSE no longer holds the terms up to their end');
        assert.strictEqual(R.sha('sha256', Buffer.from(terms.join(' '))), APACHE_2_TERMS,
            'the terms are not those of https://www.apache.org/licenses/LICENSE-2.0.txt: copy that file, not a retyped one');
    },

    'NOTICE lists what the shaded JAR bundles, and Thymeleaf at the pom\'s version'() {
        const pom = read('jmeter-web-insight-report/pom.xml');
        const shaded = [...pom.matchAll(/<include>([\w.]+):\*<\/include>/g)].map(m => m[1].split('.').pop()).sort();
        assert.ok(shaded.length >= 5, `only ${shaded.length} shaded libraries read from the pom - the pattern broke`);
        const table = R.noticeTable(read('NOTICE'));
        assert.deepStrictEqual([...table.keys()].sort(), ['echarts', ...shaded].sort());
        const thymeleaf = read('pom.xml').match(/<thymeleaf\.version>([\d.]+)/)[1].replace(/\.$/, '');
        assert.strictEqual(table.get('thymeleaf'), thymeleaf, "NOTICE's Thymeleaf is not the pom's: bring its whole table up to date");
    },

    "the example bundle's page links to nothing outside its folder"() {
        const dir = path.join(ROOT, 'examples/server-data');
        const names = [...R.tree(dir).keys()].map(n => 'server-data/' + n);
        assert.ok(names.includes('server-data/README.md'), 'the bundle no longer has a README.md');
        assert.deepStrictEqual(R.brokenLinks('server-data/README.md', read('examples/server-data/README.md'), names).broken, []);
    },
};

let failed = 0;
for (const [name, run] of Object.entries(cases)) {
    try { run(); console.log('  ok   ' + name); }
    catch (e) { failed++; console.error('  FAIL ' + name + '\n       ' + e.message.replace(/\n/g, '\n       ')); }
}
console.log(`\n${Object.keys(cases).length - failed}/${Object.keys(cases).length} passed`);
process.exit(failed ? 1 : 0);
