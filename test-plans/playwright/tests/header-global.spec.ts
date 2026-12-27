import { test, expect } from '@playwright/test';
import * as fs from 'fs';
import { inZone, loadClean, loadDirty, getReportUrl, getReportPath } from './helpers';

test.describe('Header — Title & Subtitle', () => {
  test('h1 shows non-empty report title', async ({ page }) => {
    await loadClean(page, 'E02');
    const h1 = page.locator('.report-header h1');
    await expect(h1).toBeVisible();
    const text = await h1.textContent();
    expect(text!.trim().length).toBeGreaterThan(0);
  });

  test('page title matches h1', async ({ page }) => {
    await loadClean(page, 'E02');
    const h1Text = await page.locator('.report-header h1').textContent();
    const pageTitle = await page.title();
    expect(pageTitle).toBe(h1Text!.trim());
  });

  test('subtitle shows Generated timestamp', async ({ page }) => {
    await loadClean(page, 'E02');
    const subtitle = page.locator('.report-subtitle');
    const text = await subtitle.textContent();
    expect(text).toContain('Generated:');
  });

  test('subtitle shows Duration', async ({ page }) => {
    await loadClean(page, 'E02');
    const subtitle = page.locator('.report-subtitle');
    const text = await subtitle.textContent();
    expect(text).toContain('Duration:');
  });
});

/* "Generated", as every time on the page, is written in the report's clock: the zone of the machine
   that built the report, whatever the reader's, and with no zone beside it, as JMeter's HTML report
   writes its times (plan v2, 2026-11-05: "like in jmeter"). It was SF38's reader-zone stamp with its
   UTC±hh:mm label. The template carries the instant as an ISO attribute; the CI/CD JSON's generatedAt
   is still Java's text, untouched (R06). */
for (const zone of ['UTC', 'Asia/Kolkata', 'America/New_York']) {
  test.describe(`Header — Generated, read in ${zone}`, () => {
    test.use({ timezoneId: zone });
    test('[R] the header\'s Generated is in the report\'s clock, with no zone beside it', async ({ page }) => {
      await loadClean(page, 'E26');
      const span = page.locator('#reportGeneratedAt');
      const iso = await span.getAttribute('data-generated-at');
      expect(iso, 'the template carries the instant').toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z$/);
      const reportZone = await page.evaluate(() => (window as any).globalChartData.reportTimeZone);
      expect(reportZone, 'the report names the zone of the machine that built it').toBeTruthy();
      await expect(span).toHaveText(`Generated: ${inZone(Date.parse(iso!), reportZone)}`);
    });
  });
}

test.describe('Header — Status Badge', () => {
  /* The verdict badge stands alone. No prose beside it.

     Found by opening a report, not by a test: a Thymeleaf parser-level comment in the header
     spelled out its own closing delimiter to explain itself, which closed the comment on the
     spot. Every line after it became document content and rendered as loose paragraphs next to
     the verdict — and, being a flex item in the same row, shoved the dark-mode and colorblind
     buttons out of position. All 543 specs passed: every one of them asked whether the right
     thing was PRESENT, and none asked whether anything else was.

     So this asserts on the badge CONTAINER, not the badge. The status is the whole point of
     that corner — descriptions belong on the Summary tab and the Notes tab — so anything in
     there beyond the badge itself is a defect whatever it says. */
  test('the header badge carries the verdict and nothing else', async ({ page }) => {
    await loadClean(page, 'E25');
    const container = page.locator('.header-badge');
    await expect(container).toBeVisible();

    const badgeText = (await container.locator('.status-badge').textContent())!.trim();
    const containerText = (await container.textContent())!.trim();
    expect(containerText).toBe(badgeText);

    // The buttons stay to the RIGHT of the title. Leaked text between them and the badge is
    // what moved them, so their position is the second, independent symptom worth pinning.
    const title = (await page.locator('.report-header h1').boundingBox())!;
    for (const id of ['#darkModeToggle', '#cbModeToggle']) {
      const box = (await page.locator(id).boundingBox())!;
      expect(box.x).toBeGreaterThan(title.x + title.width);
    }
  });

  /* A run that declared no asserts. The badge must state that, and must not claim a verdict:
     it used to say "ALL PASSED" in green whenever the run recorded no errors, which is also
     what a typo'd annotations path, a malformed file and a tag selection that matched nothing
     all produce. "ALL PASSED" is asserted absent rather than merely unexpected, because the
     regression that matters is the green one coming back. */
  test('no-asserts report: says NO ASSERTS DECLARED, never claims a pass', async ({ page }) => {
    await loadClean(page, 'E02');
    const badge = page.locator('.status-badge');
    await expect(badge).toBeVisible();
    const text = await badge.textContent();
    // One answer, whatever else the run measured. ERRORS DETECTED used to be the alternative
    // here, in the warn colour, whenever a gateless run recorded errors — an error count
    // standing in for a verdict. Errors have a header card, a tab and two tables of their own;
    // none of them has to pretend to be a judgement.
    expect(text).toMatch(/NO ASSERTS DECLARED/);
    expect(text).not.toMatch(/ERRORS DETECTED/);
    expect(text).not.toMatch(/ALL PASSED/);
    await expect(badge).not.toHaveClass(/badge-pass/);
  });

  /* The product uses one word, "ASSERTS", for one mechanism. The class names are deliberately
     untouched — badge-pass/badge-fail are internal and renaming them would be churn every
     browser spec pays for. */
  test('Passing report: badge says ASSERTS PASS with badge-pass class', async ({ page }) => {
    await loadClean(page, 'E10');
    const badge = page.locator('.status-badge');
    await expect(badge).toContainText('ASSERTS PASS');
    await expect(badge).toHaveClass(/badge-pass/);
  });

  test('Failing report: badge says ASSERTS FAIL with badge-fail class', async ({ page }) => {
    await loadClean(page, 'E11');
    const badge = page.locator('.status-badge');
    await expect(badge).toContainText('ASSERTS FAIL');
    await expect(badge).toHaveClass(/badge-fail/);
  });
});

test.describe('Header — Dark Mode CRUD', () => {
  test('[R] default OFF: body has no dark-mode class, icon is crescent', async ({ page }) => {
    await loadClean(page, 'E02');
    await expect(page.locator('body')).not.toHaveClass(/dark-mode/);
    const icon = await page.locator('#darkModeIcon').textContent();
    expect(icon).toContain('\u263E');
  });

  test('[C/D] toggle ON then OFF: body class and bg color change and restore', async ({ page }) => {
    await loadClean(page, 'E02');
    const bgBefore = await page.evaluate(() => getComputedStyle(document.body).backgroundColor);
    // Toggle ON
    await page.click('#darkModeToggle');
    await expect(page.locator('body')).toHaveClass(/dark-mode/);
    const bgDark = await page.evaluate(() => getComputedStyle(document.body).backgroundColor);
    expect(bgDark).not.toEqual(bgBefore);
    // Toggle OFF
    await page.click('#darkModeToggle');
    await expect(page.locator('body')).not.toHaveClass(/dark-mode/);
    const bgAfter = await page.evaluate(() => getComputedStyle(document.body).backgroundColor);
    expect(bgAfter).toEqual(bgBefore);
  });

  test('[U] dark mode persists in localStorage after reload', async ({ page }) => {
    await loadClean(page, 'E02');
    await page.click('#darkModeToggle');
    await expect(page.locator('body')).toHaveClass(/dark-mode/);
    // Reload (dirty - don't clear localStorage)
    await loadDirty(page, 'E02');
    await expect(page.locator('body')).toHaveClass(/dark-mode/);
    // Clean up: toggle off
    await page.click('#darkModeToggle');
  });
});

test.describe('Header — a browser that refuses its store (site data blocked)', () => {
  test('the charts are drawn, and both theme switches and a saved preset hold while the page is open', async ({ page }) => {
    const errors: string[] = [];
    page.on('pageerror', (e) => errors.push(e.message));
    await page.addInitScript(() => Object.defineProperty(window, 'localStorage', {
      get() { throw new DOMException('Access is denied for this document.', 'SecurityError'); },
    }));
    await loadDirty(page, 'E02');
    await page.locator('.tab-btn', { hasText: 'Timeline' }).click();
    await expect(page.locator('#tab-timeline canvas').first()).toBeVisible();
    await page.click('#darkModeToggle');
    await expect(page.locator('body')).toHaveClass(/dark-mode/);
    await expect(page.locator('#darkModeIcon')).toHaveText('\u2600');
    await page.click('#cbModeToggle');
    await expect(page.locator('#cbModeToggle')).toHaveAttribute('title', 'Colorblind mode (on)');
    page.once('dialog', (d) => d.accept('mine'));
    await page.evaluate(() => (window as any).saveFilterPreset());
    await expect(page.locator('#presetSelect option')).toHaveText([/./, 'mine']);
    expect(errors).toEqual([]);
  });
});

test.describe('Header — Colorblind Mode CRUD', () => {
  test('[R] default OFF: no cb-mode class, a grey icon on an unfilled button', async ({ page }) => {
    await loadClean(page, 'E02');
    await expect(page.locator('body')).not.toHaveClass(/cb-mode/);
    const off = await page.locator('#cbModeToggle').evaluate((el) => {
      const icon = getComputedStyle(document.getElementById('cbModeIcon')!);
      return { fill: getComputedStyle(el).backgroundColor, colour: icon.color, opacity: icon.opacity };
    });
    expect(off).toEqual({ fill: 'rgba(0, 0, 0, 0)', colour: 'rgb(91, 107, 128)', opacity: '1' });
  });

  test('[C/D] toggle ON then OFF', async ({ page }) => {
    await loadClean(page, 'E02');
    await page.click('#cbModeToggle');
    await expect(page.locator('body')).toHaveClass(/cb-mode/);
    await page.click('#cbModeToggle');
    await expect(page.locator('body')).not.toHaveClass(/cb-mode/);
  });

  test('[C] dark + colorblind combined: both classes on body', async ({ page }) => {
    await loadClean(page, 'E02');
    await page.click('#darkModeToggle');
    await page.click('#cbModeToggle');
    await expect(page.locator('body')).toHaveClass(/dark-mode/);
    await expect(page.locator('body')).toHaveClass(/cb-mode/);
    // Cleanup
    await page.click('#darkModeToggle');
    await page.click('#cbModeToggle');
  });
});
