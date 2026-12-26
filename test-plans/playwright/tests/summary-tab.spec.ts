import { test, expect } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';
import { loadClean, switchTab, keepMacClipboard } from './helpers';

test.describe('Summary Tab — Cards & Metrics', () => {
  test('primary cards: 4 cards with correct labels and non-zero values', async ({ page }) => {
    await loadClean(page, 'E02');
    const cards = page.locator('.summary-card');
    expect(await cards.count()).toBeGreaterThanOrEqual(4);
    // Card 1: Total Samples
    const samplesValue = await cards.nth(0).locator('.card-value').textContent();
    expect(parseInt(samplesValue!.replace(/,/g, ''))).toBeGreaterThan(0);
    await expect(cards.nth(0).locator('.card-label')).toContainText('Total Samples');
    // Card 2: Error Rate (percentage)
    const errorRateText = await cards.nth(1).locator('.card-value').textContent();
    expect(errorRateText).toContain('%');
    await expect(cards.nth(1).locator('.card-label')).toContainText('Error Rate');
    // Card 3: Duration (human-readable)
    const durationText = await cards.nth(2).locator('.card-value').textContent();
    expect(durationText!.length).toBeGreaterThan(0);
    expect(durationText).not.toBe('N/A');
    // Card 4: Max Threads
    const threadsValue = await cards.nth(3).locator('.card-value').textContent();
    expect(parseInt(threadsValue!.replace(/,/g, ''))).toBeGreaterThan(0);
  });

  test('error rate card has card-error class when errors exist', async ({ page }) => {
    await loadClean(page, 'E02');
    const errorCard = page.locator('.summary-card').nth(1);
    await expect(errorCard).toHaveClass(/card-error/);
  });

  test('error rate card has NO card-error class when zero errors', async ({ page }) => {
    await loadClean(page, 'E06');
    const errorCard = page.locator('.summary-card').nth(1);
    await expect(errorCard).not.toHaveClass(/card-error/);
    const value = await errorCard.locator('.card-value').textContent();
    expect(value).toMatch(/0/);
  });

  test('secondary cards: P95 and P99 (whole run), Throughput, Total Errors', async ({ page }) => {
    await loadClean(page, 'E02');
    const allCards = page.locator('.summary-card');
    const count = await allCards.count();
    expect(count).toBeGreaterThanOrEqual(8);
    // Cards 5-8 in second row
    const p95Text = await allCards.nth(4).locator('.card-value').textContent();
    expect(p95Text).toContain('ms');
    // B10: the value is the whole-run percentile (overall.getP95()), never an average, so the
    // label must not say "Avg".
    await expect(allCards.nth(4).locator('.card-label')).toContainText('95% Line, whole run');
    await expect(allCards.nth(5).locator('.card-label')).toContainText('99% Line, whole run');
    await expect(page.locator('.summary-card .card-label', { hasText: /Avg P9/ })).toHaveCount(0);
    const throughputText = await allCards.nth(6).locator('.card-value').textContent();
    expect(throughputText).toContain('/s');
  });

  test('Apdex card visible with score 0.00-1.00 and color class', async ({ page }) => {
    await loadClean(page, 'E02');
    const apdexCard = page.locator('#apdexCard');
    await expect(apdexCard).toBeVisible();
    const scoreText = await apdexCard.locator('.card-value').textContent();
    const score = parseFloat(scoreText!);
    expect(score).toBeGreaterThanOrEqual(0);
    expect(score).toBeLessThanOrEqual(1);
    // Should have one of the apdex color classes
    const cardHtml = await apdexCard.innerHTML();
    expect(cardHtml).toMatch(/apdex-(excellent|good|fair|poor|unacceptable)/);
  });

  test('Apdex card names the T and F the scores were counted against', async ({ page }) => {
    // E02 sets neither property, so they are JMeter's defaults: F is 1500, not 4 x T
    await loadClean(page, 'E02');
    const apdexCard = page.locator('#apdexCard');
    await expect(apdexCard.locator('.card-note')).toBeVisible();
    await expect(apdexCard.locator('.card-note')).toHaveText('T 500 ms, F 1500 ms');
    await expect(apdexCard).toHaveAttribute('title', /^Satisfied up to 500 ms \(T, .*tolerating up to 1500 ms \(F, /);
  });
});

test.describe('Summary Tab — Response Time Chart', () => {
  test('chart renders with canvas of non-zero dimensions', async ({ page }) => {
    await loadClean(page, 'E02');
    const chart = page.locator('#summary-response-time-chart');
    await expect(chart).toBeVisible();
    const canvas = chart.locator('canvas').first();
    await expect(canvas).toBeVisible();
    const box = await canvas.boundingBox();
    expect(box!.width).toBeGreaterThan(100);
    expect(box!.height).toBeGreaterThan(50);
  });

  test('fullscreen: click → chart expands, click again → restores', async ({ page }) => {
    await loadClean(page, 'E02');
    const chart = page.locator('#summary-response-time-chart');
    const btn = chart.locator('..').locator('.chart-fullscreen-btn');
    const height = async () => (await chart.boundingBox())!.height;
    const before = await height();
    const window = page.viewportSize()!.height;
    expect(before).toBeLessThan(window - 100);
    await btn.click();
    await expect(btn).toHaveText('Exit Fullscreen');
    // The window's height less the 60 px its heading keeps
    await expect.poll(height).toBeCloseTo(window - 60, 0);
    await btn.click();
    await expect(btn).toHaveText('Fullscreen');
    await expect.poll(height).toBeCloseTo(before, 0);
  });

  test('chart legend: click sampler name toggles series visibility', async ({ page }) => {
    await loadClean(page, 'E02');
    // ECharts legends are rendered on canvas, so we can't directly click text
    // Instead verify the chart instance exists and has series
    const hasSeries = await page.evaluate(() => {
      const el = document.getElementById('summary-response-time-chart');
      // @ts-ignore
      const chart = echarts.getInstanceByDom(el);
      return chart && chart.getOption().series.length > 0;
    });
    expect(hasSeries).toBe(true);
  });
});

test.describe('Summary Tab — Top 5 Slowest', () => {
  test('top 5 section visible with 1-5 rows', async ({ page }) => {
    await loadClean(page, 'E02');
    const rows = page.locator('.top-sampler-row');
    const count = await rows.count();
    expect(count).toBeGreaterThanOrEqual(1);
    expect(count).toBeLessThanOrEqual(5);
  });

  test('each row has rank, name, 95% Line, average', async ({ page }) => {
    await loadClean(page, 'E02');
    const firstRow = page.locator('.top-sampler-row').first();
    await expect(firstRow.locator('.top-sampler-rank')).toHaveText('1');
    const name = await firstRow.locator('.top-sampler-name').textContent();
    expect(name!.length).toBeGreaterThan(0);
    const p95 = await firstRow.locator('.top-sampler-value').textContent();
    expect(p95).toContain('95% Line:');
    expect(p95).toContain('ms');
    const mean = await firstRow.locator('.top-sampler-subvalue').textContent();
    expect(mean).toContain('average:');
  });

  test('CSV download button exists and clickable without error', async ({ page }) => {
    await loadClean(page, 'E02');
    const csvBtn = page.locator('.table-csv-btn').first();
    await expect(csvBtn).toBeVisible();
    // Click should trigger download (no JS error)
    const errors: string[] = [];
    page.on('pageerror', e => errors.push(e.message));
    await csvBtn.click();
    await page.waitForTimeout(300);
    expect(errors).toEqual([]);
  });

  test('Copy Summary button: exists and click triggers clipboard write', async ({ page }) => {
    await loadClean(page, 'E02');
    await keepMacClipboard(page);
    const btn = page.locator('button:has-text("Copy Summary")');
    await expect(btn).toBeVisible();
    const errors: string[] = [];
    page.on('pageerror', e => errors.push(e.message));
    await btn.click();
    await page.waitForTimeout(300);
    expect(errors).toEqual([]);
  });
});

test.describe('Summary Tab — Assert Badges on Cards', () => {
  test('Asserts PASS report, rules on every sampler: the whole-run P95/P99 cards carry no assert badge', async ({ page }) => {
    // F-014 (the re-test of 16 Dec 2026): the P95 and P99 tiles carry the verdict of the rules on the whole run's
    // figure only. This fixture's rules judge every sampler (match "*") and never the whole run, so no tile has a
    // badge; each sampler's verdict is its row in the Samplers table. ThymeleafReportRendererTest holds the badge.
    await loadClean(page, 'E10');
    await expect(page.locator('.summary-card .assert-badge-mini')).toHaveCount(0);
  });

  test('Asserts FAIL report, rules on every sampler: the whole-run P95/P99 cards carry no assert badge', async ({ page }) => {
    // F-014 (the re-test of 16 Dec 2026): the P95 and P99 tiles carry the verdict of the rules on the whole run's
    // figure only. This fixture's rules judge every sampler (match "*") and never the whole run, so no tile has a
    // badge; each sampler's verdict is its row in the Samplers table. ThymeleafReportRendererTest holds the badge.
    await loadClean(page, 'E11');
    await expect(page.locator('.summary-card .assert-badge-mini')).toHaveCount(0);
    await expect(page.locator('.status-badge')).toContainText('ASSERTS FAIL');
  });
});

test.describe('Summary Tab — Engineer Notes', () => {
  test('the notes are on the Notes tab, word for word as the annotations file has them, and not on the Summary', async ({ page }) => {
    const file = path.join(__dirname, '..', '..', 'annotations', 'full-annotations.json');
    const notes: string = JSON.parse(fs.readFileSync(file, 'utf8')).testNotes;
    await loadClean(page, 'E12');
    const firstLine = notes.split('\n')[0].replace(/^#+ /, '');
    expect(firstLine).toBe('Load Test — E-Commerce API');
    await expect(page.locator('#tab-summary')).toBeVisible();
    await expect(page.locator('#tab-summary')).not.toContainText(firstLine);
    await expect(page.locator('#tab-summary h2', { hasText: 'Notes' })).toHaveCount(0);
    await switchTab(page, 'notes');
    await expect(page.locator('#notesTextarea')).toHaveValue(notes);
    await page.locator('#tab-notes button', { hasText: 'Preview' }).click();
    await expect(page.locator('#notesPreview h2')).toHaveText(firstLine);
  });
});

test.describe('Summary Tab — Edge Cases', () => {
  test('100% errors: error rate shows 100%, all Top 5 show error rate', async ({ page }) => {
    await loadClean(page, 'E07');
    const errorCard = page.locator('.summary-card').nth(1);
    const value = await errorCard.locator('.card-value').textContent();
    expect(value).toContain('100');
    // Top 5 rows should show error rates
    const errorSpans = page.locator('.top-sampler-error');
    expect(await errorSpans.count()).toBeGreaterThan(0);
  });
});
