import { test, expect } from '@playwright/test';
import type { Page } from '@playwright/test';
import { loadClean, switchTab } from './helpers';

/**
 * A chart's hover box, read as a reader sees it: which rows are on the screen, under nothing else.
 *
 * With many samplers the first rows stood above the window and the linked charts' boxes covered the rest (F-742); in
 * Fullscreen the boxes of the charts behind lay over the chart's own (F-738); after a turn of the wheel with the mouse at
 * rest the box showed a later moment's values (F-723). Which instant a linked chart is pointed at is the Node tier's
 * (charts-linked-by-time.test.js).
 */

const TIMELINE = ['response-time-chart', 'throughput-chart', 'error-rate-chart', 'bytes-throughput-chart'];

/** The report with `count` samplers more, each a copy of its first one, every chart drawn anew. The first one did not run in
 *  every second, and a box leaves such a request out: the copies have a value in each, so the box is as long everywhere. */
async function withSamplers(page: Page, count: number): Promise<void> {
  await page.evaluate((n) => {
    const w = window as any;
    const d = w.globalChartData;
    const from = d.samplers[0].name;
    const filled = (v: any): any => Array.isArray(v) && v.length === d.timestamps.length
      ? v.map((x: any) => (x == null ? v.find((y: any) => y != null) : x))
      : v && typeof v === 'object' && !Array.isArray(v) ? Object.fromEntries(Object.entries(v).map(([k, x]) => [k, filled(x)])) : v;
    const everySecond = filled(d.perSamplerSeries[from]);
    for (let i = 1; i <= n; i++) {
      const name = String(i).padStart(3, '0') + ' Request';
      d.samplers.push({ ...d.samplers[0], name });
      d.perSamplerSeries[name] = everySecond;
      if (d.heatmapData && d.heatmapData.perSampler) d.heatmapData.perSampler[name] = d.heatmapData.perSampler[from];
      if (d.baseline && d.baseline.perSamplerSeries) d.baseline.perSamplerSeries[name] = d.baseline.perSamplerSeries[from];
      w.samplerVisibility[name] = true;
    }
    w.refreshAllCharts();
  }, count);
  await page.waitForTimeout(500);
}

/** The mouse at a share of a chart's width and height, there by two steps, and the box's slide (0.4 s) over. */
async function pointAt(page: Page, id: string, across: number, down: number): Promise<void> {
  const box = (await page.locator('#' + id).boundingBox())!;
  await page.mouse.move(box.x + box.width * across - 3, box.y + box.height * down);
  await page.mouse.move(box.x + box.width * across, box.y + box.height * down);
  await page.waitForTimeout(700);
}

type Box = { chart: string; text: string; top: number; bottom: number; left: number; right: number; scrolls: boolean;
  chartTop: number; chartBottom: number; covered: number };

/** Every hover box shown, with the chart it is in and how many of its visible lines lie under something else. */
async function boxes(page: Page): Promise<Box[]> {
  return page.evaluate(() => {
    const shown = (Array.from(document.querySelectorAll('[_echarts_instance_] > div')) as HTMLElement[])
      .filter((d) => /z-index:\s*9999999/.test(d.getAttribute('style') || '') && getComputedStyle(d).visibility !== 'hidden'
        && Number(getComputedStyle(d).opacity) > 0 && d.offsetParent !== null && d.textContent);
    // elementFromPoint looks through a box that lets the mouse through, so for the count none does
    const was = shown.map((el) => el.style.pointerEvents);
    shown.forEach((el) => { el.style.pointerEvents = 'auto'; });
    const seen = shown.map((el) => {
      const r = el.getBoundingClientRect();
      const c = el.parentElement!.getBoundingClientRect();
      let covered = 0;
      for (let y = Math.max(r.top, 0) + 8; y < Math.min(r.bottom - 2, window.innerHeight); y += 18) {
        const top = document.elementFromPoint(r.left + r.width / 2, y);
        if (top && top !== el && !el.contains(top)) covered++;
      }
      return { chart: el.parentElement!.id, text: el.innerText, top: r.top, bottom: r.bottom, left: r.left, right: r.right,
        scrolls: el.scrollHeight > el.clientHeight + 1, chartTop: c.top, chartBottom: c.bottom, covered };
    });
    shown.forEach((el, i) => { el.style.pointerEvents = was[i]; });
    return seen;
  });
}
const own = (all: Box[], id: string) => all.find((b) => b.chart === id);

test.describe('F-742: with many samplers', () => {
  for (const count of [6, 18, 38]) {
    test(`${count} more: every box on the Timeline is inside its chart, covered by nothing, and every line of it can be read`, async ({ page }) => {
      await page.setViewportSize({ width: 1280, height: 800 });
      await loadClean(page, 'E02');
      await switchTab(page, 'timeline');
      await withSamplers(page, count);
      for (const id of TIMELINE) {
        await page.locator('#' + id).evaluate((el) => el.scrollIntoView({ block: 'center' }));
        await pointAt(page, id, 0.4, 0.5);
        const all = await boxes(page);
        expect(own(all, id), `${id} shows its box`).toBeTruthy();
        for (const b of all) {
          expect(b.top, `${b.chart}: the first line`).toBeGreaterThanOrEqual(b.chartTop - 1);
          expect(b.bottom, `${b.chart}: the last line`).toBeLessThanOrEqual(b.chartBottom + 1);
          expect(b.covered, `${b.chart}: lines under something else`).toBe(0);
        }
      }
    });
  }

  test('a list too long for its chart scrolls with Shift and the wheel, says so, starts at its top at another time, and lets the mouse through', async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 800 });
    await loadClean(page, 'E02');
    await switchTab(page, 'timeline');
    const mouse = () => page.evaluate((sel) => {
      const b = document.querySelector(sel) as HTMLElement;
      return { takes: getComputedStyle(b).pointerEvents, at: b.scrollTop, scrolls: b.scrollHeight > b.clientHeight + 1,
        cutSideways: b.scrollWidth > b.clientWidth + 1, says: getComputedStyle(b, '::after').content };
    }, '#response-time-chart > .wir-hover-box');
    await page.locator('#response-time-chart').evaluate((el) => el.scrollIntoView({ block: 'center' }));
    await pointAt(page, 'response-time-chart', 0.4, 0.5);
    expect(await mouse(), 'a few samplers').toEqual({ takes: 'none', at: 0, scrolls: false, cutSideways: false, says: 'none' });

    await withSamplers(page, 38);
    await pointAt(page, 'response-time-chart', 0.4, 0.5);
    expect(await mouse(), '38 more').toEqual({ takes: 'none', at: 0, scrolls: true, cutSideways: false, says: '"Shift + wheel scrolls this list"' });
    const zoom = () => page.evaluate(() => (window as any).echarts.getInstanceByDom(document.getElementById('response-time-chart')).getOption().dataZoom[0].end);
    const before = await zoom();
    const scrolled = await page.evaluate(() => window.scrollY);
    await page.keyboard.down('Shift');
    for (let i = 0; i < 12; i++) await page.mouse.wheel(0, 200);
    await page.keyboard.up('Shift');
    await page.waitForTimeout(300);
    const end = await page.evaluate(() => {
      const b = document.querySelector('#response-time-chart > .wir-hover-box') as HTMLElement;
      return { last: Math.round(b.scrollHeight - b.clientHeight - b.scrollTop), page: window.scrollY };
    });
    expect(end.last, 'px left under the last line').toBeLessThanOrEqual(1);
    expect(end.page, 'the page scrolled along').toBe(scrolled);
    expect(await zoom(), 'Shift and the wheel zoomed the chart').toBe(before);
    const plot = (await page.locator('#response-time-chart').boundingBox())!;
    await page.mouse.move(plot.x + plot.width * 0.4, plot.y + plot.height * 0.5 + 1); // up or down: the same time
    await page.waitForTimeout(500);
    expect(await page.evaluate(() => {
      const b = document.querySelector('#response-time-chart > .wir-hover-box') as HTMLElement;
      return Math.round(b.scrollHeight - b.clientHeight - b.scrollTop);
    }), 'px left under the last line after a small movement').toBeLessThanOrEqual(1);

    await pointAt(page, 'response-time-chart', 0.2, 0.5);
    expect((await mouse()).at, 'the list at another time').toBe(0);
  });

  // A long box took the mouse: a hand moving on at an ordinary speed ran into it, and it kept the time it had
  for (const [way, from] of [['right', 0.35], ['left', 0.85]] as const) {
    test(`a hand moving ${way} over the chart gets the box of the time it stops at, however long the list is`, async ({ page }) => {
      await page.setViewportSize({ width: 1280, height: 800 });
      await loadClean(page, 'E02');
      await switchTab(page, 'timeline');
      await withSamplers(page, 38);
      await page.locator('#response-time-chart').evaluate((el) => el.scrollIntoView({ block: 'center' }));
      const time = async () => own(await boxes(page), 'response-time-chart')?.text.trim().split('\n')[0];
      await pointAt(page, 'response-time-chart', 0.6, 0.5);
      const there = await time();
      expect(there, 'the box of the point').toMatch(/^\d\d:\d\d:\d\d/);
      await page.mouse.move(2, 2);
      await page.waitForTimeout(700);
      await pointAt(page, 'response-time-chart', from, 0.5);
      expect(await time(), 'where the hand starts').not.toBe(there);
      const chart = (await page.locator('#response-time-chart').boundingBox())!;
      for (let i = 1; i <= 20; i++) {
        await page.mouse.move(chart.x + chart.width * (from + (0.6 - from) * i / 20), chart.y + chart.height * 0.5);
        await page.waitForTimeout(15);
      }
      await page.waitForTimeout(700);
      expect(await time(), 'where it stops').toBe(there);
    });
  }

  test('the Server tab: 20 instances, the box inside its chart and the window, and the board does not cut it', async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 800 });
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    const key = await page.evaluate(() => { const k = (window as any).WIR.serverKpis._keyOf('many-instances'); (window as any).WIR.serverKpis.toggle(k); return k; });
    await expect(page.locator('#serverChart-' + key + ' canvas').first()).toBeVisible();
    await page.locator('#serverChart-' + key).evaluate((el) => el.scrollIntoView({ block: 'center' }));
    const plot = (await page.locator('#serverChart-' + key).boundingBox())!;
    await page.mouse.move(plot.x + plot.width * 0.5 - 3, plot.y + plot.height * 0.8);
    await page.mouse.move(plot.x + plot.width * 0.5, plot.y + plot.height * 0.8);
    await page.waitForTimeout(700);
    const box = await page.evaluate(() => Array.from(document.querySelectorAll('body > .wir-hover-box')).map((d) => {
      const r = d.getBoundingClientRect();
      return { top: r.top, bottom: r.bottom, left: r.left, right: r.right, shown: getComputedStyle(d).visibility !== 'hidden', text: (d as HTMLElement).innerText };
    }).filter((b) => b.shown && b.text)[0]);
    expect(box, 'the row\'s box').toBeTruthy();
    expect(box.top, 'over the top of its chart').toBeGreaterThanOrEqual(Math.max(0, Math.floor(plot.y)));
    expect(box.bottom, 'under the foot of its chart').toBeLessThanOrEqual(Math.min(800, Math.ceil(plot.y + plot.height)));
    expect(box.left).toBeGreaterThanOrEqual(0);
    expect(box.right).toBeLessThanOrEqual(1280);
  });
});

test.describe('F-755: a Server chart with long names', () => {
  for (const width of [1024, 1280]) {
    test(`at ${width} px its box is inside the window, wherever the mouse is on the chart`, async ({ page }) => {
      await page.setViewportSize({ width, height: 800 });
      await loadClean(page, 'E26');
      await switchTab(page, 'server');
      const key = await page.evaluate(() => {
        const w = window as any;
        const d = JSON.parse(JSON.stringify(w.chartData));
        const kpi = d.serverKpis.find((k: any) => k.id === 'cpu-headroom');
        d.serverMetrics.series.find((s: any) => s.query === kpi.query).instances
          .forEach((inst: any, i: number) => { inst.labels = { pod: 'checkout-service-with-a-long-name-' + 'x'.repeat(30) + '-' + i }; });
        w.WIR.serverKpis.init(d);
        const k = w.WIR.serverKpis._keyOf('cpu-headroom');
        w.WIR.serverKpis.toggle(k);
        return k;
      });
      await expect(page.locator('#serverChart-' + key + ' canvas').first()).toBeVisible();
      await page.locator('#serverChart-' + key).evaluate((el) => el.scrollIntoView({ block: 'center' }));
      const plot = (await page.locator('#serverChart-' + key).boundingBox())!;
      let seen = 0;
      for (let step = 1; step < 16; step++) {
        await page.mouse.move(plot.x + (plot.width * step) / 16, plot.y + plot.height * 0.45);
        await page.waitForTimeout(600);
        const box = await page.evaluate(() => (Array.from(document.querySelectorAll('body > .wir-hover-box')) as HTMLElement[])
          .filter((d) => getComputedStyle(d).visibility !== 'hidden' && Number(getComputedStyle(d).opacity) > 0 && /checkout-service/.test(d.innerText))
          .map((d) => { const r = d.getBoundingClientRect(); return { left: r.left, right: r.right }; })[0]);
        if (!box) continue;   // the axis' own margin
        seen++;
        expect(box.left, `${step} sixteenths across: the start of the names`).toBeGreaterThanOrEqual(0);
        expect(box.right, `${step} sixteenths across`).toBeLessThanOrEqual(width);
      }
      expect(seen, 'places at which the box was read').toBeGreaterThan(8);
    });
  }
});

test.describe('F-723: a zoom with the mouse at rest', () => {
  /** The time each chart's box begins with (the run's own time may follow it in brackets), and the time of the point nearest
   *  to the mouse. */
  const read = (page: Page, x: number) => page.evaluate((px) => {
    const w = window as any;
    const chart = w.echarts.getInstanceByDom(document.getElementById('response-time-chart'));
    const at = chart.convertFromPixel({ xAxisIndex: 0 }, px);
    const [from, to] = chart.getModel().getComponent('dataZoom', 0).getValueRange();
    const near = w.globalChartData.timestamps.filter((t: number) => t >= from && t <= to)
      .reduce((a: number, b: number) => (Math.abs(b - at) < Math.abs(a - at) ? b : a));
    const time = (id: string) => {
      const box = document.querySelector('#' + id + ' > .wir-hover-box') as HTMLElement | null;
      return box && getComputedStyle(box).visibility !== 'hidden' ? box.innerText.trim().split(/\s/)[0] : 'no box';
    };
    return { under: w.formatTime(new Date(near)), own: time('response-time-chart'), linked: time('throughput-chart') };
  }, x);

  for (const across of [0.35, 0.5, 0.7]) {
    test(`the box, and the linked chart's, name the time under the mouse at ${across} of the width`, async ({ page }) => {
      await page.setViewportSize({ width: 1280, height: 1100 });
      await loadClean(page, 'E02');
      await switchTab(page, 'timeline');
      const box = (await page.locator('#response-time-chart').boundingBox())!;
      const x = Math.round(box.width * across);
      await page.mouse.move(box.x + x - 3, box.y + box.height * 0.45);
      await page.mouse.move(box.x + x, box.y + box.height * 0.45);
      await page.waitForTimeout(700);
      const before = await read(page, x);
      expect(before.own).toBe(before.under);
      for (let turn = 0; turn < 3; turn++) {
        await page.mouse.wheel(0, -300);
        await page.waitForTimeout(700);
        const after = await read(page, x);
        expect(after.own, `the box after ${turn + 1} turns`).toBe(after.under);
        expect(after.linked, `the linked box after ${turn + 1} turns`).toBe(after.under);
      }
    });
  }
});

test('F-723: a drag of a zoomed chart goes through without an error, and the box is back when the button is let go', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.setViewportSize({ width: 1280, height: 1100 });
  await loadClean(page, 'E02');
  await switchTab(page, 'timeline');
  await pointAt(page, 'response-time-chart', 0.5, 0.45);
  for (let turn = 0; turn < 3; turn++) { await page.mouse.wheel(0, -300); await page.waitForTimeout(300); }
  const start = () => page.evaluate(() => (window as any).echarts.getInstanceByDom(document.getElementById('response-time-chart')).getModel().getComponent('dataZoom', 0).getValueRange()[0]);
  const before = await start();
  const chart = (await page.locator('#response-time-chart').boundingBox())!;
  const y = chart.y + chart.height * 0.45;
  await page.mouse.move(chart.x + chart.width * 0.5, y);
  await page.mouse.down();
  for (let i = 1; i <= 8; i++) { await page.mouse.move(chart.x + chart.width * 0.5 + i * 8, y); await page.waitForTimeout(40); }
  await page.mouse.up();
  await page.waitForTimeout(700);
  expect(await start(), 'the drag moved the part shown').toBeLessThan(before);
  const shown = (await boxes(page)).map((b) => b.chart);
  expect(shown).toContain('response-time-chart');
  expect(shown, 'the linked chart').toContain('throughput-chart');
  expect(errors).toEqual([]);
});

test.describe('F-738: a chart in Fullscreen', () => {
  for (const id of ['response-time-chart', 'throughput-chart']) {
    test(`${id}: its own box is under no other chart's`, async ({ page }) => {
      await page.setViewportSize({ width: 1280, height: 800 });
      await loadClean(page, 'E02');
      await switchTab(page, 'timeline');
      await withSamplers(page, 12);
      await page.locator('#' + id).evaluate((el) => el.scrollIntoView({ block: 'center' }));
      await page.locator(`.timeline-chart-section[data-chart-id="${id}"] .chart-fullscreen-btn`).click();
      await page.waitForTimeout(400);
      for (const down of [0.25, 0.45, 0.7]) {
        await pointAt(page, id, 0.4, down);
        const seen = own(await boxes(page), id);
        expect(seen, `the chart's own box at ${down} of its height`).toBeTruthy();
        expect(seen!.covered, `lines of it under another chart's box at ${down}`).toBe(0);
      }
    });
  }
});
