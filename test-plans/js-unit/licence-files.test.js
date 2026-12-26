/**
 * LICENSE, NOTICE and the example bundle's page say what is true, before a release packs them.
 *
 * test-plans/scripts/check-release-package.sh judges the same of a published release (WIR-W90 checks 8, 9 and 18), so
 * a fault it finds is already out. These hold the repository's own files, offline:
 *
 *  - LICENSE is the Apache License 2.0's own file, byte for byte, its sample copyright line included: three words of
 *    its terms had been changed, and it named a holder NOTICE does not (F-614). NOTICE is the one place that names ours;
 *  - NOTICE lists the libraries the shaded JAR bundles, no other, and Thymeleaf at the version the pom asks for: it
 *    named t-digest two months after it left, and five old versions (F-320). The other libraries' versions come with
 *    Thymeleaf's, so only the release check, which opens the JAR, can hold those;
 *  - the standalone zip, which hands out the libraries in its lib/, is given LICENSE, NOTICE and SLF4J's own text, and
 *    NOTICE names each of those libraries (F-320: it held none of the three);
 *  - examples/server-data/README.md links to nothing outside its own folder, which is all its zip holds (F-616).
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const R = require('../scripts/release-package.js');

const ROOT = path.resolve(__dirname, '../..');
const read = rel => fs.readFileSync(path.join(ROOT, rel), 'utf8');

/** sha256 of https://www.apache.org/licenses/LICENSE-2.0.txt, 11358 bytes. */
const APACHE_2_FILE = 'cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30';

const cases = {
    'LICENSE is the Apache License 2.0, byte for byte'() {
        assert.strictEqual(R.sha('sha256', fs.readFileSync(path.join(ROOT, 'LICENSE'))), APACHE_2_FILE,
            'LICENSE is not https://www.apache.org/licenses/LICENSE-2.0.txt: copy that file unchanged, and name the owner in NOTICE');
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

    "the standalone zip gets the licence, the notice and SLF4J's text, and NOTICE names its libraries"() {
        const assembly = read('jmeter-web-insight-report/src/assembly/standalone.xml');
        const packed = [...assembly.matchAll(/<source>\$\{project\.basedir\}\/(.*?)<\/source>\s*<outputDirectory>\/</g)].map(m => m[1]).sort();
        assert.deepStrictEqual(packed, ['../LICENSE', '../NOTICE', 'src/assembly/LICENSE-slf4j']);
        const slf4j = read('jmeter-web-insight-report/src/assembly/LICENSE-slf4j').replace(/\s+/g, ' ');
        for (const words of ['QOS.ch', 'The above copyright notice and this permission notice shall be']) assert.ok(slf4j.includes(words), words);

        const names = { 'com.fasterxml.jackson.core': 'Jackson', 'org.slf4j': 'SLF4J', 'org.apache.commons': 'Commons Math 3' };
        const items = [...read('jmeter-web-insight-report/pom.xml').matchAll(/<artifactItem>\s*<groupId>(.*?)<\/groupId>/g)].map(m => m[1]);
        assert.ok(items.length >= 5, `only ${items.length} libraries of the zip read from the pom - the pattern broke`);
        assert.deepStrictEqual(items.filter(g => !names[g]), [], 'a library in the zip that this check does not know: name it and its licence in NOTICE, then here');
        const zipPart = read('NOTICE').split('The standalone zip')[1].split('----')[0].replace(/\s+/g, ' ');
        for (const name of new Set(items.map(g => names[g]))) assert.ok(zipPart.includes(name + ' ('), `NOTICE does not name ${name} for the zip`);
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
