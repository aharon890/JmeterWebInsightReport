import { test, expect, type Page } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';
import { getReportPath } from './helpers';

/*
 * What the Server tab's "Value over time" charts draw, held to what a separate script works out from the server data's
 * own CSV, the annotations file and the results file (M-WIR-DISPLAY-02). The oracle, test-plans/scripts/
 * server-chart-oracle.js, reads nothing the report wrote: not report.js, not the payload wir-collect made from the CSV,
 * not the chart data; its header gives each rule and the doc it comes from. Until this spec the Server tab's lines were
 * held only to WIR's own earlier output (the goldens' <id>.server.json summaries, R06).
 *
 * Every row of the page is opened, and every line of every chart is compared point for point (times and values exactly)
 * at the default view, the collection's step, and at each coarser rung the selector offers; a check passes on an empty
 * list of differences and counts what it compared, so one that compared nothing fails. Then five planted faults, each a
 * copy of E26's page with one line of its own report.js changed, must each be seen: buckets half as wide (a wrong time
 * step), every point a second late, a max assert drawn as an average, a rung that changes nothing (no effect), a gap
 * bridged, and the collection's own step offered as a rung.
 *
 * Where a bucket starts is not written anywhere; the page counts buckets from the judged window's start, and the oracle
 * is told so. C-0169 asks whether it should be the rung's multiples, as the Timeline and Grafana count them.
 *
 * E26 is the Server tab's fixture (twelve asserts: max, p50 and avg reducers, a typo'd one, 21 instances against the cap
 * of 20, three points far apart, a failed and a missing series); E28 the CSV that does not line up, collected at an
 * explicit 15 s step (rows every second and every 4 s, a blank series, one 3 h late, one misspelt, one split).
 */

// eslint-disable-next-line @typescript-eslint/no-var-requires
const oracle = require('../../scripts/server-chart-oracle.js');

const ROOT = path.resolve(__dirname, '..', '..', '..');
const JTL = path.join(ROOT, 'test-plans', 'goldens', 'plain.jtl');
const CAP = 20;

type Case = { id: string; csv: string; annotations: string; givenStepMs: number };
const CASES: Case[] = [
  { id: 'E26', csv: 'test-plans/server-metrics/e26-metrics.csv', annotations: 'test-plans/server-metrics/e26-server.json', givenStepMs: 0 },
  { id: 'E28', csv: 'test-plans/server-fixtures/e28-metrics.csv', annotations: 'test-plans/server-fixtures/e28-server.json', givenStepMs: 15000 },
];

type Assert = { id: string; component: string; query?: string; metric?: string; reduce?: { kind?: string } };
type Read = { id: string; key: string; text: string; rungs: number[] | null; selected: string | null; more: string | null;
  lines: { name: string; data: [number, number | null][] }[] };

async function open(page: Page, file: string): Promise<void> {
  const url = 'file://' + file;
  await page.goto(url, { waitUntil: 'networkidle' });
  await page.evaluate(() => Object.keys(localStorage).filter((k) => k.startsWith('wir_')).forEach((k) => localStorage.removeItem(k)));
  await page.goto(url, { waitUntil: 'networkidle' });
  await page.waitForFunction(() => (window as any).WIR && (window as any).WIR.serverKpis);
  await page.click('.tab-btn[data-tab="server"]');
  await page.waitForTimeout(300);
}

/** Every row's chart as ECharts holds it, the row's rung select, and the "not drawn" line under it. */
async function readAll(page: Page, ids: string[]): Promise<Read[]> {
  return page.evaluate((ids) => ids.map((id) => {
    const W = (window as any).WIR.serverKpis;
    const key = W._keyOf(id);
    const el = document.getElementById('serverChart-' + key);
    const inst = el && (window as any).echarts.getInstanceByDom(el);
    const sel = document.getElementById('serverGranularity-' + key) as HTMLSelectElement | null;
    const row = el ? (el.closest('.wir-chart-row') || el.parentElement) : null;
    const more = row && row.textContent ? row.textContent.match(/and \d+ more instance\S* not drawn/) : null;
    return {
      id, key, text: el ? (el.textContent || '').trim() : '(no chart container)',
      rungs: sel ? Array.from(sel.options).map((o) => Number(o.value)).filter((v) => v > 0) : null,
      selected: sel ? sel.value : null,
      more: more ? more[0] : null,
      lines: inst ? (inst.getOption().series as any[]).map((s) => ({ name: s.name, data: s.data })) : [],
    };
  }), ids);
}

/** The instance a drawn line stands for: named by its label, or the one instance of a series that has one. */
function lineFor(lines: Read['lines'], instance: string, instances: number) {
  return lines.find((l) => l.name === 'instance=' + instance || (instance !== '' && (l.name === instance || l.name.endsWith('=' + instance))))
    || (instances === 1 && lines.length === 1 ? lines[0] : undefined);
}

const reduceOver = (mode: string, values: number[]) => (mode === 'max' ? Math.max(...values) : mode === 'min' ? Math.min(...values)
  : values.reduce((a, v) => a + v, 0) / values.length);
const iso = (t: number) => new Date(t).toISOString();
const show = (d: string[]) => (d.length ? `${d.length} differences, first ${Math.min(d.length, 12)}:\n  ` + d.slice(0, 12).join('\n  ') : 'none');

/** Every difference between what each row's chart draws, at every view, and what the oracle works out. */
async function serverDiffs(page: Page, c: Case, file: string): Promise<{ diffs: string[]; points: number; views: number }> {
  const csv = oracle.readServerCsv(path.join(ROOT, c.csv));
  const asserts: Assert[] = JSON.parse(fs.readFileSync(path.join(ROOT, c.annotations), 'utf8')).serverMetrics.asserts;
  const window = oracle.runWindow(JTL);
  const seriesOf = (a: Assert) => csv.get(a.component, a.query || a.metric);
  const step = oracle.collectionStep(asserts.map(seriesOf), window, c.givenStepMs);
  const rungs: number[] = oracle.rungsFor(step, window);
  const diffs: string[] = [];
  let points = 0, views = 0;

  await open(page, file);
  for (const a of asserts) await page.evaluate((id) => { const W = (window as any).WIR.serverKpis; W.toggle(W._keyOf(id)); }, a.id);
  await page.waitForTimeout(300);

  for (const g of [0, ...rungs]) {
    let got = await readAll(page, asserts.map((a) => a.id));
    if (g) {
      const withSelect = got.find((r) => r.rungs !== null);
      if (!withSelect) { diffs.push(`no row has a granularity select to pick ${g / 1000} s`); break; }
      await page.selectOption('#serverGranularity-' + withSelect.key, String(g));
      await page.waitForTimeout(250);
      got = await readAll(page, asserts.map((a) => a.id));
    }
    views++;
    const view = g ? `${g / 1000} s` : `collection step (${step / 1000} s)`;
    for (const a of asserts) {
      const r = got.find((x) => x.id === a.id)!;
      const s = seriesOf(a);
      const kept = s && !s.failed ? [...s.instances.entries()].map(([name, pts]: [string, any]) => [name, oracle.collected(pts, window, step)] as [string, [number, number][]]) : [];
      const drawnPoints = r.lines.reduce((n, l) => n + l.data.filter((p) => p[1] !== null).length, 0);
      if (!kept.some(([, pts]) => pts.length)) {
        // A series the CSV does not hold, one it failed, or one with no point in the window: nothing may be drawn
        if (drawnPoints) diffs.push(`${view} ${a.id}: the CSV gives it no point, the chart draws ${drawnPoints}`);
        continue;
      }
      if (r.rungs !== null && JSON.stringify(r.rungs) !== JSON.stringify(rungs)) {
        diffs.push(`${view} ${a.id}: the select offers ${r.rungs.map((x) => x / 1000 + ' s').join(', ')}; the ladder above the step and under the window is ${rungs.map((x) => x / 1000 + ' s').join(', ')}`);
      }
      if (r.selected !== null && r.selected !== String(g)) diffs.push(`${view} ${a.id}: its select reads ${r.selected}`);
      const mode = oracle.modeOf(a.reduce && a.reduce.kind);
      // Above the cap: CAP drawn, the rest named, and the ones left out rank last by the first assert over the series
      let expectedDrawn = kept;
      if (kept.length > CAP) {
        const first = asserts.find((x) => seriesOf(x) === s)!;
        const firstMode = oracle.modeOf(first.reduce && first.reduce.kind);
        const inWindow = (pts: [number, number][]) => pts.filter((p) => p[0] >= window.start && p[0] <= window.end).map((p) => p[1]);
        const worst = (pts: [number, number][]) => reduceOver(firstMode, inWindow(pts));
        const ranked = [...kept].sort((x, y) => (firstMode === 'min' ? worst(x[1]) - worst(y[1]) : worst(y[1]) - worst(x[1])));
        const edge = worst(ranked[CAP - 1][1]);
        const drawnNames = kept.filter(([name]) => lineFor(r.lines, name, kept.length));
        if (r.lines.length !== CAP) diffs.push(`${view} ${a.id}: ${r.lines.length} lines drawn of ${kept.length} instances; the cap is ${CAP}`);
        if (r.more !== `and ${kept.length - CAP} more instance(s) not drawn`) diffs.push(`${view} ${a.id}: the note reads ${JSON.stringify(r.more)}, not "and ${kept.length - CAP} more instance(s) not drawn"`);
        for (const [name, pts] of kept) {
          const w = worst(pts), isDrawn = drawnNames.some(([n]) => n === name);
          if (!isDrawn && (firstMode === 'min' ? w < edge : w > edge)) diffs.push(`${view} ${a.id}: instance ${name} (${firstMode} ${w}) is left out, worse than a drawn one (${edge})`);
        }
        expectedDrawn = drawnNames;
      } else if (r.lines.length !== kept.length) {
        diffs.push(`${view} ${a.id}: ${r.lines.length} lines drawn, the CSV gives ${kept.length} instances`);
      }
      for (const [name, pts] of expectedDrawn) {
        const line = lineFor(r.lines, name, kept.length);
        if (!line) { diffs.push(`${view} ${a.id}: no line for instance ${JSON.stringify(name)} (lines: ${r.lines.map((l) => l.name).join(', ')})`); continue; }
        const exp: [number, number | null][] = oracle.expectedLine(pts, step, g, mode, window.start);
        const n = Math.max(exp.length, line.data.length);
        for (let i = 0; i < n; i++) {
          const e = exp[i], d = line.data[i];
          points++;
          if (!e || !d || e[0] !== d[0] || e[1] !== d[1]) {
            diffs.push(`${view} ${a.id} ${line.name} point ${i}: drawn ${d ? `${iso(d[0])} ${d[1]}` : '(none)'}, expected ${e ? `${iso(e[0])} ${e[1]}` : '(none)'} (${mode})`);
            break;
          }
        }
      }
    }
  }
  return { diffs, points, views };
}

function mutant(id: string, anchor: string, replacement: string, dir: string, name: string): string {
  const html = fs.readFileSync(getReportPath(id), 'utf8');
  const parts = html.split(anchor);
  if (parts.length !== 2) throw new Error(`planted fault "${name}": its anchor occurs ${parts.length - 1} times in ${id}'s page`);
  fs.mkdirSync(dir, { recursive: true });
  const file = path.join(dir, `${id}-${name}.html`);
  fs.writeFileSync(file, parts.join(replacement));
  return file;
}

test.describe.configure({ timeout: 180000 });

test.describe('Server tab: Value over time draws what the server data\'s CSV says', () => {
  const ids: Record<string, string> = { E26: 'WIR-W20-030', E28: 'WIR-W20-031' };
  for (const c of CASES) {
    test(`[${ids[c.id]}] ${c.id}: every row, every line, at the collection step and every rung offered`, async ({ page }, testInfo) => {
      const r = await serverDiffs(page, c, getReportPath(c.id));
      testInfo.annotations.push({ type: 'compared', description: `${r.points} points over ${r.views} views, ${r.diffs.length} differences` });
      expect(r.points, 'compared no point').toBeGreaterThan(0);
      expect(r.views, 'checked only the default view').toBeGreaterThan(1);
      expect(r.diffs, show(r.diffs)).toEqual([]);
    });
  }

  const E26 = CASES[0];
  const faults = [
    { checkId: 'WIR-W20-104', name: 'server-buckets-half-as-wide', what: 'a wrong time step: a rung puts a point every half bucket',
      anchor: 'var b = origin + Math.floor((p[0] - origin) / granularityMs) * granularityMs;',
      replacement: 'var b = origin + Math.floor((p[0] - origin) / (granularityMs / 2)) * (granularityMs / 2);' },
    { checkId: 'WIR-W20-105', name: 'server-points-a-second-late', what: 'every point at the collection step drawn a second late',
      anchor: 'if (!granularityMs || granularityMs <= 0) return points.slice();',
      replacement: 'if (!granularityMs || granularityMs <= 0) return points.map(function (p) { return [p[0] + 1000, p[1]]; });' },
    { checkId: 'WIR-W20-106', name: 'server-max-drawn-as-average', what: 'a max assert\'s buckets drawn as averages',
      anchor: "if (reduce.indexOf('max') === 0) return 'max';", replacement: "if (reduce.indexOf('max') === 0) return 'avg';" },
    { checkId: 'WIR-W20-107', name: 'server-rung-has-no-effect', what: 'no effect: picking a rung keeps the collection step',
      anchor: 'state.granularity = g > 0 ? g : 0;', replacement: 'state.granularity = 0;' },
    { checkId: 'WIR-W20-108', name: 'server-gap-bridged', what: 'a stretch with no point drawn as a straight line',
      anchor: 'out.push([markerAfter[p[0]], null]);', replacement: '' },
    { checkId: 'WIR-W20-109', name: 'server-step-offered-as-rung', what: 'the collection step itself offered as a coarser rung',
      anchor: 'return GRANULARITY_LADDER.filter(function (g) { return g > step && g < span; });',
      replacement: 'return GRANULARITY_LADDER.filter(function (g) { return g >= step && g < span; });' },
  ];
  for (const f of faults) {
    test(`[${f.checkId}] planted on E26: ${f.name}, ${f.what}`, async ({ page }, testInfo) => {
      const file = mutant('E26', f.anchor, f.replacement, testInfo.outputPath('planted'), f.name);
      const r = await serverDiffs(page, E26, file);
      testInfo.annotations.push({ type: 'found', description: `${r.diffs.length} differences; first: ${r.diffs[0] || 'none'}` });
      expect(r.diffs.length, `the check found nothing wrong with planted fault ${f.name}`).toBeGreaterThan(0);
    });
  }
});
