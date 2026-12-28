/**
 * A name too long for its place is cut between two characters, never through one (F-309): the charts' legends, the names under
 * the bars, the heatmap's box and What Changed. Half an emoji showed as a broken box, and Save as SVG failed on the chart that
 * drew it.
 */
'use strict';

const assert = require('assert');
const { chartPage, runOf, run } = require('./chart-page');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

const page = chartPage(runOf(0, 2, {}));
/** A name with one character `odd` whose second part is the first one past a cut at `cut`. */
const across = (odd, cut) => 'x'.repeat(cut - 1) + odd + 'y'.repeat(40);
const ODD = {
    'an emoji': '\u{1F680}', 'a flag': '\u{1F1EE}\u{1F1F1}', 'a joined emoji': '\u{1F469}\u200D\u{1F4BB}',
    'an accented letter in two parts': 'e\u0301', 'a rare Chinese character': '\u{20BB7}'
};

for (const what of Object.keys(ODD)) {
    test('F-309: ' + what + ' at the cut is left out whole, in a legend and under a bar', () => {
        assert.strictEqual(page.truncateLegendName(across(ODD[what], 27)), 'x'.repeat(26) + '...');
        assert.strictEqual(page.slantedName(across(ODD[what], 22)), 'x'.repeat(21) + '...');
    });
}

test('F-309: one that ends at the cut stays', () => {
    assert.strictEqual(page.truncateLegendName('x'.repeat(25) + '\u{1F680}' + 'y'.repeat(40)), 'x'.repeat(25) + '\u{1F680}...');
});

test('plain names are cut where they were, and short ones not at all', () => {
    assert.strictEqual(page.truncateLegendName('a'.repeat(31)), 'a'.repeat(27) + '...');
    assert.strictEqual(page.truncateLegendName('a'.repeat(30)), 'a'.repeat(30));
    assert.strictEqual(page.slantedName('\u4F60'.repeat(26)), '\u4F60'.repeat(22) + '...');
});

test('F-309: the same in the heatmap\'s box and in What Changed', () => {
    const name = across(ODD['an emoji'], 32);
    const data = runOf(Date.UTC(2026, 11, 22), 60, { [name]: () => 100, Search: () => 100 });
    data.hasComparison = true;
    data.comparisonDiffs = [{ name: across(ODD['an emoji'], 39), isNew: true }];
    const p = chartPage(data);
    p.initHeatmapChart(data);
    const box = p.chart('heatmap-chart').getOption().tooltip[0].formatter({ value: [0, 0, 2] });
    assert.ok(box.includes('>' + 'x'.repeat(31) + '...: 1<'), box);
    p.initWhatChanged(data);
    const said = p.getElement('whatChangedContent').innerHTML;
    assert.ok(said.includes('x'.repeat(38) + '\u2026'), said);
});

test('F-309: a chart with such names can be saved as SVG', () => {
    const name = across('\u{1F680}', 27);
    const data = runOf(Date.UTC(2026, 11, 22), 60, { [name]: () => 100 });
    const p = chartPage(data);
    p.initResponseTimeChart(data);
    const svg = p.chart('response-time-chart').renderToSVGString();
    encodeURIComponent(svg);   // what the export does with it: a URIError on half a character
    assert.ok(svg.includes('x'.repeat(26) + '...'), 'the legend is not in the picture');
});

run(tests);
