import { test, expect, type Page, type BrowserContext } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';
import { getReportPath, inZone } from './helpers';

/**
 * The controls nobody read (M-WIR-DISPLAY-03, check family W21): each control held to what it changes, against the
 * rules in docs/FEATURES.md and the tutorials, never against the page's own code.
 *
 *   - the time range (FEATURES "Time Range Selector", 08-Filter-Bar.md "Time Range Display"): read-only, it shows the
 *     charts' zoom in the report's clock, Reset restores the whole run, and it narrows no table or tile;
 *   - zoom and pan (FEATURES "Interactive Charts", 03-Timeline-Tab.md "Chart Interactions"): the wheel zooms the time
 *     axis, a drag moves a zoomed view and keeps its width;
 *   - chart order (FEATURES "Drag-and-drop reorder ... layout persisted per tab", 03-Timeline-Tab.md "Hide / Show
 *     Behavior"): a chart moved by its handle, and a hidden one, are where they were left after a reload;
 *   - line thickness (FEATURES "Line Thickness", 08-Filter-Bar.md): Thin, Medium and Thick are 1, 2 and 3 px, the
 *     Σ Total line "a thicker, dashed total line", and the choice is kept;
 *   - filter presets (FEATURES "Filter Presets", 08-Filter-Bar.md): save, load, delete and Default, and which
 *     samplers a preset selects;
 *   - timeline markers (FEATURES "Annotations", 07-Notes-Tab.md "Timeline Markers"): a dashed line per marker on the
 *     Summary chart and the Timeline's Response Time, Throughput and Error Rate charts, its type's colour, and the
 *     Notes tab's list;
 *   - the ramp-up overlay (FEATURES "Smart Defaults", 03-Timeline-Tab.md "Ramp-Up Marking");
 *   - Copy Summary and Copy Verdict (FEATURES "Copy Summary", 02-Summary-Tab.md) against the page as shown;
 *   - the choices made in report A that show in report B: what travels is the owner's decision 11 (the workbook's
 *     tracker, #65); FEATURES decides only that a table's view and the drafts stay with their report, so the rest is
 *     pinned as measured on 2026-12-22, for the day the owner decides.
 *
 * The data: E35, `jmeter -g` over the goldens' committed plain.jtl with a 10 s ramp-up and the markers of
 * test-plans/annotations/e35-controls.json, so every expected value comes from those two files
 * (test-plans/scripts/chart-oracle.js reads the results file). E02 is report B, CMP the Compare tab, E11 a page whose
 * P95 card carries a verdict badge.
 *
 * Each check returns its differences. A planted fault, a copy of the page with one line changed, must make its check
 * find at least one: the proof the check can fail.
 *
 * made with love for performance testing
 */

// eslint-disable-next-line @typescript-eslint/no-var-requires
const oracle = require('../../scripts/chart-oracle.js');

const PLAIN = path.resolve(__dirname, '..', '..', 'goldens', 'plain.jtl');
const MARKERS: { timestamp: number; label: string; type?: string; color?: string; description?: string }[] =
  JSON.parse(fs.readFileSync(path.resolve(__dirname, '..', '..', 'annotations', 'e35-controls.json'), 'utf8')).timelineMarkers;
const RAMP_UP_MS = 10000; // run-all-tests.sh E35: -Jwebinsight.report.rampup=10000
const ROWS = oracle.readJtl(PLAIN);
const SAMPLERS: string[] = oracle.labelsOf(ROWS);
const TOTAL = 'Σ Total';
const THREADS = 'Max Active Threads';
const FIRST_SECOND = Math.min(...oracle.runSeconds(ROWS));
const LAST_SECOND = Math.max(...oracle.runSeconds(ROWS));
/** A run's first and last second, from its results file (chart-oracle.js: every second a request started or ended in). */
type Run = { first: number; last: number };
const PLAIN_RUN: Run = { first: FIRST_SECOND, last: LAST_SECOND };
function runOf(id: string): Run {
  const sec = oracle.runSeconds(oracle.readJtl(path.join(path.dirname(getReportPath(id)), 'results.jtl')));
  return { first: Math.min(...sec), last: Math.max(...sec) };
}
const TEST_START = Math.min(...ROWS.map((r: any) => r.ts));

/** The Timeline's charts with a time axis, and the two with none (03-Timeline-Tab.md "Charts"). */
const TIMELINE_TIME_CHARTS = ['response-time-chart', 'throughput-chart', 'error-rate-chart', 'bytes-throughput-chart',
  'connect-latency-chart', 'response-codes-chart', 'scatter-chart'];
const NO_TIME_AXIS = ['percentile-bar-chart', 'heatmap-chart'];

/* ---------------------------------------------------------------- the page */

const fileUrl = (file: string) => `file://${file}`;

/** Open a page with no remembered choice (helpers' loadClean, for any file). */
async function openClean(page: Page, file: string): Promise<void> {
  await page.goto(fileUrl(file), { waitUntil: 'networkidle' });
  await page.evaluate(() => Object.keys(localStorage).filter((k) => k.startsWith('wir_')).forEach((k) => localStorage.removeItem(k)));
  await page.goto(fileUrl(file), { waitUntil: 'networkidle' });
}

async function openKeeping(page: Page, file: string): Promise<void> {
  await page.goto(fileUrl(file), { waitUntil: 'networkidle' });
}

async function tab(page: Page, name: string): Promise<void> {
  await page.click(`.tab-btn[data-tab="${name}"]`);
  await page.waitForTimeout(400);
}

type Series = { name: string; type: string; width: number | null; dashed: boolean; color: string | null;
  data: [number, number | null][]; markLine: any[]; markArea: any[] };
type Chart = { series: Series[]; zoom: { start: number; end: number; startValue: number | null; endValue: number | null } | null };

/** A chart as ECharts holds it: each series' name, width, colour, points, marker lines and shaded areas. */
async function chart(page: Page, id: string): Promise<Chart | null> {
  return page.evaluate((id) => {
    const el = document.getElementById(id);
    const ec = (window as any).echarts;
    const inst = el && ec ? ec.getInstanceByDom(el) : null;
    if (!inst) return null;
    const o = inst.getOption();
    const z = o.dataZoom && o.dataZoom[0];
    return {
      series: (o.series || []).map((s: any) => ({
        name: s.name, type: s.type,
        width: s.lineStyle && typeof s.lineStyle.width === 'number' ? s.lineStyle.width : null,
        dashed: !!(s.lineStyle && s.lineStyle.type === 'dashed'),
        color: (s.itemStyle && typeof s.itemStyle.color === 'string' && s.itemStyle.color)
          || (s.lineStyle && typeof s.lineStyle.color === 'string' && s.lineStyle.color) || null,
        data: (s.data || []).map((d: any) => (Array.isArray(d) ? [d[0], d[1]] : d && Array.isArray(d.value) ? [d.value[0], d.value[1]] : [null, d])),
        markLine: ((s.markLine && s.markLine.data) || []).map((m: any) => (Array.isArray(m) ? m[0] : m))
          .map((m: any) => ({ xAxis: m.xAxis, yAxis: m.yAxis, label: m.label && m.label.formatter,
            color: m.lineStyle && m.lineStyle.color, type: m.lineStyle && m.lineStyle.type })),
        markArea: ((s.markArea && s.markArea.data) || []).map((a: any) => ({ from: a[0] && a[0].xAxis, to: a[1] && a[1].xAxis,
          label: a[0] && a[0].label && a[0].label.formatter })),
      })),
      zoom: z ? { start: z.start, end: z.end, startValue: z.startValue == null ? null : z.startValue,
        endValue: z.endValue == null ? null : z.endValue } : null,
    };
  }, id);
}

async function waitForChart(page: Page, id: string): Promise<void> {
  await page.waitForFunction((id) => {
    const el = document.getElementById(id);
    return !!(el && (window as any).echarts && (window as any).echarts.getInstanceByDom(el));
  }, id, { timeout: 15000 });
}

const zone = (page: Page) => page.evaluate(() => (window as any).globalChartData.reportTimeZone as string);
const rangeShown = (page: Page) => page.evaluate(() => [
  (document.getElementById('timeRangeStart') as HTMLInputElement).value,
  (document.getElementById('timeRangeEnd') as HTMLInputElement).value]);
const numbersShown = (page: Page) => page.evaluate(() => {
  // textContent, not innerText: innerText follows a hidden tab's CSS (the tiles' capitals), which is no number
  const t = (sel: string) => Array.from(document.querySelectorAll(sel)).map((e) => (e.textContent || '').replace(/\s+/g, ' ').trim());
  return { tiles: t('#tab-summary .summary-card'), rows: t('#samplerTable tbody tr[data-sampler]') };
});

/** A copy of a report with one line changed: a planted fault. */
function mutant(source: string, anchor: string, replacement: string, dir: string, name: string, times = 1): string {
  const html = fs.readFileSync(source, 'utf8');
  const parts = html.split(anchor);
  if (parts.length !== times + 1) throw new Error(`planted fault "${name}": its anchor occurs ${parts.length - 1} times in ${source}`);
  fs.mkdirSync(dir, { recursive: true });
  const file = path.join(dir, `${path.basename(source, '.html')}-${name}.html`);
  fs.writeFileSync(file, parts.join(replacement));
  return file;
}

const show = (d: string[]) => d.slice(0, 12).join('\n') + (d.length > 12 ? `\n... and ${d.length - 12} more` : '');
const isLine = (s: Series) => s.type === 'line' && s.name !== THREADS;

/* ---------------------------------------------------------------- the checks */

/** The time range: read-only, the zoom in the report's clock, Reset, no number narrowed, full date+time in elapsed mode. */
async function timeRangeDiffs(page: Page, file: string, run: Run = PLAIN_RUN): Promise<string[]> {
  const d: string[] = [];
  await openClean(page, file);
  const z = await zone(page);
  const full = [inZone(run.first, z), inZone(run.last, z)];
  const atLoad = await rangeShown(page);
  if (atLoad.join() !== full.join()) d.push(`at load the range reads ${atLoad.join(' - ')}, the run is ${full.join(' - ')}`);

  for (const id of ['timeRangeStart', 'timeRangeEnd']) {
    if (!(await page.locator(`#${id}`).evaluate((e) => (e as HTMLInputElement).readOnly))) d.push(`#${id} is not read-only`);
  }
  await page.locator('#timeRangeStart').click();
  await page.keyboard.type('2020-01-01 00:00:00');
  await page.keyboard.press('Enter');
  const typed = await rangeShown(page);
  if (typed.join() !== full.join()) d.push(`typing into Start changed the range to ${typed.join(' - ')}`);

  const before = await numbersShown(page);
  await tab(page, 'timeline');
  for (const id of TIMELINE_TIME_CHARTS) await waitForChart(page, id);
  const t1 = run.first + 10000, t2 = run.first + 30000;
  await page.evaluate(([t1, t2]) => (window as any).echarts.getInstanceByDom(document.getElementById('response-time-chart'))
    .dispatchAction({ type: 'dataZoom', startValue: t1, endValue: t2 }), [t1, t2]);
  await page.waitForTimeout(300);
  const zoomed = await rangeShown(page);
  if (zoomed.join() !== [inZone(t1, z), inZone(t2, z)].join()) {
    d.push(`zoomed to ${inZone(t1, z)} - ${inZone(t2, z)}, the range reads ${zoomed.join(' - ')}`);
  }
  for (const id of TIMELINE_TIME_CHARTS) {
    const c = await chart(page, id);
    if (!c || !c.zoom || c.zoom.startValue !== t1 || c.zoom.endValue !== t2) {
      d.push(`${id} did not follow the zoom: ${JSON.stringify(c && c.zoom)}`);
    }
  }
  const after = await numbersShown(page);
  if (JSON.stringify(after) !== JSON.stringify(before)) d.push('zooming changed a Summary tile or a Samplers row');

  await page.click('#timeRangeSelector button:has-text("Reset")');
  await page.waitForTimeout(300);
  const reset = await rangeShown(page);
  if (reset.join() !== full.join()) d.push(`after Reset the range reads ${reset.join(' - ')}`);
  for (const id of TIMELINE_TIME_CHARTS) {
    const c = await chart(page, id);
    if (!c || !c.zoom || c.zoom.start !== 0 || c.zoom.end !== 100) d.push(`after Reset ${id} is zoomed: ${JSON.stringify(c && c.zoom)}`);
  }

  // FEATURES: "Time Range selector always shows full date+time", the Timer/Clock toggle included. Last, because one
  // click on the toggle breaks other labels until a reload (F-191, known).
  await page.click('#timeModeToggle');
  await page.waitForTimeout(300);
  const elapsed = await rangeShown(page);
  if (elapsed.join() !== full.join()) d.push(`in elapsed mode the range reads ${elapsed.join(' - ')}`);
  return d;
}

/** Zoom with the wheel, then pan: a drag moves the window and keeps its width, and the range follows. */
async function zoomAndPanDiffs(page: Page, file: string, run: Run = PLAIN_RUN): Promise<string[]> {
  const d: string[] = [];
  await openClean(page, file);
  const z = await zone(page);
  await tab(page, 'timeline');
  await waitForChart(page, 'response-time-chart');
  const box = (await page.locator('#response-time-chart').boundingBox())!;
  const mid = { x: box.x + box.width / 2, y: box.y + box.height * 0.45 };

  await page.mouse.move(mid.x, mid.y);
  for (let i = 0; i < 4; i++) { await page.mouse.wheel(0, -300); await page.waitForTimeout(120); }
  await page.waitForTimeout(300);
  const wheeled = await chart(page, 'response-time-chart');
  const w = wheeled && wheeled.zoom;
  if (!w || !(w.end - w.start < 100)) { d.push(`the mouse wheel did not zoom: ${JSON.stringify(w)}`); return d; }

  const t1 = run.first + 10000, t2 = run.first + 30000;
  await page.evaluate(([t1, t2]) => (window as any).echarts.getInstanceByDom(document.getElementById('response-time-chart'))
    .dispatchAction({ type: 'dataZoom', startValue: t1, endValue: t2 }), [t1, t2]);
  await page.waitForTimeout(300);
  // Drag from right to left over a third of the plot: the view moves later in the run
  await page.mouse.move(box.x + box.width * 0.7, mid.y);
  await page.mouse.down();
  for (let i = 1; i <= 10; i++) await page.mouse.move(box.x + box.width * (0.7 - 0.03 * i), mid.y);
  await page.mouse.up();
  await page.waitForTimeout(400);
  const panned = await chart(page, 'response-time-chart');
  const p = panned && panned.zoom;
  if (!p || p.startValue == null || p.endValue == null) { d.push(`no zoom window after the drag: ${JSON.stringify(p)}`); return d; }
  if (!(p.startValue > t1 + 1000)) d.push(`the drag did not move the window later: it starts ${p.startValue - t1} ms after ${t1}`);
  const width = p.endValue - p.startValue;
  if (Math.abs(width - (t2 - t1)) > 1) d.push(`the drag changed the window's width from ${t2 - t1} to ${width} ms`);
  const shown = await rangeShown(page);
  if (shown.join() !== [inZone(p.startValue, z), inZone(p.endValue, z)].join()) {
    d.push(`after the pan the range reads ${shown.join(' - ')}, the window is ${inZone(p.startValue, z)} - ${inZone(p.endValue, z)}`);
  }
  return d;
}

const order = (page: Page, container: string) => page.evaluate((c) =>
  Array.from(document.querySelectorAll(`#${c} .timeline-chart-section`)).map((s) => ({
    id: s.getAttribute('data-chart-id') || '', hidden: s.classList.contains('chart-hidden') })), container);

/** Drag a chart by its handle (☰) with the mouse and drop it on the top half of another, as a reader does. */
async function dragChartAbove(page: Page, container: string, fromId: string, ontoId: string): Promise<void> {
  const section = (id: string) => page.locator(`#${container} .timeline-chart-section[data-chart-id="${id}"]`);
  await section(ontoId).evaluate((el) => el.scrollIntoView({ block: 'start' }));
  await page.waitForTimeout(200);
  const hb = (await section(fromId).locator('.chart-drag-handle').boundingBox())!;
  const tb = (await section(ontoId).boundingBox())!;
  await page.mouse.move(hb.x + hb.width / 2, hb.y + hb.height / 2);
  await page.mouse.down();
  await page.mouse.move(tb.x + 60, tb.y + 30, { steps: 15 });
  // a hand moves on a little before it lets go; WebKit takes a drop only where it has seen such a move (dragover)
  await page.mouse.move(tb.x + 61, tb.y + 30);
  await page.mouse.move(tb.x + 62, tb.y + 30);
  await page.mouse.up();
  await page.waitForTimeout(300);
}

/**
 * Chart order and a hidden chart after a reload. The second chart is dragged above the first by its handle; after a
 * reload the order must be as left (FEATURES: "layout persisted per tab"). Then the last chart is hidden and the page
 * reloaded: whether it is still hidden is returned, for the caller to judge (03-Timeline-Tab.md: "Hidden chart state
 * and chart order are saved"; the Errors tab's hide is "as on the Timeline tab", 05-Errors-Tab.md).
 */
async function chartOrderDiffs(page: Page, file: string, tabName: string, container: string): Promise<{ d: string[]; hiddenKept: boolean }> {
  const d: string[] = [];
  await openClean(page, file);
  await tab(page, tabName);
  const start = await order(page, container);
  if (start.length < 2) return { d: [`${container} has ${start.length} charts`], hiddenKept: false };
  const from = start[1].id, onto = start[0].id, hide = start[start.length - 1].id;
  await dragChartAbove(page, container, from, onto);
  const moved = (await order(page, container)).map((s) => s.id);
  if (moved[0] !== from || moved[1] !== onto) d.push(`after the drag ${container} reads ${moved.join(', ')}; ${from} was dropped above ${onto}`);
  await openKeeping(page, file);
  await tab(page, tabName);
  const reloaded = (await order(page, container)).map((s) => s.id);
  if (JSON.stringify(reloaded) !== JSON.stringify(moved)) d.push(`after a reload ${container} reads ${reloaded.join(', ')}, it was left ${moved.join(', ')}`);
  await page.locator(`#${container} .timeline-chart-section[data-chart-id="${hide}"] .chart-hide-btn`).click();
  await page.waitForTimeout(300);
  const hiddenNow = (await order(page, container)).find((x) => x.id === hide)!.hidden;
  if (!hiddenNow) d.push(`Hide left ${hide} shown`);
  await openKeeping(page, file);
  await tab(page, tabName);
  const after = await order(page, container);
  if (JSON.stringify(after.map((x) => x.id)) !== JSON.stringify(moved)) d.push(`after the second reload ${container} reads ${after.map((x) => x.id).join(', ')}`);
  return { d, hiddenKept: after.find((x) => x.id === hide)!.hidden };
}

/** Every line series of every chart drawn under a tab: its chart, name, width and dash. */
async function linesUnder(page: Page, root: string): Promise<{ chart: string; name: string; width: number | null; dashed: boolean }[]> {
  return page.evaluate((root) => {
    const out: any[] = [];
    document.querySelectorAll(`${root} [_echarts_instance_]`).forEach((el) => {
      const inst = (window as any).echarts.getInstanceByDom(el);
      if (!inst) return;
      const chartName = el.id.startsWith('detail-slot') ? 'detail chart' : el.id;
      (inst.getOption().series || []).filter((s: any) => s.type === 'line').forEach((s: any) => out.push({ chart: chartName, name: s.name,
        width: s.lineStyle && typeof s.lineStyle.width === 'number' ? s.lineStyle.width : null, dashed: !!(s.lineStyle && s.lineStyle.type === 'dashed') }));
    });
    return out;
  }, root);
}

/** The lines the toggle leaves at their own width, as measured on 2026-12-22 (CANDIDATE_WIDTH): "all chart lines", the docs say. */
const FIXED_WIDTH = (chart: string, name: string) => name === THREADS || chart === 'connect-latency-chart';

/** Open every tab named (the Samplers tab with its first row's charts open) so its charts are drawn. */
async function drawTabs(page: Page, tabs: string[]): Promise<void> {
  for (const t of tabs) {
    await tab(page, t);
    if (t === 'samplers') {
      await page.locator('#samplerTable tbody tr[data-sampler]:not(.total-sampler-row) .sampler-name-text').first().click();
      await page.waitForFunction(() => document.querySelectorAll('#samplerTable .sampler-detail-row [_echarts_instance_]').length > 0, null, { timeout: 15000 });
    }
    await page.waitForTimeout(400);
  }
}

/**
 * Thin, Medium, Thick: every line on every chart of the tabs named is t px and the Σ Total line thicker (08-Filter-Bar.md:
 * "a thicker, dashed total line"), then Thick survives a reload. The lines measured at a width of their own are
 * collected in `fixed`, for the caller.
 */
async function thicknessDiffs(page: Page, file: string, tabs: string[], fixed: string[]): Promise<string[]> {
  const d: string[] = [];
  await openClean(page, file);
  await page.locator(`#samplerFilterList label[data-sampler-name="${TOTAL.toLowerCase()}"]`).click();
  await drawTabs(page, tabs);
  const judge = async (t: number, when: string) => {
    let compared = 0;
    for (const tb of tabs) {
      await tab(page, tb);
      for (const l of await linesUnder(page, `#tab-${tb}`)) {
        if (FIXED_WIDTH(l.chart, l.name)) { fixed.push(`${l.chart} "${l.name}" ${l.width} px`); continue; }
        compared++;
        const total = l.name.startsWith(TOTAL);
        if (total ? !(l.width! > t) : l.width !== t) d.push(`${when}: ${l.chart} "${l.name}" is ${l.width} px, expected ${total ? 'more than ' + t : t}`);
      }
    }
    if (compared < 10) d.push(`${when}: only ${compared} lines compared`);
  };
  for (const [t, label] of [[1, 'Thin'], [3, 'Thick'], [2, 'Medium']] as [number, string][]) {
    await tab(page, tabs[0]);
    await page.click(`#lineThicknessToggle .filter-toggle-btn[data-thickness="${t}"]`);
    await page.waitForTimeout(400);
    await judge(t, label);
  }
  await page.click('#lineThicknessToggle .filter-toggle-btn[data-thickness="3"]');
  await page.waitForTimeout(300);
  await openKeeping(page, file);
  await page.locator(`#samplerFilterList label[data-sampler-name="${TOTAL.toLowerCase()}"]`).click();
  const active = await page.locator('#lineThicknessToggle .filter-toggle-btn.active').getAttribute('data-thickness');
  if (active !== '3') d.push(`after a reload the active thickness is ${active}, Thick was chosen`);
  await drawTabs(page, tabs);
  await judge(3, 'Thick after a reload');
  return d;
}

/* Okabe and Ito, 2008, as a light chart draws it: their orange, sky blue, yellow and pink in a darker shade of the same hue */
const OKABE_ITO = ['#8E5A01', '#30789F', '#009E73', '#9B932D', '#0072B2', '#D55E00', '#C877A4'];
const samplerLines = (c: Chart) => c.series.filter((s) => isLine(s));

/** Presets: save five choices, Default, load them back, delete; and the samplers a preset selects. */
async function presetDiffs(page: Page, file: string): Promise<string[]> {
  const d: string[] = [];
  const dropped = SAMPLERS[1]; // GET /api/search, or whichever plain.jtl lists second
  await openClean(page, file);
  await page.locator(`#samplerFilterList label[data-sampler-name="${dropped.toLowerCase()}"]`).click();
  await page.locator(`#samplerFilterList label[data-sampler-name="${TOTAL.toLowerCase()}"]`).click();
  await page.click('#percentileToggle .filter-toggle-btn[data-metric="p95"]');
  await page.click('#paletteToggle .filter-toggle-btn[data-palette="okabe-ito"]');
  await page.click('#lineThicknessToggle .filter-toggle-btn[data-thickness="3"]');
  await tab(page, 'samplers');
  await page.locator('#samplerTable-columns').click();
  await page.locator('#samplerTable-columns-menu label', { hasText: 'Min (ms)' }).locator('input').uncheck();
  await page.keyboard.press('Escape');
  page.once('dialog', (dlg) => dlg.accept('five choices'));
  await page.click('.filter-preset-wrapper button:has-text("Save")');
  await page.waitForTimeout(300);

  const stored = await page.evaluate(() => (window as any).WIR.reportMemory.read('filterPresets') || {});
  const p = stored['five choices'];
  if (!p) return [`Save stored no preset named "five choices": ${JSON.stringify(Object.keys(stored))}`];
  if (!(p.samplerVisibility && p.samplerVisibility[dropped] === false && p.samplerVisibility[TOTAL] === true)) {
    d.push(`the preset's samplers are ${JSON.stringify(p.samplerVisibility)}`);
  }
  if (p.currentMetric !== 'p95' || p.currentPalette !== 'okabe-ito' || p.lineThickness !== 3) {
    d.push(`the preset holds metric ${p.currentMetric}, palette ${p.currentPalette}, width ${p.lineThickness}`);
  }
  if (!p.hiddenColumns || Object.keys(p.hiddenColumns).filter((k) => p.hiddenColumns[k]).length !== 1) {
    d.push(`the preset's hidden columns are ${JSON.stringify(p.hiddenColumns)}`);
  }

  // Default: what a preset saves goes back to its defaults; granularity and the filter rows stay (08-Filter-Bar.md)
  await tab(page, 'summary');
  await page.selectOption('#granularitySelect', '5000');
  await page.click('#filterBarToggle');
  await page.locator('#filterBarMenu label', { hasText: 'Time Range / Presets' }).locator('input').uncheck();
  await page.click('#filterBarToggle');
  await page.evaluate(() => { const s = document.getElementById('presetSelect') as HTMLSelectElement; s.value = ''; s.dispatchEvent(new Event('change')); });
  await page.waitForTimeout(400);
  const defaults = await page.evaluate(() => ({
    metric: document.querySelector('#percentileToggle .active')?.getAttribute('data-metric'),
    palette: document.querySelector('#paletteToggle .active')?.getAttribute('data-palette'),
    width: document.querySelector('#lineThicknessToggle .active')?.getAttribute('data-thickness'),
    granularity: (document.getElementById('granularitySelect') as HTMLSelectElement).value,
    row2Hidden: document.getElementById('filterRow2')!.classList.contains('hidden-row'),
    checked: Array.from(document.querySelectorAll('#samplerFilterList label.checked')).map((l) => l.getAttribute('data-sampler-name')),
  }));
  const want = { metric: 'responseTime', palette: 'default', width: '2', granularity: '5000', row2Hidden: true,
    checked: SAMPLERS.map((s) => s.toLowerCase()).sort() };
  defaults.checked = (defaults.checked as string[]).slice().sort();
  if (JSON.stringify(defaults) !== JSON.stringify(want)) d.push(`Default left ${JSON.stringify(defaults)}, expected ${JSON.stringify(want)}`);
  await tab(page, 'summary');
  await waitForChart(page, 'summary-response-time-chart');
  const plain = (await chart(page, 'summary-response-time-chart'))!;
  for (const s of samplerLines(plain)) if (s.width !== 2) d.push(`after Default "${s.name}" is ${s.width} px`);
  await tab(page, 'samplers');
  const colsDefault = await page.locator('#samplerTable thead th').evaluateAll((ths) =>
    ths.filter((th) => (th as HTMLElement).style.display !== 'none').map((th) => (th.textContent || '').trim()));
  if (!colsDefault.some((c) => /^Min/.test(c))) d.push('after Default the Min column is still hidden');
  await page.click('#filterBarToggle');
  await page.locator('#filterBarMenu label', { hasText: 'Time Range / Presets' }).locator('input').check();
  await page.click('#filterBarToggle');

  // Load: the five come back
  await page.selectOption('#granularitySelect', '1000');
  await page.evaluate(() => { const s = document.getElementById('presetSelect') as HTMLSelectElement; s.value = 'five choices'; s.dispatchEvent(new Event('change')); });
  await page.waitForTimeout(400);
  await tab(page, 'summary');
  await waitForChart(page, 'summary-response-time-chart');
  const loaded = (await chart(page, 'summary-response-time-chart'))!;
  const names = samplerLines(loaded).map((s) => s.name).sort();
  const wantNames = SAMPLERS.filter((s) => s !== dropped).concat([TOTAL]).sort();
  if (JSON.stringify(names) !== JSON.stringify(wantNames)) d.push(`the loaded preset draws ${JSON.stringify(names)}, expected ${JSON.stringify(wantNames)}`);
  const colours = samplerLines(loaded).filter((s) => s.name !== TOTAL).map((s) => (s.color || '').toUpperCase());
  for (const c of colours) if (OKABE_ITO.indexOf(c) < 0) d.push(`a line is drawn ${c}, not an Okabe-Ito colour`);
  for (const s of samplerLines(loaded)) {
    const want = s.name === TOTAL ? 4 : 3;
    if (s.width !== want) d.push(`the loaded preset draws "${s.name}" ${s.width} px, expected ${want}`);
    if (s.name === TOTAL) continue;
    const exp: Map<number, number> = oracle.series(ROWS, s.name, 'p95');
    let compared = 0;
    for (const [t, v] of s.data) {
      if (v == null) continue;
      compared++;
      if (exp.get(t) !== v) { d.push(`"${s.name}" at ${t}: drawn ${v}, its P95 is ${exp.get(t)}`); break; }
    }
    if (compared === 0) d.push(`"${s.name}" compared no point`);
  }
  const active = await page.evaluate(() => ({
    metric: document.querySelector('#percentileToggle .active')?.getAttribute('data-metric'),
    palette: document.querySelector('#paletteToggle .active')?.getAttribute('data-palette'),
    width: document.querySelector('#lineThicknessToggle .active')?.getAttribute('data-thickness') }));
  if (JSON.stringify(active) !== JSON.stringify({ metric: 'p95', palette: 'okabe-ito', width: '3' })) d.push(`after loading, the buttons read ${JSON.stringify(active)}`);
  await tab(page, 'samplers');
  const cols = await page.locator('#samplerTable thead th').evaluateAll((ths) =>
    ths.filter((th) => (th as HTMLElement).style.display !== 'none').map((th) => (th.textContent || '').trim()));
  if (cols.some((c) => /^Min/.test(c))) d.push('the loaded preset left the Min column shown');
  const rows = await page.locator('#samplerTable tbody tr[data-sampler]').evaluateAll((trs) =>
    trs.filter((tr) => (tr as HTMLElement).offsetParent !== null).map((tr) => tr.getAttribute('data-sampler')));
  if (rows.indexOf(dropped) >= 0) d.push(`the loaded preset left "${dropped}" in the Samplers table`);

  // Delete: gone from the list and from storage, and nothing drawn changes
  await tab(page, 'summary');
  const drawn = JSON.stringify(await chart(page, 'summary-response-time-chart'));
  page.once('dialog', (dlg) => dlg.accept());
  await page.click('.filter-preset-wrapper button:has-text("Del")');
  await page.waitForTimeout(300);
  const options = await page.locator('#presetSelect option').allTextContents();
  if (options.indexOf('five choices') >= 0) d.push('Del left the preset in the list');
  const left = await page.evaluate(() => (window as any).WIR.reportMemory.read('filterPresets') || {});
  if (left['five choices']) d.push('Del left the preset in storage');
  if (JSON.stringify(await chart(page, 'summary-response-time-chart')) !== drawn) d.push('Del changed the Summary chart');
  return d;
}

/** The documented colour words (07-Notes-Tab.md), read from a colour's hue. */
function colourWord(hex: string): string {
  const m = /^#?([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(hex || '');
  if (!m) return `not a colour (${hex})`;
  const [r, g, b] = [1, 2, 3].map((i) => parseInt(m[i], 16) / 255);
  const max = Math.max(r, g, b), min = Math.min(r, g, b), l = (max + min) / 2;
  const s = max === min ? 0 : (max - min) / (1 - Math.abs(2 * l - 1));
  if (s < 0.3) return 'grey'; // slate #94a3b8 is 0.20: a grey with a blue cast, which the docs call grey
  let h = max === r ? ((g - b) / (max - min)) % 6 : max === g ? (b - r) / (max - min) + 2 : (r - g) / (max - min) + 4;
  h = (h * 60 + 360) % 360;
  if (h < 15 || h >= 345) return 'red';
  if (h >= 30 && h < 55) return 'amber';
  if (h >= 190 && h < 250) return 'blue';
  if (h >= 255 && h < 300) return 'purple';
  return `hue ${Math.round(h)}`;
}
const TYPE_WORD: Record<string, string> = { info: 'blue', warning: 'amber', error: 'red', incident: 'red', deployment: 'blue', custom: 'purple' };
const MARKER_CHARTS = ['summary-response-time-chart', 'response-time-chart', 'throughput-chart', 'error-rate-chart'];

/** Timeline markers: the lines, on exactly the four charts, and the Notes tab's list. */
async function markerDiffs(page: Page, file: string): Promise<string[]> {
  const d: string[] = [];
  await openClean(page, file);
  const z = await zone(page);
  const read = async (id: string) => {
    await tab(page, id.startsWith('summary') ? 'summary' : id.startsWith('error-timeline') ? 'errors' : 'timeline');
    await waitForChart(page, id);
    const c = (await chart(page, id))!;
    return c.series.flatMap((s) => s.markLine).filter((m) => m.xAxis != null);
  };
  for (const id of MARKER_CHARTS) {
    const lines = await read(id);
    if (lines.length !== MARKERS.length) d.push(`${id} draws ${lines.length} marker lines, the file has ${MARKERS.length}`);
    for (const m of MARKERS) {
      const l = lines.find((x) => x.xAxis === m.timestamp);
      if (!l) { d.push(`${id}: no line at ${m.timestamp} ("${m.label}")`); continue; }
      if (l.label !== m.label) d.push(`${id}: the line at ${m.timestamp} is labelled "${l.label}", expected "${m.label}"`);
      if (l.type !== 'dashed') d.push(`${id}: "${m.label}" is ${l.type}, not dashed`);
      const want = m.color ? m.color.toLowerCase() : TYPE_WORD[m.type || ''] || 'grey';
      const got = m.color ? String(l.color).toLowerCase() : colourWord(String(l.color));
      if (got !== want) d.push(`${id}: "${m.label}" (${m.type || 'no type'}) is drawn ${l.color} (${got}), expected ${want}`);
    }
  }
  for (const id of TIMELINE_TIME_CHARTS.filter((c) => MARKER_CHARTS.indexOf(c) < 0).concat(['error-timeline-chart'])) {
    const lines = await read(id);
    if (lines.length) d.push(`${id} draws ${lines.length} marker lines; the docs name four charts only`);
  }
  await tab(page, 'notes');
  const listed = await page.locator('.timeline-marker-row').evaluateAll((rows) => rows.map((r) => ({
    time: (r.querySelector('.timeline-marker-time')?.textContent || '').trim(),
    type: (r.querySelector('.timeline-marker-type-badge')?.textContent || '').trim(),
    label: (r.querySelector('.timeline-marker-label')?.textContent || '').trim(),
    desc: (r.querySelector('.timeline-marker-desc')?.textContent || '').trim() })));
  const wantList = MARKERS.map((m) => ({ time: inZone(m.timestamp, z).slice(11), type: m.type || '', label: m.label, desc: m.description || '' }));
  if (JSON.stringify(listed) !== JSON.stringify(wantList)) d.push(`the Notes tab lists ${JSON.stringify(listed)}, expected ${JSON.stringify(wantList)}`);
  return d;
}

const RAMP_CHARTS = ['summary-response-time-chart', ...TIMELINE_TIME_CHARTS, 'error-timeline-chart'];

/** The ramp-up overlay: from the test start to start + ramp-up, on every time-axis chart of three tabs, on none other. */
async function rampUpDiffs(page: Page, file: string, rampUp: number | null): Promise<string[]> {
  const d: string[] = [];
  await openClean(page, file);
  for (const id of RAMP_CHARTS.concat(NO_TIME_AXIS)) {
    await tab(page, id.startsWith('summary') ? 'summary' : id.startsWith('error-') ? 'errors' : 'timeline');
    await waitForChart(page, id);
    const areas = (await chart(page, id))!.series.flatMap((s) => s.markArea).filter((a) => a.label === 'Ramp-up');
    const wanted = rampUp != null && RAMP_CHARTS.indexOf(id) >= 0;
    if (!wanted) { if (areas.length) d.push(`${id} shades a ramp-up: ${JSON.stringify(areas)}`); continue; }
    if (areas.length !== 1) { d.push(`${id} has ${areas.length} ramp-up areas`); continue; }
    const a = areas[0];
    if (a.to !== TEST_START + rampUp!) d.push(`${id}: the ramp-up ends at ${a.to}, the test start + ${rampUp} ms is ${TEST_START + rampUp!}`);
    if (!(a.from <= TEST_START && a.from > TEST_START - 1000)) d.push(`${id}: the ramp-up starts at ${a.from}, the test started at ${TEST_START}`);
  }
  return d;
}

type Copied = { cards: [string, string][]; top: string[][]; text: string };

/** Click Copy Summary with the clipboard stubbed, and read the HTML it wrote. */
async function copySummary(page: Page): Promise<Copied> {
  await page.evaluate(() => {
    const w = window as any;
    w.__copiedHtml = null;
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: {
      write: async (items: any[]) => { w.__copiedHtml = await (await items[0].getType('text/html')).text(); },
      writeText: async (t: string) => { w.__copiedHtml = t; } } });
  });
  await page.click('#tab-summary button:has-text("Copy Summary")');
  await expect.poll(() => page.evaluate(() => (window as any).__copiedHtml)).not.toBeNull();
  return page.evaluate(() => {
    const doc = new DOMParser().parseFromString((window as any).__copiedHtml, 'text/html');
    const tables = doc.querySelectorAll('table');
    const cells = (tr: Element) => Array.from(tr.querySelectorAll('td')).map((td) => (td.textContent || '').trim());
    return {
      cards: tables[0] ? Array.from(tables[0].querySelectorAll('tr')).map((tr) => cells(tr) as [string, string]) : [],
      top: tables[1] ? Array.from(tables[1].querySelectorAll('tr')).slice(1).map(cells) : [],
      text: doc.body.textContent || '',
    };
  });
}

/** Copy Summary against the Summary tab as shown, with no verdict word; on E35 its Top 5 against the results file. */
async function copySummaryDiffs(page: Page, file: string, againstFile: boolean): Promise<string[]> {
  const d: string[] = [];
  await openClean(page, file);
  const copied = await copySummary(page);
  const page_ = await page.evaluate(() => ({
    cards: Array.from(document.querySelectorAll('#tab-summary .summary-card')).map((c) => {
      const label = c.querySelector('.card-label')!.cloneNode(true) as HTMLElement;
      label.querySelectorAll('.assert-badge-mini').forEach((b) => b.remove());
      return [(label.textContent || '').replace(/\s+/g, ' ').trim(), (c.querySelector('.card-value')!.textContent || '').trim()];
    }),
    top: Array.from(document.querySelectorAll('#tab-summary .top-sampler-row')).map((r) =>
      ['.top-sampler-rank', '.top-sampler-name', '.top-sampler-value', '.top-sampler-subvalue'].map((s) => (r.querySelector(s)?.textContent || '').trim())),
  }));
  if (page_.cards.length === 0) d.push('the Summary tab shows no card');
  if (JSON.stringify(copied.cards) !== JSON.stringify(page_.cards)) d.push(`copied cards ${JSON.stringify(copied.cards)}, the page shows ${JSON.stringify(page_.cards)}`);
  if (JSON.stringify(copied.top) !== JSON.stringify(page_.top)) d.push(`copied Top 5 ${JSON.stringify(copied.top)}, the page shows ${JSON.stringify(page_.top)}`);
  const verdict = /\b(PASS|FAIL|WARN|WARNING)\b/.exec(copied.text);
  if (verdict) d.push(`Copy Summary carries the verdict word ${verdict[1]}`);
  if (againstFile) {
    const ranked = oracle.topFive(ROWS, SAMPLERS).slice(0, 5);
    const names = copied.top.map((r) => r[1]);
    if (JSON.stringify(names) !== JSON.stringify(ranked.map((r: any) => r.label))) d.push(`the copied Top 5 is ${JSON.stringify(names)}, by P95 ${JSON.stringify(ranked.map((r: any) => r.label))}`);
    copied.top.forEach((r, i) => {
      const m = /([0-9]+(?:\.[0-9]+)?)\s*ms\b/.exec(r[2] || '');
      const n = m ? Number(m[1]) : NaN;
      if (ranked[i] && n !== ranked[i].p95) d.push(`copied P95 of "${r[1]}" reads "${r[2]}", plain.jtl's is ${ranked[i].p95} ms`);
    });
  }
  return d;
}

/** Click Copy Verdict with the clipboard stubbed (verdict-block.spec.ts's way). */
async function copyVerdict(page: Page): Promise<string[]> {
  await page.evaluate(() => {
    const w = window as any;
    w.__copied = null;
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText: async (t: string) => { w.__copied = t; } } });
  });
  await page.click('#copyVerdictBtn');
  await expect.poll(() => page.evaluate(() => (window as any).__copied)).not.toBeNull();
  return String(await page.evaluate(() => (window as any).__copied)).split('\n');
}

/** Copy Verdict on E35, a run with no rules (02-Summary-Tab.md): the header's name and time as shown, "Asserts: none declared", the file. */
async function copyVerdictDiffs(page: Page, file: string): Promise<string[]> {
  await openClean(page, file);
  const lines = await copyVerdict(page);
  const shown = async (sel: string) => ((await page.locator(sel).first().textContent()) || '').replace(/\s+/g, ' ').trim();
  // the file name the report was written under: a planted copy keeps its page's own
  const want = [`${await shown('.report-header h1')} — ${await shown('#reportGeneratedAt')}`, 'Asserts: none declared', 'E35-report.html'];
  return JSON.stringify(lines) === JSON.stringify(want) ? [] : [`Copy Verdict wrote ${JSON.stringify(lines)}, the page shows ${JSON.stringify(want)}`];
}

/* ---------------------------------------------------------------- report A, then report B */

/** Every choice a reader can make in report A, made through its control. */
async function chooseEverything(page: Page): Promise<void> {
  await page.click('#paletteToggle .filter-toggle-btn[data-palette="okabe-ito"]');
  for (const name of SAMPLERS) { // a colour for each of A's samplers; E02 shares two of their names
    await page.locator(`#samplerFilterList .sampler-color-dot[data-sampler="${name}"]`).click();
    await page.locator('.color-picker-popup.open .color-swatch[data-color="#FF00FF"]').click();
  }
  await page.click('#lineThicknessToggle .filter-toggle-btn[data-thickness="3"]');
  page.once('dialog', (dlg) => dlg.accept('made in report A'));
  await page.click('.filter-preset-wrapper button:has-text("Save")');
  await page.click('#filterBarToggle');
  await page.locator('#filterBarMenu label', { hasText: 'Time Range / Presets' }).locator('input').uncheck();
  await page.click('#filterBarToggle');
  await page.click('#darkModeToggle');
  await page.click('#cbModeToggle');
  await tab(page, 'timeline');
  await dragChartAbove(page, 'timelineChartContainer', 'throughput-chart', 'response-time-chart');
  await page.locator('#timelineChartContainer .timeline-chart-section[data-chart-id="heatmap-chart"] .chart-hide-btn').click();
  await tab(page, 'errors');
  // the Errors tab's layout by a drop, the one thing that writes it (a Hide there writes nothing: CANDIDATE_HIDE)
  await dragChartAbove(page, 'errorChartContainer', 'error-timeline', 'error-breakdown');
  await tab(page, 'samplers');
  const samplersTable = '#samplerTable';
  const firstRow = page.locator(`${samplersTable} tbody tr[data-sampler]:not(.total-sampler-row)`).first();
  await firstRow.locator('.sampler-name-text').click();
  await page.waitForTimeout(300);
  await page.click('#addDetailChartBtn');
  await firstRow.locator('.sampler-name-text').click();
  const ths = page.locator(`${samplersTable} thead th`);
  await ths.nth(3).dragTo(ths.nth(1));
  const handle = page.locator(`${samplersTable} thead th .col-resize-handle`).nth(2);
  const hb = (await handle.boundingBox())!;
  await page.mouse.move(hb.x + hb.width / 2, hb.y + hb.height / 2);
  await page.mouse.down();
  await page.mouse.move(hb.x + 60, hb.y + hb.height / 2, { steps: 5 });
  await page.mouse.up();
  await page.locator(`${samplersTable} thead th button`, { hasText: '95% Line' }).first().click();
  await page.locator('#samplerTable-columns').click();
  await page.locator('#samplerTable-columns-menu label', { hasText: 'Max (ms)' }).locator('input').uncheck();
  await page.keyboard.press('Escape');
  await page.locator(`${samplersTable} tbody tr[data-sampler]:not(.total-sampler-row) .row-hide-btn, ${samplersTable} tbody tr[data-sampler]:not(.total-sampler-row) button[title*="Hide"]`).first().click();
  await page.waitForTimeout(300);
}

/** What a page shows of each choice: what report B is read for. */
async function readChoices(page: Page): Promise<Record<string, unknown>> {
  await tab(page, 'summary');
  const top = await page.evaluate(() => {
    const active = (sel: string, attr: string) => document.querySelector(`${sel} .filter-toggle-btn.active`)?.getAttribute(attr);
    const dot = (name: string) => {
      const el = document.querySelector(`#samplerFilterList .sampler-color-dot[data-sampler="${name}"]`) as HTMLElement | null;
      return el ? getComputedStyle(el).backgroundColor : null;
    };
    return {
      palette: active('#paletteToggle', 'data-palette'),
      thickness: active('#lineThicknessToggle', 'data-thickness'),
      presets: Array.from(document.querySelectorAll('#presetSelect option')).map((o) => o.textContent),
      filterRow2Hidden: document.getElementById('filterRow2')!.classList.contains('hidden-row'),
      dark: document.body.classList.contains('dark-mode'),
      colorblind: document.body.classList.contains('cb-mode'),
      magentaDots: Array.from(document.querySelectorAll('#samplerFilterList .sampler-color-dot'))
        .filter((e) => getComputedStyle(e as HTMLElement).backgroundColor === 'rgb(255, 0, 255)')
        .map((e) => e.getAttribute('data-sampler')).sort(),
      dotOf: dot,
    };
  });
  await tab(page, 'timeline');
  const timeline = await order(page, 'timelineChartContainer');
  await tab(page, 'errors');
  const errors = await order(page, 'errorChartContainer');
  await tab(page, 'samplers');
  const table = await page.evaluate(() => {
    const ths = Array.from(document.querySelectorAll('#samplerTable thead th')) as HTMLElement[];
    return {
      columns: ths.map((th) => (th.textContent || '').replace(/[▲▼]/g, '').trim()),
      hiddenColumns: ths.filter((th) => th.style.display === 'none').map((th) => (th.textContent || '').trim()),
      widths: ths.filter((th) => !!th.style.width).length,
      sorted: ths.filter((th) => /[▲▼]/.test(th.textContent || '') || th.getAttribute('aria-sort') === 'ascending' || th.getAttribute('aria-sort') === 'descending')
        .map((th) => (th.textContent || '').replace(/[▲▼]/g, '').trim()),
      hiddenRows: !!Array.from(document.querySelectorAll('#tab-samplers button')).find((b) => /^Show \d+ hidden/.test((b.textContent || '').trim()) && (b as HTMLElement).offsetParent !== null),
    };
  });
  const firstRow = page.locator('#samplerTable tbody tr[data-sampler]:not(.total-sampler-row)').first();
  await firstRow.locator('.sampler-name-text').click();
  await page.waitForTimeout(400);
  const detailSlots = await page.locator('#samplerTable tbody tr.sampler-detail-row').first().locator('.detail-chart-slot').count();
  const { dotOf, ...rest } = top as any;
  return { ...rest, timelineFirst: timeline[0].id, heatmapHidden: !!timeline.find((s) => s.id === 'heatmap-chart' && s.hidden),
    errorsFirst: errors[0].id, detailSlots, ...table };
}

/* ---------------------------------------------------------------- the tests */

test.describe.configure({ timeout: 120000 });
// tall enough that a chart's handle and the chart above it are on screen together, for a mouse drag
test.use({ viewport: { width: 1400, height: 1000 } });

const E35 = () => getReportPath('E35');
const CANDIDATE_HIDE = 'C-0244';
const CANDIDATE_WIDTH = 'C-0245';

test.describe('W21: the controls nobody read, by what each one changes (M-WIR-DISPLAY-03)', () => {
  test('[WIR-W21-001] the time range: read-only, the zoom in the report\'s clock, Reset, no number narrowed', async ({ page }) => {
    const d = await timeRangeDiffs(page, E35());
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-002] zoom and pan: the wheel zooms, a drag moves the window and keeps its width', async ({ page }) => {
    const d = await zoomAndPanDiffs(page, E35());
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-003] chart order on the Timeline tab: a dragged chart and a hidden one survive a reload (E35)', async ({ page }) => {
    const r = await chartOrderDiffs(page, E35(), 'timeline', 'timelineChartContainer');
    if (!r.hiddenKept) r.d.push('a chart hidden on the Timeline is shown again after a reload');
    expect(r.d, show(r.d)).toEqual([]);
  });

  test('[WIR-W21-017] the time range on a second run: E02, a live run with transactions, held to its own results file', async ({ page }) => {
    const d = await timeRangeDiffs(page, getReportPath('E02'), runOf('E02'));
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-018] zoom and pan on a second run (E02)', async ({ page }) => {
    const d = await zoomAndPanDiffs(page, getReportPath('E02'), runOf('E02'));
    expect(d, show(d)).toEqual([]);
  });

  for (const [n, id, tabName, container] of [['004', 'E35', 'errors', 'errorChartContainer'], ['005', 'CMP', 'compare', 'compareChartContainer']] as
    [string, string, string, string][]) {
    test(`[WIR-W21-${n}] chart order on the ${tabName} tab survives a reload; a hidden chart does not, today (${id}, ${CANDIDATE_HIDE})`, async ({ page }) => {
      const r = await chartOrderDiffs(page, getReportPath(id), tabName, container);
      expect(r.d, show(r.d)).toEqual([]);
      // Measured 2026-12-22: Hide on the Errors and Compare tabs saves nothing (only a later drop writes the layout),
      // where the Timeline's Hide saves it. The docs say "as on the Timeline tab": the candidate asks which is meant.
      // Pinned as it is, so a change shows here.
      expect(r.hiddenKept, `${CANDIDATE_HIDE}: a hidden ${tabName} chart after a reload`).toBe(false);
    });
  }

  test('[WIR-W21-006] line thickness: every line 1, 2, 3 px on the Summary, Timeline and detail charts, Σ Total thicker, kept after a reload', async ({ page }) => {
    const fixed: string[] = [];
    const d = await thicknessDiffs(page, E35(), ['summary', 'timeline', 'samplers'], fixed);
    expect(d, show(d)).toEqual([]);
    // Measured 2026-12-22: these keep 1 px at Thin, Medium and Thick. The docs say "all chart lines" (CANDIDATE_WIDTH).
    expect(Array.from(new Set(fixed)).sort(), CANDIDATE_WIDTH).toEqual([
      'connect-latency-chart "Connect Time" 1 px', 'connect-latency-chart "Latency (excl. Connect)" 1 px',
      'connect-latency-chart "Processing (Response)" 1 px', 'response-time-chart "Max Active Threads" 1 px',
      'summary-response-time-chart "Max Active Threads" 1 px']);
  });

  test('[WIR-W21-016] line thickness on the Compare tab: every line 1, 2, 3 px, Σ Total thicker (CMP)', async ({ page }) => {
    const d = await thicknessDiffs(page, getReportPath('CMP'), ['compare'], []);
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-007] presets: save, Default, load (the samplers, metric, palette, width and columns), delete', async ({ page }) => {
    const d = await presetDiffs(page, E35());
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-008] timeline markers: a dashed line per marker in its type\'s colour on four charts, and the Notes list', async ({ page }) => {
    const d = await markerDiffs(page, E35());
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-009] the ramp-up overlay: test start to start + 10 s on every time-axis chart of three tabs', async ({ page }) => {
    const d = await rampUpDiffs(page, E35(), RAMP_UP_MS);
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-010] no ramp-up overlay on a run without one (E26)', async ({ page }) => {
    const d = await rampUpDiffs(page, getReportPath('E26'), null);
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-011] Copy Summary copies the cards and the Top 5 as shown, by P95 as plain.jtl ranks them, no verdict (E35)', async ({ page }) => {
    const d = await copySummaryDiffs(page, E35(), true);
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-012] Copy Summary leaves the P95 card\'s verdict badge out (E11)', async ({ page }) => {
    const d = await copySummaryDiffs(page, getReportPath('E11'), false);
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-013] Copy Verdict on a run with no rules: the header, "Asserts: none declared", the file (E35)', async ({ page }) => {
    const d = await copyVerdictDiffs(page, E35());
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W21-014] report A, then report B: the reader\'s own preferences travel, what A\'s samplers and columns shaped stays with A', async ({ browser }, testInfo) => {
    const context = await browser.newContext();
    const page = await context.newPage();
    await openClean(page, E35());
    const fresh = await readB(context, getReportPath('E02'));
    await openKeeping(page, E35());
    await chooseEverything(page);
    const inA = await readChoices(page);
    const inB = await readB(context, getReportPath('E02'));
    const againInA = await readB(context, E35());
    await context.close();
    const travelled = Object.keys(inB).filter((k) => JSON.stringify(inB[k]) !== JSON.stringify(fresh[k])).sort();
    fs.writeFileSync(testInfo.outputPath('travel.json'), JSON.stringify({ fresh, inA, inB, againInA, travelled }, null, 2));
    testInfo.annotations.push({ type: 'travelled', description: travelled.join(', ') });
    expect(travelled).toEqual(TRAVELS);
    // ... and A, opened again, still has every one of its own: the same choices, read the same way
    for (const own of STAYS) expect(againInA[own], `${own} in report A, opened again`).toEqual(inA[own]);
    for (const own of STAYS) expect(inB[own], `${own} in report B`).toEqual(fresh[own]);
  });

  test('[WIR-W21-015] report A, then report B: the Compare tab\'s chart order and columns stay, the transaction switch travels', async ({ browser }, testInfo) => {
    const context = await browser.newContext({ viewport: { width: 1400, height: 1000 } });
    const page = await context.newPage();
    const compareOf = async (p: Page) => {
      await tab(p, 'compare');
      return { compareFirst: (await order(p, 'compareChartContainer'))[0].id,
        compareColumns: await p.locator('#comparisonTable thead th').evaluateAll((ths) => ths.map((th) => (th.textContent || '').replace(/[▲▼]/g, '').trim())) };
    };
    const switchOf = (p: Page) => p.locator('#transactionChildrenCheckbox').isChecked();
    await openClean(page, getReportPath('CMP'));
    const cmpFresh = await compareOf(page);
    await dragChartAbove(page, 'compareChartContainer', 'compare-tp-chart', 'compare-rt-chart');
    const ths = page.locator('#comparisonTable thead th');
    await ths.nth(3).scrollIntoViewIfNeeded();
    await ths.nth(3).dragTo(ths.nth(1));
    await page.waitForTimeout(300);
    const cmpA = await compareOf(page);
    const other = await context.newPage();
    await openKeeping(other, getReportPath('CMP31'));
    const cmpB = await compareOf(other);
    await openKeeping(other, getReportPath('E31'));
    const switchFresh = await switchOf(other);
    await openKeeping(page, getReportPath('E02'));
    await page.locator('#transactionChildrenBtn').click();
    await page.waitForTimeout(300);
    const switchA = await switchOf(page);
    await openKeeping(other, getReportPath('E31'));
    const switchB = await switchOf(other);
    await context.close();
    const result = { cmpFresh, cmpA, cmpB, switchFresh, switchA, switchB };
    fs.writeFileSync(testInfo.outputPath('travel-compare.json'), JSON.stringify(result, null, 2));
    // the choices were made: otherwise "travelled" below would mean nothing
    expect(cmpA.compareFirst).toBe('compare-tp-chart');
    expect(cmpA.compareColumns).not.toEqual(cmpFresh.compareColumns);
    expect(switchA).not.toBe(switchFresh);
    expect({ compareOrder: cmpB.compareFirst === cmpA.compareFirst, compareColumns: JSON.stringify(cmpB.compareColumns) === JSON.stringify(cmpA.compareColumns),
      transactionSwitch: switchB === switchA }).toEqual({ compareOrder: false, compareColumns: false, transactionSwitch: true });
    expect(cmpB, 'report B is as if A had never been opened').toEqual(cmpFresh);
  });
});

/** The owner's decision (2026-12-24): a reader's own preferences travel to the next report in the browser; what one run's
 *  samplers or columns shaped stays with that report, as each table's sort and hidden rows and columns always did. */
const TRAVELS = ['colorblind', 'dark', 'filterRow2Hidden', 'palette', 'thickness'];
const STAYS = ['columns', 'detailSlots', 'errorsFirst', 'heatmapHidden', 'hiddenColumns', 'hiddenRows', 'magentaDots', 'presets', 'sorted',
  'timelineFirst', 'widths'];

async function readB(context: BrowserContext, file: string): Promise<Record<string, unknown>> {
  const b = await context.newPage();
  await openKeeping(b, file);
  const r = await readChoices(b);
  await b.close();
  return r;
}

/* ---------------------------------------------------------------- planted faults */

test.describe('W21: each check fails on its planted fault', () => {
  const faults: { checkId: string; name: string; what: string; anchor: string; replacement: string;
    times?: number; run: (page: Page, file: string) => Promise<string[]> }[] = [
    { checkId: 'WIR-W21-101', name: 'time-range-ignores-zoom', what: 'the inputs always show the whole run',
      anchor: '    if (startVal == null) {\n        var ts = globalChartData.timestamps;',
      replacement: '    startVal = null;\n    if (startVal == null) {\n        var ts = globalChartData.timestamps;',
      run: timeRangeDiffs },
    { checkId: 'WIR-W21-102', name: 'reset-keeps-zoom', what: 'Reset leaves every chart zoomed',
      anchor: '    /* Reset all chart dataZooms */', replacement: '    return;', run: timeRangeDiffs },
    { checkId: 'WIR-W21-103', name: 'pan-off', what: 'a drag no longer moves a zoomed chart',
      anchor: "moveOnMouseMove: true, moveOnMouseWheel: false", replacement: "moveOnMouseMove: false, moveOnMouseWheel: false",
      times: 2, run: zoomAndPanDiffs },
    { checkId: 'WIR-W21-104', name: 'timeline-layout-forgotten', what: 'the Timeline\'s order and hidden charts are not restored',
      anchor: "    restoreChartLayoutFor('timelineChartContainer', 'chartLayout');", replacement: '',
      run: async (p, f) => { const r = await chartOrderDiffs(p, f, 'timeline', 'timelineChartContainer'); return r.hiddenKept ? r.d : r.d.concat(['hidden chart shown']); } },
    { checkId: 'WIR-W21-105', name: 'thickness-no-effect', what: 'the Thin, Medium and Thick buttons change no line',
      anchor: "            lineThickness = parseInt(btn.getAttribute('data-thickness'), 10) || 2;\n", replacement: '',
      run: (p, f) => thicknessDiffs(p, f, ['summary', 'timeline'], []) },
    { checkId: 'WIR-W21-106', name: 'preset-forgets-samplers', what: 'loading a preset keeps the samplers ticked now',
      anchor: '        samplerVisibility = JSON.parse(JSON.stringify(preset.samplerVisibility));', replacement: '',
      run: presetDiffs },
    { checkId: 'WIR-W21-107', name: 'default-keeps-width', what: 'Default leaves the line width',
      anchor: '    /* Reset line thickness */\n    lineThickness = 2;', replacement: '    /* Reset line thickness */',
      run: presetDiffs },
    { checkId: 'WIR-W21-108', name: 'markers-a-second-late', what: 'every marker line drawn a second after its time',
      anchor: '            xAxis: m.timestamp,', replacement: '            xAxis: m.timestamp + 1000,', run: markerDiffs },
    { checkId: 'WIR-W21-109', name: 'warning-drawn-red', what: 'a warning marker in the error colour',
      anchor: "        'warning': '#f59e0b',", replacement: "        'warning': '#ef4444',", run: markerDiffs },
    { checkId: 'WIR-W21-110', name: 'ramp-up-5s-long', what: 'the ramp-up area 5 s longer than the ramp-up',
      anchor: '                xAxis: data.rampUpEnd\n', replacement: '                xAxis: data.rampUpEnd + 5000\n',
      run: (p, f) => rampUpDiffs(p, f, RAMP_UP_MS) },
    { checkId: 'WIR-W21-111', name: 'copy-summary-label-as-value', what: 'Copy Summary writes a card\'s label as its value',
      anchor: "escapeHtml(value.textContent.trim())", replacement: "escapeHtml(label.textContent.trim())",
      run: (p, f) => copySummaryDiffs(p, f, true) },
    { checkId: 'WIR-W21-112', name: 'verdict-claims-pass', what: 'Copy Verdict writes a PASS no rule gave',
      anchor: "        lines.push('Asserts: none declared');", replacement: "        lines.push('Asserts: PASS');", run: copyVerdictDiffs },
  ];
  for (const f of faults) {
    test(`[${f.checkId}] planted on E35: ${f.name}, ${f.what}`, async ({ page }, testInfo) => {
      const file = mutant(E35(), f.anchor, f.replacement, testInfo.outputPath('planted'), f.name, f.times || 1);
      const d = await f.run(page, file);
      testInfo.annotations.push({ type: 'found', description: `${d.length} differences; first: ${d[0] || 'none'}` });
      expect(d.length, `the check found nothing wrong with planted fault ${f.name}`).toBeGreaterThan(0);
    });
  }
});
