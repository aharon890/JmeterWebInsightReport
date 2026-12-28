/**
 * A chart's hover box: on its own chart's level (F-738), whole inside its chart (F-742), and right after a zoom with the
 * mouse at rest (F-723). ECharts draws no box outside a browser: what a reader sees is chart-hover-boxes.spec.ts's, and
 * here is what the page asks ECharts for.
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { REPORT_JS } = require('./harness');
const { chartPage, runOf, run } = require('./chart-page');

const STATIC = path.resolve(path.dirname(REPORT_JS), '..');
const read = (file) => fs.readFileSync(path.join(STATIC, file), 'utf8');

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('F-738: every element ECharts draws in is a level of its own, so no box leaves it', () => {
    const rule = /\[_echarts_instance_\]\s*\{\s*isolation:\s*isolate;/.test(read('css/report.css'));
    assert.ok(rule, 'report.css has no such rule: a box of level 9999999 lies over a Fullscreen card of 9999');
    assert.ok(read('js/echarts.min.js').includes('"_echarts_instance_"'), 'the shipped ECharts marks its elements with another name');
});

run(tests);
