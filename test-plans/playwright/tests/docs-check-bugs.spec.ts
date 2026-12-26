import { test, expect, Page } from '@playwright/test';
import { loadClean, switchTab } from './helpers';

/**
 * Product bugs the 2026-10-19 docs-vs-code check found: each was described as working in the
 * documentation, and each is pinned here against the behaviour the docs promise (PB1-PB10,
 * PB13, PB14 of tmp/PUBLIC-REPO-AND-DOCS-PLAN.md).
 */


async function evaluate<T>(page: Page, fn: () => T): Promise<T> {
  return page.evaluate(fn);
}

test.describe('Compare Apply keeps Java\'s regression rule [CMP]', () => {

  test('a removed sampler stays a regression after Apply, and What Changed names it as removed', async ({ page }) => {
    await loadClean(page, 'CMP');
    await switchTab(page, 'compare');
    const r = await evaluate(page, () => {
      const w = window as any;
      const diffs = w.globalChartData.comparisonDiffs;
      const template = diffs.find((d: any) => !d.isNew && !d.removed);
      diffs.push({ name: 'Gone sampler', isNew: false, removed: true, regression: true,
        baseSamples: template.currSamples, baseP95: template.currP95 });
      // Thresholds no measured change can cross, so the removed sampler is the only regression:
      // What Changed names the first 3 only, and CMP is a timer-driven run whose own regressions
      // vary (4 of them on 2026-11-25 pushed this row into "...and 2 more").
      for (const id of ['thP95', 'thErrorRate', 'thMean', 'thP99', 'thThroughput']) {
        (document.getElementById(id) as HTMLInputElement).value = '1000000000';
      }
      w.applyComparisonThresholds();
      const gone = diffs.find((d: any) => d.name === 'Gone sampler');
      return { regression: gone.regression, summary: document.getElementById('whatChangedContent')!.textContent };
    });
    expect(r.regression).toBe(true);
    expect(r.summary).toContain('Gone sampler (removed)');
    expect(r.summary).not.toContain('Gone sampler ( on the 95% Line)');
  });

  test('Apply judges by the exact changes, not by the rounded figures the page shows', async ({ page }) => {
    await loadClean(page, 'CMP');
    await switchTab(page, 'compare');
    const rows = await evaluate(page, () => {
      const w = window as any;
      const diffs = w.globalChartData.comparisonDiffs;
      const template = diffs.find((d: any) => !d.isNew && !d.removed);
      const same = { p95: 0, errorRate: 0, mean: 0, p99: 0, throughput: 0 };
      const add = (name: string, change: object, shown: object) => diffs.push(Object.assign({}, template, shown,
        { name, change: Object.assign({}, same, change), regression: false, crossed: [] }));
      add('just over the error limit', { errorRate: 2.004 }, { deltaErrorRate: 2 });
      add('on the error limit', { errorRate: 2 }, { deltaErrorRate: 2 });
      // 0.004 requests a second down to 0.002: both read 0 with two decimals
      add('half as fast', { throughput: -50 }, { currThroughput: 0, deltaThroughput: 0 });
      for (const [field, limit] of [['thP95', 10], ['thErrorRate', 2], ['thMean', -1], ['thP99', -1], ['thThroughput', 20]]) {
        (document.getElementById(String(field)) as HTMLInputElement).value = String(limit);
      }
      w.applyComparisonThresholds();
      return ['just over the error limit', 'on the error limit', 'half as fast'].map((name) => {
        const row = diffs.find((d: any) => d.name === name);
        return [row.regression, row.crossed.join(), w.regressionFigures(row)];
      });
    });
    expect(rows).toEqual([[true, 'errorRate', '+2.0 points Error %'], [false, '', ''], [true, 'throughput', '-50.0% Throughput']]);
  });

  test('Samples deltas are neutral, not red [CMP]', async ({ page }) => {
    await loadClean(page, 'CMP');
    await switchTab(page, 'compare');
    const html = await evaluate(page, () => (window as any).inlineDelta(25, '+25', 'neutral'));
    expect(html).toContain('delta-neutral');
    expect(html).not.toContain('delta-bad');
  });

  test('the Compare Σ Total line follows the Metric toggle [CMP]', async ({ page }) => {
    await loadClean(page, 'CMP');
    const r = await evaluate(page, () => {
      const w = window as any;
      w.samplerVisibility['Σ Total'] = true;
      const pick = (metric: string) => {
        const s = w.buildComparisonSeries(w.globalChartData, metric)
          .find((x: any) => x.name === 'Σ Total (Current)');
        return s ? JSON.stringify(s.data) : null;
      };
      return { mean: pick('responseTime'), p95: pick('p95') };
    });
    expect(r.mean).not.toBeNull();
    expect(r.p95).not.toBeNull();
    expect(r.p95).not.toBe(r.mean);
  });
});

test.describe('Filter bar and theme [E02]', () => {

  test('the Default preset leaves Σ Total off', async ({ page }) => {
    await loadClean(page, 'E02');
    const on = await evaluate(page, () => {
      const w = window as any;
      w.resetToDefaults();
      return w.samplerVisibility['Σ Total'];
    });
    expect(on).toBe(false);
  });

  test('a colorblind mode restored from storage says "(on)"', async ({ page }) => {
    await loadClean(page, 'E02');
    await page.evaluate(() => localStorage.setItem('wir_colorblindMode', 'true'));
    await page.reload();
    await expect(page.locator('#cbModeToggle')).toHaveAttribute('title', 'Colorblind mode (on)');
  });
});

test.describe('Samplers table [E02]', () => {

  test('after a column is dragged, unchecking it in the Columns menu hides that column', async ({ page }) => {
    await loadClean(page, 'E02');
    await switchTab(page, 'samplers');
    const hidden = await evaluate(page, () => {
      const w = window as any;
      const table = document.getElementById('samplerTable') as HTMLTableElement;
      const headers = () => Array.from(table.tHead!.rows[0].cells);
      const logicalOf = (th: HTMLTableCellElement, i: number) => th.getAttribute('data-col-id') ?? String(i);
      headers().forEach((th, i) => { if (th.getAttribute('data-col-id') == null) th.setAttribute('data-col-id', String(i)); });
      w.reorderColumns(table, 2, 5);
      const target = headers()[5];                     // logical column 2, now at position 5
      const logical = logicalOf(target, 5);
      w.setSamplerHiddenColumns({ [logical]: true });      // what the Columns menu does
      return headers().filter(th => th.style.display === 'none').map(th => th.getAttribute('data-col-id'));
    });
    expect(hidden).toEqual(['2']);
  });

  test('Show Hidden Rows restores a transaction child hidden with ×', async ({ page }) => {
    await loadClean(page, 'E02');
    await switchTab(page, 'samplers');
    await page.locator('#transactionChildrenBtn').click();          // children shown
    const name = await page.locator('#samplerTable tbody tr.transaction-child').first().getAttribute('data-sampler');
    const child = page.locator(`#samplerTable tbody tr[data-sampler="${name}"]`);
    await expect(child).toBeVisible();
    await child.locator('.wir-row-hide').click();
    await expect(child).toBeHidden();
    await page.locator('#samplerTable-show-hidden').click();
    await expect(child).toBeVisible();
  });
});

test.describe('Errors tab [E05]', () => {

  test('Error Breakdown Fullscreen enlarges both of its charts, and Exit restores them', async ({ page }) => {
    await loadClean(page, 'E05');
    await switchTab(page, 'errors');
    const section = page.locator('section[data-chart-id="error-breakdown"]');
    const btn = section.locator('.chart-fullscreen-btn');
    await btn.click();
    await expect(section).toHaveClass(/chart-fullscreen/);
    await expect(btn).toHaveText('Exit Fullscreen');
    expect(await page.locator('#error-by-type-chart').evaluate(e => (e as HTMLElement).style.height)).toContain('100vh');
    await btn.click();
    await expect(section).not.toHaveClass(/chart-fullscreen/);
    expect(await page.locator('#error-by-sampler-chart').evaluate(e => (e as HTMLElement).style.height)).toBe('300px');
  });

  test('the Error Details ellipsis truncates Message, not Class', async ({ page }) => {
    await loadClean(page, 'E05');
    await switchTab(page, 'errors');
    const r = await page.locator('#errorDetailsTable tbody tr').first().evaluate(row => {
      const cells = (row as HTMLTableRowElement).cells;
      return { cls: getComputedStyle(cells[3]).textOverflow, msg: getComputedStyle(cells[4]).textOverflow };
    });
    expect(r.msg).toBe('ellipsis');
    expect(r.cls).not.toBe('ellipsis');
  });
});

test.describe('Copy that used to say what the code does not [E25]', () => {

  test('Copy Summary copies the 95% and 99% Line labels without the verdict badge', async ({ page }) => {
    await loadClean(page, 'E25');
    // Only a rule on the whole run draws the badge, and no fixture has one: it is put in here, as report.html writes it.
    // The first copy is of a badge the page does not know as one, so it shows that the check sees a verdict that is kept.
    const copyWithBadge = (cls: string) => page.evaluate((c: string) => {
      document.querySelectorAll('.badge-put-in').forEach((b) => b.remove());
      const labels = Array.from(document.querySelectorAll('#tab-summary .card-label'))
        .filter((l) => /^9[59]% Line, whole run/.test(l.textContent!.trim()));
      labels.forEach((l) => l.insertAdjacentHTML('beforeend', `<span class="badge-put-in ${c}">FAIL</span>`));
      let copied = '';
      (window as any).fallbackCopyText = (t: string) => { copied = t; };
      Object.defineProperty(navigator, 'clipboard', { value: undefined, configurable: true });
      (window as any).copySummaryAsHtml();
      return { badges: labels.length, copied };
    }, cls);
    const verdict = /9[59]% Line, whole run\s*(PASS|WARN|FAIL)/g;
    const kept = await copyWithBadge('no-badge-of-the-page');
    expect(kept.copied.match(verdict), 'a verdict that is kept is seen on both').toHaveLength(2);
    const html = await copyWithBadge('assert-badge-mini assert-badge-inline');
    expect(html.badges).toBe(2);
    expect(html.copied).toContain('95% Line, whole run');
    expect(html.copied).toContain('99% Line, whole run');
    expect(html.copied).not.toMatch(verdict);
  });

  test('the shipped page no longer says "nothing is hidden" or "drop it next to the JTL"', async ({ page }) => {
    await loadClean(page, 'E25');
    const src = await page.content();
    expect(src).not.toContain('nothing is hidden');
    expect(src).not.toContain('drop it next to the JTL');
    expect(src).toContain('received KB/sec and apdex seed as');
  });
});
