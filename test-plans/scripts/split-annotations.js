/**
 * An annotations file split in two, as a run that reads its server asserts from a file of their own is given them
 * (spec 005, webinsight.report.serverasserts):
 *
 *   node split-annotations.js <annotations.json> <client.json> <server.json>
 *
 * <client.json> is the file without its serverMetrics block, every other key as it was. <server.json> holds a
 * _comment of its own, which a Download from the Server tab must write back (spec 005, 1b), and the block.
 * run-all-tests.sh (E26's two-file page) and run-config-tests.sh (C46, the round trip) are the callers.
 */
'use strict';

const fs = require('fs');

const [src, clientOut, serverOut] = process.argv.slice(2);
if (!src || !clientOut || !serverOut) {
    console.error('usage: node split-annotations.js <annotations.json> <client.json> <server.json>');
    process.exit(2);
}
const doc = JSON.parse(fs.readFileSync(src, 'utf8'));
if (!doc.serverMetrics) {
    console.error(src + ' has no serverMetrics block to split off');
    process.exit(1);
}
const server = {
    _comment: 'The server asserts of ' + require('path').basename(src) + ', in a file of their own.',
    serverMetrics: doc.serverMetrics
};
delete doc.serverMetrics;
fs.writeFileSync(clientOut, JSON.stringify(doc, null, 2) + '\n');
fs.writeFileSync(serverOut, JSON.stringify(server, null, 2) + '\n');
console.log('split ' + src + ' into ' + clientOut + ' and ' + serverOut);
