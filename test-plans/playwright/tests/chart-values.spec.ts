import { test, expect, type Page } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';
import { getReportPath, inZone } from './helpers';

/*
 * What each chart draws, held to what a separate script works out from the run's own results file
 * (M-WIR-DISPLAY-01). The oracle, test-plans/scripts/chart-oracle.js, reads the JTL (and, for a k6 run's timing parts,
 * k6's own CSV) and nothing of the report: not report.js, not the chart data. Each check here reads a chart's drawn
 * series off ECharts (getOption, what the reader is shown) and lists every difference from the oracle; a check passes
 * on an empty list.
 *
 * Every check is then run once more over a planted fault, and must find it: a copy of the page with one line of its
 * own report.js changed (a wrong unit, a series a second late, the heatmap a column off, P90 drawn as P95, …), and the
 * drawn data itself shifted, scaled or cut. A check that cannot see its fault proves nothing about its chart.
 *
 * Tolerances: the chart data carries means, error rates and connect/latency means to two decimals (half a
 * hundredth is the most a correct point can be off), and counts, percentiles and bytes exactly.
 *
 * E33 is the designed run (gen-chart-values.js): more than 500 errors, every bin edge, two P95 ties, long requests
 * and a three-second gap. E02 is a timer-driven plan, CMP and CMP31 the comparison pairs, K1 and K2 k6 runs.
 */

// eslint-disable-next-line @typescript-eslint/no-var-requires
const oracle = require('../../scripts/chart-oracle.js');

const ROOT = path.resolve(__dirname, '..', '..', '..');
const RESULTS = path.join(ROOT, 'test-results');
const E33_JTL = path.join(RESULTS, 'E33-inputs', 'chart-values.jtl');
const ROUNDED = new Set(['responseTime', 'errorRate', 'connectTime', 'latency']);
const tolFor = (metric: string) => (ROUNDED.has(metric) ? 0.005 : 0) + 1e-9;
const TOTAL = '\u03A3 Total';

type Point = [number, number | null];
type Drawn = {
  series: { name: string; type: string; data: any[] }[];
  x: { type?: string; data?: any[] } | null;
  y: { name?: string; data?: any[]; ticks?: string[] } | null;
};

/* ------------------------------------------------------------------ the page */

async function open(page: Page, file: string, detailCharts?: string[]): Promise<void> {
  const url = 'file://' + file;
  await page.goto(url, { waitUntil: 'networkidle' });
  await page.evaluate((keys) => {
    Object.keys(localStorage).filter((k) => k.startsWith('wir_')).forEach((k) => localStorage.removeItem(k));
    if (keys) (window as any).WIR.reportMemory.write('detailCharts', keys);
  }, detailCharts || null);
  await page.goto(url, { waitUntil: 'networkidle' });
  await page.waitForFunction(() => (window as any).globalChartData != null);
}

async function tab(page: Page, name: string): Promise<void> {
  await page.click(`.tab-btn[data-tab="${name}"]`);
  await page.waitForTimeout(400);
}

/** A chart's drawn series and axes, as ECharts holds them; a point given as {value} is read as its value, a named one
 *  (a pie's slice) as {name, value}. */
async function drawn(page: Page, selector: string, ticks: number[] = []): Promise<Drawn | null> {
  return page.evaluate(({ selector, ticks }) => {
    const el = document.querySelector(selector) as HTMLElement | null;
    const ec = (window as any).echarts;
    const inst = el && ec ? ec.getInstanceByDom(el) : null;
    if (!inst) return null;
    const o = inst.getOption();
    const y = o.yAxis && o.yAxis[0];
    const f = y && y.axisLabel && y.axisLabel.formatter;
    const x = o.xAxis && o.xAxis[0];
    const fx = x && x.axisLabel && x.axisLabel.formatter;
    return {
      series: (o.series || []).map((s: any) => ({
        name: s.name, type: s.type,
        data: (s.data || []).map((d: any) => (d && !Array.isArray(d) && typeof d === 'object' && 'value' in d
          ? ('name' in d ? { name: d.name, value: d.value } : d.value) : d)),
      })),
      // the heatmap's columns are held as instants and written by the axis's own formatter
      x: x ? { type: x.type, data: x.data && x.data.map((v: any) => (typeof v === 'number' && typeof fx === 'function' ? fx(String(v)) : v)) } : null,
      y: y ? { name: y.name, data: y.data, ticks: typeof f === 'function' ? ticks.map((v: number) => String(f(v))) : [] } : null,
    };
  }, { selector, ticks });
}

/* ------------------------------------------------------------------ comparing */

/** Every difference between drawn [t, v] points and the oracle's second -> value map. */
function seriesDiffs(where: string, points: Point[], expected: Map<number, number>, tol: number): string[] {
  const out: string[] = [];
  const seen = new Set<number>();
  for (const [t, v] of points) {
    if (v == null) continue;
    seen.add(t);
    const e = expected.get(t);
    if (e === undefined) out.push(`${where}: drawn ${v} at ${t}, where the results file has nothing`);
    else if (Math.abs(v - e) > tol) out.push(`${where}: drawn ${v} at ${t}, the results file gives ${e}`);
  }
  expected.forEach((e, t) => { if (!seen.has(t)) out.push(`${where}: nothing drawn at ${t}, the results file gives ${e}`); });
  return out;
}

/** A value inside a double-quoted CSS attribute selector: backslashes first, then quotes. */
const attr = (v: string) => v.replace(/\\/g, "\\\\").replace(/"/g, '\\"');

const seriesNamed = (d: Drawn | null, name: string) => (d ? d.series.find((s) => s.name === name) : undefined);

/* ------------------------------------------------------------------ the checks */

/** The Timeline's per-sampler lines of one metric (a 1 s view): every sampler drawn, every second right. */
async function timelineDiffs(page: Page, rows: any[], chart: string, metric: string, nameOf = (l: string) => l): Promise<string[]> {
  const d = await drawn(page, '#' + chart);
  if (!d) return [`${chart}: no chart drawn`];
  const out: string[] = [];
  for (const label of oracle.labelsOf(rows)) {
    const s = seriesNamed(d, nameOf(label));
    if (!s) { out.push(`${chart}: no series for ${nameOf(label)}`); continue; }
    out.push(...seriesDiffs(`${chart} ${metric} ${label}`, s.data as Point[], oracle.series(rows, label, metric), tolFor(metric)));
  }
  return out;
}

/** The response-time axis: its unit named for the largest value drawn, and its labels divided by that unit. */
async function unitDiffs(page: Page, chart: string, largest: number): Promise<string[]> {
  const unit = oracle.responseTimeUnit(largest);
  const probe = unit.divisor * 2;
  const d = await drawn(page, '#' + chart, [probe]);
  if (!d || !d.y) return [`${chart}: no axis`];
  const out: string[] = [];
  if (!String(d.y.name || '').endsWith(`(${unit.suffix})`)) out.push(`${chart}: axis named "${d.y.name}", largest value ${largest} ms wants (${unit.suffix})`);
  const want = (2).toFixed(unit.decimals);
  if ((d.y.ticks || [])[0] !== want) out.push(`${chart}: a tick at ${probe} ms reads "${(d.y.ticks || [])[0]}", in ${unit.suffix} it is ${want}`);
  return out;
}

/** Percentiles Comparison: P50, P90, P95, P99 and Max per sampler, and the Σ Total group over the top-level rows. */
async function barDiffs(page: Page, rows: any[], topRows: any[] | null): Promise<string[]> {
  const d = await drawn(page, '#percentile-bar-chart');
  if (!d || !d.x) return ['percentile-bar-chart: no chart drawn'];
  const whole = oracle.wholeRun(rows);
  const total = topRows ? oracle.wholeRunTotal(topRows) : null;
  const keys: Record<string, string> = { P50: 'p50', P90: 'p90', P95: 'p95', P99: 'p99', Max: 'max' };
  const out: string[] = [];
  const cats = (d.x.data || []) as string[];
  for (const label of oracle.labelsOf(rows)) if (cats.indexOf(label) < 0) out.push(`percentile bars: no group for ${label}`);
  if (topRows && cats.indexOf(TOTAL) < 0) out.push('percentile bars: no Σ Total group');
  for (const [name, key] of Object.entries(keys)) {
    const s = seriesNamed(d, name);
    if (!s) { out.push(`percentile bars: no ${name} series`); continue; }
    cats.forEach((cat, i) => {
      const e = cat === TOTAL ? (total ? total[key] : undefined) : whole[cat] ? whole[cat][key] : undefined;
      if (e === undefined) { out.push(`percentile bars: a group "${cat}" the results file has no sampler for`); return; }
      if (s.data[i] !== e) out.push(`percentile bars ${name} ${cat}: drawn ${s.data[i]}, the results file gives ${e}`);
    });
  }
  return out;
}

/** Heatmap: a column per second the run has, labelled with its time; each cell the count in its bin [from, to). */
async function heatmapDiffs(page: Page, rows: any[], zone: string): Promise<string[]> {
  const d = await drawn(page, '#heatmap-chart');
  if (!d || !d.x || !d.y) return ['heatmap-chart: no chart drawn'];
  const out: string[] = [];
  const seconds: number[] = oracle.runSeconds(rows);
  const labels = seconds.map((t) => inZone(t, zone).slice(11));
  const xs = (d.x.data || []) as string[];
  if (xs.join('|') !== labels.join('|')) out.push(`heatmap columns: ${xs.length} labelled ${xs[0]}..${xs[xs.length - 1]}, the run's ${labels.length} seconds are ${labels[0]}..${labels[labels.length - 1]}`);
  if ((d.y.data || []).join('|') !== oracle.BIN_LABELS.join('|')) out.push(`heatmap rows: ${(d.y.data || []).join('|')}`);
  const exp: Map<number, number[]> = oracle.heatmap(rows);
  const cells = new Map<string, number>();
  for (const c of d.series[0] ? d.series[0].data : []) cells.set(`${c[0]},${c[1]}`, c[2]);
  seconds.forEach((t, ti) => {
    const bins = exp.get(t) || new Array(8).fill(0);
    bins.forEach((n, b) => {
      const got = cells.get(`${ti},${b}`) || 0;
      if (got !== n) out.push(`heatmap ${labels[ti]} ${oracle.BIN_LABELS[b]}: drawn ${got}, the results file gives ${n}`);
      cells.delete(`${ti},${b}`);
    });
  });
  cells.forEach((n, k) => out.push(`heatmap: a cell ${k} = ${n} past the run's seconds`));
  return out;
}

/** Scatter: one point per sampler per second, at that second's mean response time. */
async function scatterDiffs(page: Page, rows: any[]): Promise<string[]> {
  return timelineDiffs(page, rows, 'scatter-chart', 'responseTime');
}

/** What a drawn line chart's tooltip says, every point of its first series through the chart's own formatter. */
async function tooltipTexts(page: Page, sel: string): Promise<{ value: number | null; text: string }[]> {
  return page.evaluate((s) => {
    const chart = (window as any).echarts.getInstanceByDom(document.querySelector(s));
    const option = chart.getOption();
    const line = option.series[0];
    const format = option.tooltip[0].formatter;
    return line.data.map((d: any) => (Array.isArray(d) ? d : d.value)).map((pair: any) => ({ value: pair[1],
      text: format([{ seriesName: line.name, marker: '', value: pair }]).split('<br/>').slice(1).join('').replace(/<\/?b>/g, '') }));
  }, sel);
}

/** The detail panel of every sampler, in the slots stored for the run: each chart type against its oracle. */
async function detailDiffs(page: Page, rows: any[], keys: string[]): Promise<string[]> {
  await tab(page, 'samplers');
  const out: string[] = [];
  for (const label of oracle.labelsOf(rows)) {
    const row = page.locator(`tr[data-sampler="${attr(label)}"]`).first();
    await row.locator('td').nth(1).click();
    const panel = `tr.sampler-detail-row[data-detail-for="${attr(label)}"]`;
    await page.waitForFunction((sel) => {
      const ec = (window as any).echarts;
      const slots = document.querySelectorAll(sel + ' .detail-chart-container');
      return slots.length > 0 && Array.prototype.every.call(slots, (c: Element) => ec.getInstanceByDom(c));
    }, panel);
    for (let i = 0; i < keys.length; i++) {
      const sel = `${panel} .detail-chart-slot[data-slot-index="${i}"] .detail-chart-container`;
      const key = await page.locator(`${panel} .detail-chart-slot[data-slot-index="${i}"]`).getAttribute('data-chart-key');
      if (key !== keys[i]) { out.push(`detail ${label}: slot ${i} holds ${key}, the stored slots ask for ${keys[i]}`); continue; }
      const d = await drawn(page, sel);
      if (!d) { out.push(`detail ${label} ${key}: no chart drawn`); continue; }
      const pick = (name: string | null, metric: string) => {
        const s = name ? seriesNamed(d, name) : d.series.find((x) => x.type === 'line');
        if (!s) { out.push(`detail ${label} ${key}: no ${name || 'line'} series`); return; }
        out.push(...seriesDiffs(`detail ${label} ${key} ${metric}`, s.data as Point[], oracle.series(rows, label, metric), tolFor(metric)));
      };
      // A rate and a percent in their own unit, a time as a time (F-255), and nothing for a second with no value (F-257)
      const unit: Record<string, RegExp> = { throughput: /: [\d.]*[1-9][\d.]*\/s$/, errorRate: /: [\d.]+%$/, responseTime: /: .*\d ?m?s$/ };
      if (unit[key]) {
        for (const { value, text } of await tooltipTexts(page, sel)) {
          if (value === null ? text !== '' : !unit[key].test(text)) out.push(`detail ${label} ${key}: the tooltip of ${value} reads "${text}"`);
        }
      }
      if (key === 'responseTime' || key === 'throughput') pick(null, key);
      else if (key === 'errorRate') pick('Error Rate', 'errorRate');
      else if (key === 'connectLatency') { pick('Connect Time', 'connectTime'); pick('Latency', 'latency'); pick('Response Time', 'responseTime'); }
      else if (key === 'percentiles') { pick('P50', 'p50'); pick('P90', 'p90'); pick('P95', 'p95'); pick('P99', 'p99'); }
      else if (key === 'bytes') { pick('Received', 'receivedBytes'); pick('Sent', 'sentBytes'); }
      else if (key === 'histogram') {
        const s = d.series[0];
        const cats = (d.x && d.x.data) || [];
        if (cats.join('|') !== oracle.BIN_LABELS.join('|')) out.push(`detail ${label} histogram bins: ${cats.join('|')}`);
        const bins = oracle.distribution(rows, label);
        const got = (s ? s.data : []).map((v: any) => (typeof v === 'object' && v !== null ? v.value : v));
        bins.forEach((n: number, b: number) => { if ((got[b] || 0) !== n) out.push(`detail ${label} histogram ${oracle.BIN_LABELS[b]}: drawn ${got[b]}, the results file gives ${n}`); });
      } else out.push(`detail ${label}: no check for ${key}`);
    }
    await row.locator('td').nth(1).click();
  }
  return out;
}

/** A k6 run's HTTP Timing Parts: each part the mean over the requests that ended in that second, from k6's own CSV. */
async function timingPartDiffs(page: Page, csvGz: string): Promise<string[]> {
  await tab(page, 'samplers');
  /* a k6 group's requests are its children: open them all, as "Show transaction details" does */
  await page.evaluate(() => { const cb = document.getElementById('transactionChildrenBtn') as HTMLInputElement | null; if (cb && !cb.checked) cb.click(); });
  await page.waitForTimeout(300);
  const parts = oracle.k6TimingParts(csvGz);
  const names: Record<string, string> = { blocked: 'Blocked', connecting: 'Connecting', tlsHandshaking: 'TLS', sending: 'Sending', waiting: 'Waiting', receiving: 'Receiving' };
  const out: string[] = [];
  for (const label of Object.keys(parts)) {
    const row = page.locator(`tr[data-sampler="${attr(label)}"]`).first();
    if (!(await row.count())) { out.push(`timing parts: no row for ${label}`); continue; }
    await row.locator('td').nth(1).click();
    const sel = `tr.sampler-detail-row[data-detail-for="${attr(label)}"] .detail-chart-container`;
    await page.waitForFunction((s) => { const c = document.querySelector(s); return c && (window as any).echarts.getInstanceByDom(c); }, sel);
    const d = await drawn(page, sel);
    for (const [part, name] of Object.entries(names)) {
      const s = seriesNamed(d, name);
      if (!s) { out.push(`timing parts ${label}: no ${name} line`); continue; }
      out.push(...seriesDiffs(`timing parts ${label} ${name}`, s.data as Point[], parts[label][part] || new Map(), 0.005 + 1e-9));
    }
    await row.locator('td').nth(1).click();
  }
  return out;
}

/** The Error Timeline: the first 500 failed samples in the file's order, each at its time, and the caption. */
async function errorTimelineDiffs(page: Page, rows: any[], zone: string): Promise<string[]> {
  await tab(page, 'errors');
  const d = await drawn(page, '#error-timeline-chart');
  if (!d) return ['error-timeline-chart: no chart drawn'];
  const kept = oracle.keptErrors(rows, 500);
  const counts = oracle.errorCounts(rows);
  const out: string[] = [];
  const want = new Map<string, string[]>();
  kept.forEach((e: any) => { const k = want.get(e.label) || []; k.push(`${e.start}|${e.code}`); want.set(e.label, k); });
  let plotted = 0;
  for (const s of d.series.filter((x) => x.type === 'scatter')) {
    const got = s.data.map((p: any) => `${p[0]}|${p[1]}`).sort();
    plotted += got.length;
    const exp = (want.get(s.name) || []).slice().sort();
    if (got.join(',') !== exp.join(',')) out.push(`error timeline ${s.name}: ${got.length} dots, the first 500 errors of the file put ${exp.length} there${got.length === exp.length ? ' at other times or codes' : ''}`);
    want.delete(s.name);
  }
  want.forEach((v, k) => out.push(`error timeline: no dots for ${k}, the first 500 errors hold ${v.length}`));
  if (plotted !== kept.length) out.push(`error timeline: ${plotted} dots, the file's first ${kept.length} errors`);
  const note = await page.evaluate(() => { const n = document.querySelector('#error-timeline-chart ~ .truncation-note'); return n ? n.textContent : null; });
  if (counts.total > 500) {
    const last = inZone(Math.max(...kept.map((e: any) => e.start)), zone).slice(11);
    const expNote = `Only the first 500 errors are plotted (last one at ${last}) — later errors are counted in the charts above but not shown here.`;
    if (note !== expNote) out.push(`error timeline caption: "${note}", the file's 500th error wants "${expNote}"`);
  } else if (note && /first 500/.test(note)) out.push(`error timeline caption says "${note}" on a run of ${counts.total} errors`);
  /* the breakdown charts count every error */
  const bySampler = await drawn(page, '#error-by-sampler-chart');
  if (!bySampler || !bySampler.x) out.push('error-by-sampler-chart: no chart drawn');
  else {
    const cats = (bySampler.x.data || []) as string[];
    const vals = bySampler.series[0] ? bySampler.series[0].data.map((v: any) => (typeof v === 'object' && v ? v.value : v)) : [];
    const got: Record<string, number> = {};
    cats.forEach((c, i) => { got[c] = vals[i]; });
    for (const [l, n] of Object.entries(counts.bySampler)) if (got[l] !== n) out.push(`errors by sampler ${l}: drawn ${got[l]}, the results file counts ${n}`);
    for (const c of cats) if (!(c in counts.bySampler)) out.push(`errors by sampler: a bar for ${c}, which has no error`);
  }
  const byType = await drawn(page, '#error-by-type-chart');
  if (!byType) out.push('error-by-type-chart: no chart drawn');
  else {
    const got: Record<string, number> = {};
    for (const s of byType.series) for (const p of s.data) {
      if (!p || typeof p !== 'object' || Array.isArray(p)) continue;
      const code = String(p.name).split(' \u00B7 ')[0];
      got[code] = (got[code] || 0) + Number(p.value);
    }
    for (const [c, n] of Object.entries(counts.byCode)) if (got[c] !== n) out.push(`errors by type, code ${c}: drawn ${got[c]}, the results file counts ${n}`);
  }
  return out;
}

/** The Top 5 list: the top-level samplers by P95, highest first, a tie in any order, each row's P95, mean and errors. */
async function topFiveDiffs(page: Page, rows: any[], topLabels: string[]): Promise<{ diffs: string[]; names: string[] }> {
  await tab(page, 'summary');
  const listed = await page.locator('.top-sampler-row').evaluateAll((els) => els.map((e) => ({
    rank: (e.querySelector('.top-sampler-rank') || {}).textContent,
    name: (e.querySelector('.top-sampler-name') || {}).textContent,
    p95: (e.querySelector('.top-sampler-value') || {}).textContent,
    mean: (e.querySelector('.top-sampler-subvalue') || {}).textContent,
    errors: (e.querySelector('.top-sampler-error') || { textContent: null }).textContent,
  })));
  const ranked = oracle.topFive(rows, topLabels);
  const byName: Record<string, any> = {};
  ranked.forEach((r: any) => { byName[r.label] = r; });
  const out: string[] = [];
  const n = Math.min(5, ranked.length);
  if (listed.length !== n) out.push(`Top 5: ${listed.length} rows, the run has ${ranked.length} top-level samplers`);
  listed.forEach((row, i) => {
    const r = byName[row.name || ''];
    if (String(i + 1) !== row.rank) out.push(`Top 5 row ${i + 1}: ranked "${row.rank}"`);
    if (!r) { out.push(`Top 5 row ${i + 1}: "${row.name}" is no top-level sampler of the run`); return; }
    if (r.p95 !== ranked[i].p95) out.push(`Top 5 row ${i + 1}: ${row.name} has P95 ${r.p95}, where rank ${i + 1} by P95 is ${ranked[i].p95}`);
    if (row.p95 !== `95% Line: ${r.p95} ms`) out.push(`Top 5 ${row.name}: "${row.p95}", the results file gives 95% Line: ${r.p95} ms`);
    const mean = Math.floor(r.mean + 0.5);
    if (row.mean !== `average: ${mean} ms`) out.push(`Top 5 ${row.name}: "${row.mean}", the results file gives average: ${mean} ms`);
    if ((r.errors > 0) !== (row.errors != null)) out.push(`Top 5 ${row.name}: errors shown "${row.errors}", the results file counts ${r.errors}`);
  });
  const names = listed.map((r) => r.name || '');
  if (new Set(names).size !== names.length) out.push(`Top 5 names a sampler twice: ${names.join(', ')}`);
  return { diffs: out, names };
}

/** The Top 5 CSV: every sampler by P95, the list's first five; rank, P95, mean, P99, samples and error %. */
async function topFiveCsvDiffs(page: Page, rows: any[], listNames: string[] | null): Promise<string[]> {
  await tab(page, 'summary');
  const [download] = await Promise.all([page.waitForEvent('download'), page.locator('button[onclick="exportTop5SlowestCsv()"]').click()]);
  const lines = fs.readFileSync(await download.path() as string, 'utf8').trim().split(/\r?\n/);
  const cells = oracle.parseCsv(lines.join('\n'));
  const out: string[] = [];
  const whole = oracle.wholeRun(rows);
  const p95s = Object.values(whole).map((w: any) => w.p95).sort((a: number, b: number) => b - a);
  const body = cells.slice(1);
  body.forEach((c: string[], i: number) => {
    const w = whole[c[1]];
    if (!w) { out.push(`Top 5 CSV row ${i + 1}: "${c[1]}" is no sampler of the run`); return; }
    if (Number(c[2]) !== p95s[i]) out.push(`Top 5 CSV row ${i + 1}: ${c[1]} at P95 ${c[2]}, rank ${i + 1} by P95 is ${p95s[i]}`);
    // The mean and the error % are held to the unrounded value: 53257 / 40 is 1331.425, and 1331.42 and 1331.43 are both as near as two decimals can be.
    const want = [i + 1, c[1], w.p95, w.mean, w.p99, w.n, (w.errors / w.n) * 100];
    want.forEach((v, k) => { if (k > 1 && Math.abs(Number(c[k]) - Number(v)) > (k === 3 || k === 6 ? 0.005 + 1e-9 : 0)) out.push(`Top 5 CSV ${c[1]} ${cells[0][k]}: "${c[k]}", the results file gives ${v}`); });
  });
  if (listNames && body.map((c: string[]) => c[1]).join('|') !== listNames.join('|')) out.push(`Top 5 CSV names ${body.map((c: string[]) => c[1]).join(', ')}; the list above it names ${listNames.join(', ')}`);
  return out;
}

/** Compare: each run's 1 s series at elapsed time from its own first second, current solid, baseline dashed. */
async function compareDiffs(page: Page, current: any[], baseline: any[]): Promise<string[]> {
  await tab(page, 'compare');
  const out: string[] = [];
  for (const [chart, metric] of [['compare-rt-chart', 'responseTime'], ['compare-tp-chart', 'throughput']]) {
    const d = await drawn(page, '#' + chart);
    if (!d) { out.push(`${chart}: no chart drawn`); continue; }
    let matched = 0;
    for (const s of d.series) {
      const m = /^(.*) \((Current|Baseline)\)$/.exec(s.name || '');
      if (!m) continue;
      const rows = m[2] === 'Current' ? current : baseline;
      matched++;
      out.push(...seriesDiffs(`${chart} ${s.name}`, s.data as Point[], oracle.elapsedSeries(rows, m[1], metric), tolFor(metric)));
    }
    if (!matched) out.push(`${chart}: no Current or Baseline series`);
  }
  return out;
}

/* ------------------------------------------------------------------ the fixtures */

const rowsOf = (id: string, file = 'results.jtl') => oracle.readJtl(path.join(RESULTS, id, file));
const zoneOf = (page: Page) => page.evaluate(() => (window as any).globalChartData.reportTimeZone as string);
const fixture = (id: string) => getReportPath(id);

/** A copy of a fixture's page with one line of its inlined code changed: the anchor must be there exactly once. */
function mutant(id: string, anchor: string, replacement: string, dir: string, name: string): string {
  const html = fs.readFileSync(fixture(id), 'utf8');
  const parts = html.split(anchor);
  if (parts.length !== 2) throw new Error(`planted fault "${name}": its anchor occurs ${parts.length - 1} times in ${id}'s page`);
  const file = path.join(dir, `${id}-${name}.html`);
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(file, parts.join(replacement));
  return file;
}

const show = (d: string[]) => (d.length ? `${d.length} differences, first ${Math.min(d.length, 12)}:\n  ` + d.slice(0, 12).join('\n  ') : 'none');

/* ================================================================== the run's own charts */

test.describe.configure({ timeout: 180000 });

test.describe('Charts draw what the results file says (E33, designed)', () => {
  const rows = oracle.readJtl(E33_JTL);

  test('[C] the run is read at 1 s, every sampler shown', async ({ page }) => {
    await open(page, fixture('E33'));
    const state = await page.evaluate(() => ({ g: (window as any).chartGranularity, shown: (window as any).getVisibleSamplerNames() }));
    expect(state.g).toBe(1000);
    expect(state.shown.slice().sort()).toEqual(oracle.labelsOf(rows).slice().sort());
  });

  test('[C] Timeline lines: mean, P50-P99, Max, throughput by start second, error rate, bytes, scatter', async ({ page }) => {
    await open(page, fixture('E33'));
    await tab(page, 'timeline');
    const diffs: string[] = [];
    for (const m of ['responseTime', 'p50', 'p90', 'p95', 'p99', 'max']) {
      await page.click(`#percentileToggle .filter-toggle-btn[data-metric="${m}"]`);
      await page.waitForTimeout(300);
      diffs.push(...await timelineDiffs(page, rows, 'response-time-chart', m));
    }
    await page.click('#percentileToggle .filter-toggle-btn[data-metric="responseTime"]');
    diffs.push(...await timelineDiffs(page, rows, 'throughput-chart', 'throughput'));
    diffs.push(...await timelineDiffs(page, rows, 'error-rate-chart', 'errorRate'));
    diffs.push(...await timelineDiffs(page, rows, 'bytes-throughput-chart', 'receivedBytes', (l) => l + ' (Received)'));
    diffs.push(...await timelineDiffs(page, rows, 'bytes-throughput-chart', 'sentBytes', (l) => l + ' (Sent)'));
    diffs.push(...await scatterDiffs(page, rows));
    expect(diffs, show(diffs)).toEqual([]);
  });

  test('[C] response-time axes are in the unit their largest value asks for', async ({ page }) => {
    await open(page, fixture('E33'));
    await tab(page, 'timeline');
    const means = oracle.labelsOf(rows).map((l: string) => Math.max(...oracle.series(rows, l, 'responseTime').values()));
    const maxes = oracle.labelsOf(rows).map((l: string) => oracle.wholeRun(rows)[l].max);
    const diffs = [
      ...await unitDiffs(page, 'response-time-chart', Math.max(...means)),
      ...await unitDiffs(page, 'scatter-chart', Math.max(...means)),
      ...await unitDiffs(page, 'percentile-bar-chart', Math.max(...maxes)),
    ];
    expect(diffs, show(diffs)).toEqual([]);
  });

  test('[C] 5 s view: rates summed over the window, means weighted by samples, Max the max', async ({ page }) => {
    await open(page, fixture('E33'));
    await tab(page, 'timeline');
    await page.selectOption('#granularitySelect', '5000');
    await page.waitForTimeout(600);
    const diffs: string[] = [];
    for (const [chart, metric] of [['throughput-chart', 'throughput'], ['response-time-chart', 'responseTime']]) {
      const d = await drawn(page, '#' + chart);
      for (const l of oracle.labelsOf(rows)) {
        const s = seriesNamed(d, l);
        if (!s) { diffs.push(`${chart} 5 s: no series for ${l}`); continue; }
        diffs.push(...seriesDiffs(`${chart} 5 s ${l}`, s.data as Point[], oracle.coarser(rows, l, metric, 5000), metric === 'throughput' ? 1e-9 : 0.005 + 1e-9));
      }
    }
    await page.click('#percentileToggle .filter-toggle-btn[data-metric="max"]');
    await page.waitForTimeout(300);
    const d = await drawn(page, '#response-time-chart');
    for (const l of oracle.labelsOf(rows)) {
      const s = seriesNamed(d, l);
      if (s) diffs.push(...seriesDiffs(`response-time max 5 s ${l}`, s.data as Point[], oracle.coarser(rows, l, 'max', 5000), 1e-9));
    }
    expect(diffs, show(diffs)).toEqual([]);
  });

  test('[C] Percentiles Comparison: each sampler\'s five bars and the Σ Total group', async ({ page }) => {
    await open(page, fixture('E33'));
    await tab(page, 'timeline');
    let diffs = await barDiffs(page, rows, null);
    await page.evaluate((t) => { (window as any).samplerVisibility[t] = true; (window as any).refreshAllCharts(); }, TOTAL);
    await page.waitForTimeout(500);
    diffs = diffs.concat(await barDiffs(page, rows, rows));
    expect(diffs, show(diffs)).toEqual([]);
  });

  test('[C] Heatmap: a column per second with its time, each bin edge counted in the bin it starts', async ({ page }) => {
    await open(page, fixture('E33'));
    await tab(page, 'timeline');
    const diffs = await heatmapDiffs(page, rows, await zoneOf(page));
    expect(diffs, show(diffs)).toEqual([]);
  });

  test('[C] the detail panel, all seven chart types, on every sampler', async ({ page }) => {
    await open(page, fixture('E33'), ['responseTime', 'throughput', 'errorRate', 'connectLatency']);
    let diffs = await detailDiffs(page, rows, ['responseTime', 'throughput', 'errorRate', 'connectLatency']);
    await open(page, fixture('E33'), ['percentiles', 'bytes', 'histogram']);
    diffs = diffs.concat(await detailDiffs(page, rows, ['percentiles', 'bytes', 'histogram']));
    expect(diffs, show(diffs)).toEqual([]);
  });

  test('[C] Errors: over 500 errors, the first 500 plotted with the caption, the breakdowns count all', async ({ page }) => {
    expect(oracle.errorCounts(rows).total).toBeGreaterThan(500);
    await open(page, fixture('E33'));
    const diffs = await errorTimelineDiffs(page, rows, await zoneOf(page));
    expect(diffs, show(diffs)).toEqual([]);
  });

  test('[C] Top 5: by P95 with a tie inside it and one across its fifth row; its CSV names the same rows', async ({ page }) => {
    await open(page, fixture('E33'));
    const top = await topFiveDiffs(page, rows, oracle.labelsOf(rows));
    const csv = await topFiveCsvDiffs(page, rows, top.names);
    const diffs = top.diffs.concat(csv);
    expect(diffs, show(diffs)).toEqual([]);
  });
});

test.describe('Charts draw what the results file says (timer-driven and comparison runs)', () => {
  test('[C] E02: Timeline lines, bars with Σ Total, heatmap, errors and Top 5 over a plan with transactions', async ({ page }) => {
    const rows = rowsOf('E02');
    const topRows = rowsOf('E02', 'in-test-plan.jtl');
    await open(page, fixture('E02'));
    await tab(page, 'timeline');
    const shown: string[] = await page.evaluate(() => (window as any).getVisibleSamplerNames());
    const visible = rows.filter((r: any) => shown.indexOf(r.label) >= 0);
    let diffs: string[] = [];
    diffs = diffs.concat(await timelineDiffs(page, visible, 'response-time-chart', 'responseTime'));
    diffs = diffs.concat(await timelineDiffs(page, visible, 'throughput-chart', 'throughput'));
    diffs = diffs.concat(await scatterDiffs(page, visible));
    await page.evaluate((t) => { (window as any).samplerVisibility[t] = true; (window as any).refreshAllCharts(); }, TOTAL);
    await page.waitForTimeout(500);
    diffs = diffs.concat(await barDiffs(page, visible, topRows));
    diffs = diffs.concat(await heatmapDiffs(page, visible, await zoneOf(page)));
    diffs = diffs.concat(await errorTimelineDiffs(page, rows, await zoneOf(page)));
    diffs = diffs.concat((await topFiveDiffs(page, rows, oracle.topLevelLabels(path.join(RESULTS, 'E02', 'in-test-plan.jtl')))).diffs);
    diffs = diffs.concat(await topFiveCsvDiffs(page, rows, null));
    expect(diffs, show(diffs)).toEqual([]);
  });

  test('[C] E02: the detail panel, all seven chart types, on every sampler, transactions open', async ({ page }) => {
    const rows = rowsOf('E02');
    const open7 = async (keys: string[]) => {
      await open(page, fixture('E02'), keys);
      await tab(page, 'samplers');
      await page.evaluate(() => { const cb = document.getElementById('transactionChildrenBtn') as HTMLInputElement | null; if (cb && !cb.checked) cb.click(); });
      await page.waitForTimeout(300);
    };
    await open7(['responseTime', 'throughput', 'errorRate', 'connectLatency']);
    let diffs = await detailDiffs(page, rows, ['responseTime', 'throughput', 'errorRate', 'connectLatency']);
    await open7(['percentiles', 'bytes', 'histogram']);
    diffs = diffs.concat(await detailDiffs(page, rows, ['percentiles', 'bytes', 'histogram']));
    expect(diffs, show(diffs)).toEqual([]);
  });

  for (const id of ['CMP', 'CMP31', 'CMPH']) {
    test(`[C] ${id}: both Compare charts, each run at elapsed time from its own start, at 1 s and at 5 s`, async ({ page }) => {
      const current = rowsOf(id);
      const baseline = rowsOf(id, 'baseline.jtl');
      await open(page, fixture(id));
      let diffs = await compareDiffs(page, current, baseline);
      await page.selectOption('#granularitySelect', '5000');
      await page.waitForTimeout(600);
      diffs = diffs.concat((await compareDiffs(page, current, baseline)).map((d) => '5 s view: ' + d));
      expect(diffs, show(diffs)).toEqual([]);
    });
  }

  for (const id of ['K1', 'K2']) {
    test(`[C] ${id}: the HTTP Timing Parts detail chart against k6's own CSV`, async ({ page }) => {
      await open(page, fixture(id), ['timingParts']);
      const diffs = await timingPartDiffs(page, path.join(ROOT, 'test-plans', 'run-data', id, 'results.csv.gz'));
      expect(diffs, show(diffs)).toEqual([]);
    });
  }
});

/* ================================================================== planted faults: every check must see its own */

test.describe('Planted faults: each check fails on a page that draws one thing wrong', () => {
  const rows = oracle.readJtl(E33_JTL);

  const pageFaults: { name: string; id: string; anchor: string; replacement: string; detail?: string[]; check: (p: Page) => Promise<string[]> }[] = [
    { name: 'unit-divisor', id: 'E33', anchor: "if (maxMs < 60000) return { divisor: 1000, suffix: 'sec', decimals: 1 };",
      replacement: "if (maxMs < 60000) return { divisor: 1, suffix: 'sec', decimals: 1 };",
      check: async (p) => { await tab(p, 'timeline'); return unitDiffs(p, 'response-time-chart', 7000); } },
    { name: 'unit-name', id: 'E33', anchor: "if (maxMs < 1000) return { divisor: 1, suffix: 'ms', decimals: 0 };\n    if (maxMs < 60000) return { divisor: 1000, suffix: 'sec', decimals: 1 };",
      replacement: "if (maxMs < 1000) return { divisor: 1, suffix: 'ms', decimals: 0 };\n    if (maxMs < 60000) return { divisor: 1000, suffix: 'ms', decimals: 1 };",
      check: async (p) => { await tab(p, 'timeline'); return unitDiffs(p, 'response-time-chart', 7000); } },
    { name: 'lines-a-second-late', id: 'E33', anchor: 'result.push([timestamps[i], values[i] == null ? null : values[i]]);',
      replacement: 'result.push([timestamps[i] + 1000, values[i] == null ? null : values[i]]);',
      check: async (p) => { await tab(p, 'timeline'); return timelineDiffs(p, rows, 'throughput-chart', 'throughput'); } },
    { name: 'heatmap-a-column-off', id: 'E33', anchor: 'heatData.push([ti, b, aggregated[b]]);', replacement: 'heatData.push([ti + 1, b, aggregated[b]]);',
      check: async (p) => { await tab(p, 'timeline'); return heatmapDiffs(p, rows, await zoneOf(p)); } },
    { name: 'bars-p95-drawn-from-p90', id: 'E33', anchor: "{ key: 'p95', label: 'P95', field: 'p95', color: '#fac858' }",
      replacement: "{ key: 'p95', label: 'P95', field: 'p90', color: '#fac858' }",
      check: async (p) => { await tab(p, 'timeline'); return barDiffs(p, rows, null); } },
    { name: 'detail-throughput-by-end-second', id: 'E33', detail: ['throughput'], anchor: "throughput:    { metrics: [{ key: 'throughput' }]",
      replacement: "throughput:    { metrics: [{ key: 'samples' }]",
      check: (p) => detailDiffs(p, rows, ['throughput']) },
    { name: 'error-dots-a-second-late', id: 'E33', anchor: 'samplerMap[er.sampler].push([er.timestamp, er.code]);',
      replacement: 'samplerMap[er.sampler].push([er.timestamp + 1000, er.code]);',
      check: async (p) => errorTimelineDiffs(p, rows, await zoneOf(p)) },
    { name: 'compare-a-second-late', id: 'CMP', anchor: 'if (values[i] != null) pairs.push([timestamps[i] - startTs, values[i]]);',
      replacement: 'if (values[i] != null) pairs.push([timestamps[i] - startTs + 1000, values[i]]);',
      /* both Compare charts must see it, each on its own */
      check: async (p) => {
        const d = await compareDiffs(p, rowsOf('CMP'), rowsOf('CMP', 'baseline.jtl'));
        return d.some((x) => x.startsWith('compare-rt-chart')) && d.some((x) => x.startsWith('compare-tp-chart')) ? d : [];
      } },
    { name: 'timing-parts-waiting-drawn-from-receiving', id: 'K2', detail: ['timingParts'],
      anchor: "{ key: 'waiting', name: TIMING_PART_LABEL.waiting, color: '#3b82f6' }",
      replacement: "{ key: 'receiving', name: TIMING_PART_LABEL.waiting, color: '#3b82f6' }",
      check: (p) => timingPartDiffs(p, path.join(ROOT, 'test-plans', 'run-data', 'K2', 'results.csv.gz')) },
  ];

  for (const f of pageFaults) {
    test(`[C] planted: ${f.name}`, async ({ page }, testInfo) => {
      const file = mutant(f.id, f.anchor, f.replacement, testInfo.outputPath('planted'), f.name);
      await open(page, file, f.detail);
      const diffs = await f.check(page);
      expect(diffs.length, `the check found nothing wrong with planted fault ${f.name}`).toBeGreaterThan(0);
    });
  }

  test('[C] planted: a Top 5 row\'s P95 written one ms low', async ({ page }, testInfo) => {
    const file = mutant('E33', '<span class="top-sampler-value">95% Line: 5000 ms</span>', '<span class="top-sampler-value">95% Line: 4999 ms</span>', testInfo.outputPath('planted'), 'top5-p95');
    await open(page, file);
    const top = await topFiveDiffs(page, rows, oracle.labelsOf(rows));
    expect(top.diffs.length).toBeGreaterThan(0);
  });

  test('[C] planted: drawn data shifted, scaled, cut or one value off, on every kind', async ({ page }) => {
    await open(page, fixture('E33'));
    await tab(page, 'timeline');
    const label = 'Export';
    const d = await drawn(page, '#throughput-chart');
    const s = seriesNamed(d, label)!;
    const tp = oracle.series(rows, label, 'throughput');
    const rt = oracle.series(rows, label, 'responseTime');
    const real = s.data as Point[];
    expect(seriesDiffs('real', real, tp, 1e-9)).toEqual([]);
    const shifted = real.map(([t, v]) => [t + 1000, v] as Point);
    const scaled = real.map(([t, v]) => [t, v == null ? v : v * 1000] as Point);
    const cut = real.filter(([, v]) => v != null).slice(1);
    const offByOne = real.map(([t, v], i) => [t, i === 3 && v != null ? v + 1 : v] as Point);
    for (const [name, pts] of [['shifted', shifted], ['scaled', scaled], ['cut', cut], ['one value off', offByOne]] as [string, Point[]][]) {
      expect(seriesDiffs(name, pts, tp, 1e-9).length, `throughput ${name}`).toBeGreaterThan(0);
    }
    /* a mean a hundredth off is outside the half-hundredth the payload's rounding allows */
    const d2 = await drawn(page, '#response-time-chart');
    const rtDrawn = seriesNamed(d2, label)!.data as Point[];
    expect(seriesDiffs('real mean', rtDrawn, rt, tolFor('responseTime'))).toEqual([]);
    expect(seriesDiffs('mean +0.01', rtDrawn.map(([t, v], i) => [t, i === 5 && v != null ? v + 0.01 : v] as Point), rt, tolFor('responseTime')).length).toBeGreaterThan(0);
  });
});
