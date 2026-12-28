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

/** The report with `count` samplers more, each a copy of its first one, every chart drawn anew. */
async function withSamplers(page: Page, count: number): Promise<void> {
  await page.evaluate((n) => {
    const w = window as any;
    const d = w.globalChartData;
    const from = d.samplers[0].name;
    for (let i = 1; i <= n; i++) {
      const name = String(i).padStart(3, '0') + ' Request';
      d.samplers.push({ ...d.samplers[0], name });
      d.perSamplerSeries[name] = d.perSamplerSeries[from];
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
      for (let y = Math.max(r.top, 0) + 8; y < Math.min(r.bottom, window.innerHeight); y += 18) {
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
