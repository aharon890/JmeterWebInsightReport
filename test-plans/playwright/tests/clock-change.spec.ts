import { test, expect, type Page } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';
import { pathToFileURL } from 'url';
import { getReportPath } from './helpers';

/**
 * The page over a daylight-saving change (M-WIR-COMPATIBILITY-01).
 *
 * E37 is a four-minute run built in New York's zone in whose middle the clocks go back: 2026-11-01 05:58:00 to
 * 06:02:00 UTC, on the wall 01:58:00 to 01:59:59 (EDT) and then 01:00:00 to 01:01:59 (EST). FEATURES.md, "Numbers and
 * times: the same for every reader": each time is written in the zone of the machine that built the report. So every
 * time here is worked out from the instant by hand arithmetic, four hours behind UTC before the change and five after
 * it, never by a time zone library: a page clock that keeps the offset of the run's start is an hour off from the
 * middle of this run on, and no other fixture crosses a change. The reader is in Tokyo, whose clocks never change.
 */

test.use({ timezoneId: 'Asia/Tokyo', locale: 'de-DE' });
test.describe.configure({ timeout: 90000 });

const CHANGE = Date.parse('2026-11-01T06:00:00Z');
const START = CHANGE - 120000;
const HOUR = 3600000;
const wall = (ms: number) => new Date(ms - (ms < CHANGE ? 4 : 5) * HOUR).toISOString().replace('T', ' ').slice(0, 19);
const E37 = () => getReportPath('E37');
const INPUTS = path.resolve(__dirname, '..', '..', '..', 'test-results', 'E37-inputs');

/** Each tab, and the time charts on it that this run draws. */
const CHARTS: Array<[string, string[]]> = [
  ['summary', ['summary-response-time-chart']],
  ['timeline', ['response-time-chart', 'throughput-chart', 'error-rate-chart']],
  ['errors', ['error-timeline-chart']],
];

async function open(page: Page, file: string): Promise<void> {
  await page.goto(pathToFileURL(file).href, { waitUntil: 'load' });
  await page.waitForFunction(() => (window as any).globalChartData && (window as any).echarts, null, { timeout: 30000 });
}
async function tab(page: Page, name: string): Promise<void> {
  await page.click(`.tab-btn[data-tab="${name}"]`);
  await expect(page.locator(`#tab-${name}`)).toBeVisible();
}

type Tick = { at: number; label: string };
/** The labels of every time axis drawn under `selector` (a chart, or a tab), each with its instant. */
async function ticks(page: Page, selector: string): Promise<Tick[]> {
  return page.evaluate((sel) => {
    const out: any[] = [];
    document.querySelectorAll(sel).forEach((el) => {
      const inst = (window as any).echarts.getInstanceByDom(el);
      if (!inst || !(el as HTMLElement).offsetParent) return;
      inst.getModel().eachComponent('xAxis', (m: any) => {
        if (m.axis && m.axis.type === 'time') m.axis.getViewLabels().forEach((l: any) => out.push({ at: l.tickValue, label: l.formattedLabel }));
      });
    });
    return out;
  }, selector);
}

function tickDiffs(what: string, got: Tick[]): string[] {
  const d: string[] = [];
  for (const t of got) {
    const want = wall(t.at).slice(11, 11 + t.label.length);
    if (!/^\d\d:\d\d(:\d\d)?$/.test(t.label) || t.label !== want) d.push(`${what}: ${new Date(t.at).toISOString()} is written ${t.label}, the clock on the wall read ${want}`);
  }
  if (!got.some((t) => t.at < CHANGE) || !got.some((t) => t.at >= CHANGE)) d.push(`${what}: its ${got.length} labels are not on both sides of the change`);
  return d;
}

/** Every axis label of every time chart against the wall clock, on both sides of the change. */
async function axisDiffs(page: Page, file: string): Promise<string[]> {
  const d: string[] = [];
  await open(page, file);
  for (const [name, ids] of CHARTS) {
    await tab(page, name);
    for (const id of ids) {
      await expect.poll(async () => (await ticks(page, `#${id}`)).length, { message: id }).toBeGreaterThan(1);
      d.push(...tickDiffs(id, await ticks(page, `#${id}`)));
    }
  }
  return d;
}

/** The tooltip a second before the change, at it and a second after it. */
async function tooltipDiffs(page: Page, file: string): Promise<string[]> {
  const d: string[] = [];
  await open(page, file);
  for (const [name, ids] of CHARTS.slice(0, 2)) {
    await tab(page, name);
    for (const id of ids) {
      await expect.poll(async () => (await ticks(page, `#${id}`)).length, { message: id }).toBeGreaterThan(1);
      for (const at of [CHANGE - 1000, CHANGE, CHANGE + 1000]) {
        const shown = await page.evaluate(({ id, at }) => {
          const inst = (window as any).echarts.getInstanceByDom(document.getElementById(id)!);
          const series = inst.getOption().series;
          // a point with no neighbour is { value, symbol }, for its dot (F-195)
          const has = (point: any) => { const p = point && point.value ? point.value : point; return Array.isArray(p) && p[0] === at && p[1] != null; };
          const s = series.findIndex((x: any) => Array.isArray(x.data) && x.data.some(has));
          if (s < 0) return false;
          inst.dispatchAction({ type: 'showTip', seriesIndex: s, dataIndex: series[s].data.findIndex(has) });
          return true;
        }, { id, at });
        if (!shown) { d.push(`${id} has no point at ${new Date(at).toISOString()}`); continue; }
        await page.waitForTimeout(150);
        const got = await page.evaluate((id) => {
          const tips = Array.from(document.getElementById(id)!.querySelectorAll('div')).filter((x) => /z-index:\s*9999999/.test(x.getAttribute('style') || ''));
          return tips.length ? (tips[tips.length - 1] as HTMLElement).innerText.slice(0, 8) : '(no tooltip)';
        }, id);
        const want = wall(at).slice(11);
        if (got !== want) d.push(`${id}: the tooltip at ${new Date(at).toISOString()} reads ${got}, the clock on the wall read ${want}`);
      }
    }
  }
  return d;
}

test.describe('A run across the hour the clocks go back (E37)', () => {
  test('[R][WIR-W91-001] every axis label reads the wall clock on both sides of the change', async ({ page }) => {
    expect((await axisDiffs(page, E37())).join('\n')).toBe('');
  });

  test('[R][WIR-W91-002] the tooltips read 01:59:59, then 01:00:00', async ({ page }) => {
    expect((await tooltipDiffs(page, E37())).join('\n')).toBe('');
  });

  test('[R][WIR-W91-003] Time Range reads the wall clock, and the run is four minutes long', async ({ page }) => {
    await open(page, E37());
    const last = await page.evaluate(() => { const t = (window as any).globalChartData.timestamps; return t[t.length - 1]; });
    expect(await page.inputValue('#timeRangeStart')).toBe('2026-11-01 01:58:00');
    expect(last).toBeGreaterThan(CHANGE);
    expect(await page.inputValue('#timeRangeEnd')).toBe(wall(last));
    // Counted in instants, where the wall clock went from 01:58 to 01:02
    const json = JSON.parse(fs.readFileSync(E37().replace(/\.html$/, '.json'), 'utf8'));
    expect(json.window.startMillis).toBe(START);
    expect(json.window.endMillis - START).toBeGreaterThanOrEqual(239000);
    expect(json.window.endMillis - START).toBeLessThan(242000);
  });

  test('[R][WIR-W91-004] no second is lost and none is drawn twice', async ({ page }) => {
    await open(page, E37());
    await tab(page, 'timeline');
    await page.selectOption('#granularitySelect', '1000');
    await page.waitForTimeout(400);
    // A point sits at the second a request ended in; the seconds are read from the results file
    const rows = fs.readFileSync(path.join(INPUTS, 'run.jtl'), 'utf8').trim().split('\n').slice(1).map((r) => r.split(','));
    for (const sampler of ['LIST items', 'insert ITEM', 'GET /api/invoice/{id}']) {
      const want = Array.from(new Set(rows.filter((r) => r[2] === sampler)
        .map((r) => Math.floor((Number(r[0]) + Number(r[1])) / 1000) * 1000))).sort((a, b) => a - b);
      const got: number[] = await page.evaluate((name) => {
        const inst = (window as any).echarts.getInstanceByDom(document.getElementById('response-time-chart')!);
        const s = inst.getOption().series.find((x: any) => x.name === name);
        return s ? s.data.filter((p: any) => p[1] != null).map((p: any) => p[0]) : [];
      }, sampler);
      expect(want.length).toBeGreaterThan(200);
      expect(got, sampler).toEqual(want);
    }
  });

  test('[R][WIR-W91-005] Error Details sorted by Time follows what happened, not the clock\'s digits', async ({ page }) => {
    await open(page, E37());
    await tab(page, 'errors');
    const seen: string[] = [];
    for (let click = 0; click < 3; click++) {
      await page.click('#errorDetailsTable thead th[data-col-id="time"]');
      await page.waitForTimeout(200);
      const rows = await page.locator('#errorDetailsTable tbody tr.error-row-main').evaluateAll((trs) =>
        trs.map((tr) => ({ at: Number(tr.getAttribute('data-time')), text: (tr.querySelector('td')!.textContent || '').trim() })));
      expect(rows.length).toBe(17);
      for (const r of rows) expect(r.text).toBe(wall(r.at).slice(11) + '.000');
      const at = rows.map((r) => r.at), rising = (a: number[]) => a.every((x, i) => i === 0 || a[i - 1] <= x);
      seen.push(rising(at) ? 'rising' : rising(at.slice().reverse()) ? 'falling' : 'neither: ' + rows.map((r) => r.text).join(' '));
    }
    expect(seen.filter((s) => s.startsWith('neither'))).toEqual([]);
    expect(seen).toContain('rising');
    expect(seen).toContain('falling');
  });

  test('[R][WIR-W91-006] the Server tab\'s charts read the same wall clock', async ({ page }) => {
    await open(page, E37());
    await tab(page, 'server');
    await page.evaluate(() => (window as any).WIR.serverKpis.expandAll());
    await expect.poll(async () => (await ticks(page, '#tab-server [_echarts_instance_]')).length).toBeGreaterThan(4);
    expect(tickDiffs('server', await ticks(page, '#tab-server [_echarts_instance_]'))).toEqual([]);
  });

  // The checks above must see the faults they are for: the page with one line of its script changed
  for (const f of [
    { name: 'the clock keeps the offset of the run\'s start', anchor: 'if (zone) format = new Intl.DateTimeFormat(', to: 'if (false) format = new Intl.DateTimeFormat(' },
    { name: 'the clock is the reader\'s', anchor: 'Object.assign({ timeZone: zone }, options)', to: 'options' },
  ]) {
    test(`[R][WIR-W91-007] planted: ${f.name}, and the axis and tooltip checks fail`, async ({ page }, info) => {
      const parts = fs.readFileSync(E37(), 'utf8').split(f.anchor);
      expect(parts.length, 'the anchor is in the page once').toBe(2);
      const file = info.outputPath('planted.html');
      fs.writeFileSync(file, parts.join(f.to));
      expect((await axisDiffs(page, file)).length).toBeGreaterThan(0);
      expect((await tooltipDiffs(page, file)).length).toBeGreaterThan(0);
    });
  }
});
