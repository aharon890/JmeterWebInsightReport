import type { Locator, Page } from '@playwright/test';
import * as path from 'path';
import * as fs from 'fs';

const PROJECT_ROOT = path.resolve(__dirname, '..', '..', '..');

/**
 * Find report HTML for a given test ID.
 * Searches test-results/EXX/ first, then test-plans/runs/.
 */
export function getReportPath(testId: string): string {
  const testResultPath = path.join(PROJECT_ROOT, 'test-results', testId, `${testId}-report.html`);
  if (fs.existsSync(testResultPath)) return testResultPath;
  const runsDir = path.join(PROJECT_ROOT, 'test-plans', 'runs');
  if (fs.existsSync(runsDir)) {
    const files = fs.readdirSync(runsDir).filter(f => f.endsWith('.html')).sort().reverse();
    if (files.length > 0) return path.join(runsDir, files[0]);
  }
  throw new Error(`No report found for ${testId}. Run JMeter tests first.`);
}

export function getReportUrl(testId: string): string {
  return `file://${getReportPath(testId)}`;
}

/**
 * Load report with CLEAN localStorage — for default-state tests.
 * Clears all wir_* keys so test sees factory defaults.
 */
export async function loadClean(page: Page, testId: string): Promise<void> {
  const url = getReportUrl(testId);
  await page.goto(url, { waitUntil: 'networkidle' });
  // Clear all Web Insight Report localStorage keys
  await page.evaluate(() => {
    const keys = Object.keys(localStorage).filter(k => k.startsWith('wir_'));
    keys.forEach(k => localStorage.removeItem(k));
  });
  // Reload so the report reads clean localStorage
  await page.goto(url, { waitUntil: 'networkidle' });
}

/**
 * Load report WITHOUT clearing localStorage — for persistence/mutation tests.
 */
export async function loadDirty(page: Page, testId: string): Promise<void> {
  await page.goto(getReportUrl(testId), { waitUntil: 'networkidle' });
}

/**
 * An instant as the report's clock writes it: yyyy-MM-dd HH:mm:ss in the zone the report names
 * (chartData.reportTimeZone, the machine that built it), worked out here by Node's own Intl rather
 * than by the page's formatter, so a spec holds on a machine in any zone.
 */
export function inZone(ms: number, zone: string): string {
  const p: Record<string, string> = {};
  new Intl.DateTimeFormat('en-US', {
    timeZone: zone, hourCycle: 'h23', year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit',
  }).formatToParts(new Date(ms)).forEach((x) => { p[x.type] = x.value; });
  return `${p.year}-${p.month}-${p.day} ${p.hour === '24' ? '00' : p.hour}:${p.minute}:${p.second}`;
}

/**
 * Switch to a tab by clicking its button.
 */
export async function switchTab(page: Page, tabName: string): Promise<void> {
  await page.click(`.tab-btn[data-tab="${tabName}"]`);
  await page.waitForTimeout(400);
}

/**
 * Collect JS errors during a callback.
 */
export async function expectNoJsErrors(page: Page, action: () => Promise<void>): Promise<void> {
  const errors: string[] = [];
  const handler = (err: Error) => errors.push(err.message);
  page.on('pageerror', handler);
  await action();
  page.removeListener('pageerror', handler);
  if (errors.length > 0) {
    throw new Error(`JS errors detected: ${errors.join('; ')}`);
  }
}

/** macOS: another system font, other editing keys, and an arrow key that opens a closed select's menu. */
export const MAC = process.platform === 'darwin';

/**
 * The key that goes to the next control, or the one before. Safari on a Mac passes over buttons and links on a bare Tab
 * and stops at them on Option+Tab (its setting "Press Tab to highlight each item" swaps the two); measured with
 * Playwright's WebKit on macOS, 2026-12-23: Tab reached 4 of E26's controls, Option+Tab every one.
 */
export async function pressTab(page: Page, back = false): Promise<void> {
  const option = MAC && page.context().browser()?.browserType().name() === 'webkit' ? 'Alt+' : '';
  await page.keyboard.press(option + (back ? 'Shift+Tab' : 'Tab'));
}

/**
 * One step of a closed select from the keyboard, to the next option or the one before. Elsewhere that is an arrow key;
 * on macOS an arrow opens the menu and changes nothing, and a select is stepped by typing ahead: here the shortest start
 * of the neighbour's label that no other option shares. Either way the page gets a change with the focus kept.
 */
export async function stepSelect(page: Page, select: Locator, by: 1 | -1): Promise<void> {
  if (!MAC) {
    await page.keyboard.press(by === 1 ? 'ArrowDown' : 'ArrowUp');
    return;
  }
  const typed = await select.evaluate((el, step) => {
    const labels = Array.from((el as HTMLSelectElement).options).map((o) => o.label.trim().toLowerCase());
    const to = labels[(el as HTMLSelectElement).selectedIndex + step];
    for (let n = 1; to && n <= to.length && !/\s/.test(to.slice(0, n)); n++) {
      if (labels.filter((l) => l.startsWith(to.slice(0, n))).length === 1) return to.slice(0, n);
    }
    return null;
  }, by);
  if (!typed) throw new Error('no neighbour of this option can be reached by typing ahead');
  await page.waitForTimeout(1100);   // Chromium's type-ahead ends after a second
  await page.keyboard.type(typed, { delay: 40 });
}
