import type { Browser, BrowserContext, Page } from '@playwright/test';
import { getReportUrl } from './helpers';

/**
 * Shared by accessibility.spec.ts and keyboard.spec.ts (M-WIR-USABILITY-01, check family W24): how a report is opened
 * in one of its four colour modes, how a tab is shown, and WCAG 2.1's contrast formula, written here from the
 * standard's own definition (relative luminance, sRGB), never taken from the page or from axe.
 *
 * made with love for performance testing
 */

/**
 * The candidates the W24 checks pin today's gaps to. A pinned entry names its candidate, so a change shows.
 */
export const CANDIDATE = {
  selectName: 'C-0270',
  blue: 'C-0271',
  statusText: 'C-0272',
  chips: 'C-0273',
  dimmed: 'C-0273',
  greyOnTint: 'C-0274',
  placeholder: 'C-0274',
  palettes: 'C-0275',
  paletteScope: 'C-0276',
  reflow: 'C-0282',
  mouseOnly: 'C-0277',
  drag: 'C-0278',
  state: 'C-0279',
  hiddenFocus: 'C-0281',
  charts: 'C-0280',
};

export type ModeName = 'light' | 'dark' | 'light-cb' | 'dark-cb';
export interface Mode { name: ModeName; dark: boolean; cb: boolean }

/** The four combinations Tutorial 09 lists ("all 4 combinations are supported"), set as the page saves them. */
export const MODES: Mode[] = [
  { name: 'light', dark: false, cb: false },
  { name: 'dark', dark: true, cb: false },
  { name: 'light-cb', dark: false, cb: true },
  { name: 'dark-cb', dark: true, cb: true },
];

/**
 * A new context with the report open in `mode`: every wir_* key cleared, then the page's own two keys set
 * (wir_darkMode, wir_colorblindMode) before its script runs, once per context, so a later reload keeps what the page
 * itself saved. UTC and en-US, as every other spec reads the report.
 */
export async function openReport(browser: Browser, id: string, mode: Mode,
  viewport = { width: 1280, height: 720 }): Promise<{ context: BrowserContext; page: Page }> {
  const context = await browser.newContext({ viewport, timezoneId: 'UTC', locale: 'en-US' });
  await context.addInitScript((m) => {
    try {
      if (sessionStorage.getItem('__w23_opened')) return;
      Object.keys(localStorage).filter((k) => k.startsWith('wir_')).forEach((k) => localStorage.removeItem(k));
      localStorage.setItem('wir_darkMode', String(m.dark));
      localStorage.setItem('wir_colorblindMode', String(m.cb));
      sessionStorage.setItem('__w23_opened', '1');
    } catch (e) { /* storage refused: the page opens in its defaults, and the mode check below fails */ }
  }, mode);
  const page = await context.newPage();
  await page.goto(getReportUrl(id), { waitUntil: 'load' });
  await page.waitForFunction(() => document.body && document.querySelectorAll('.tab-btn').length > 0);
  const on = await page.evaluate(() => ({
    dark: document.body.classList.contains('dark-mode'), cb: document.body.classList.contains('cb-mode'),
  }));
  if (on.dark !== mode.dark || on.cb !== mode.cb) {
    throw new Error(`${id} opened as dark=${on.dark} cb=${on.cb}, asked for ${mode.name}: the mode was not applied`);
  }
  await settle(page);
  return { context, page };
}

/** The tabs the report offers: the tab bar's buttons a reader can see. */
export async function visibleTabs(page: Page): Promise<string[]> {
  return page.$$eval('.tab-btn', (bs) => (bs as HTMLElement[])
    .filter((b) => b.offsetParent !== null && getComputedStyle(b).display !== 'none')
    .map((b) => b.dataset.tab || ''));
}

/** Waits until no CSS transition or animation runs and the next two frames are drawn. */
export async function settle(page: Page): Promise<void> {
  await page.waitForFunction(() => (document.getAnimations ? document.getAnimations().filter((a) => a.playState === 'running').length === 0 : true),
    undefined, { timeout: 10000 }).catch(() => { /* a looping animation: read as it stands */ });
  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(() => r(null)))));
}

/**
 * Opens a tab as a reader does (a click on its button), with the pointer moved off it afterwards, so no scan reads a
 * control on its hover colour.
 */
export async function showTab(page: Page, tab: string): Promise<void> {
  await page.click(`.tab-btn[data-tab="${tab}"]`);
  await page.mouse.move(1, 1);
  await page.waitForFunction((t) => {
    const p = document.getElementById('tab-' + t);
    return !!p && p.classList.contains('active');
  }, tab);
  await settle(page);
}

/** WCAG 2.1's relative luminance of an sRGB colour (#rrggbb). */
export function luminance(hex: string): number {
  const h = hex.replace('#', '');
  const ch = [0, 2, 4].map((i) => parseInt(h.slice(i, i + 2), 16) / 255)
    .map((c) => (c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4)));
  return 0.2126 * ch[0] + 0.7152 * ch[1] + 0.0722 * ch[2];
}

/** WCAG 2.1's contrast ratio of two colours, (L1 + 0.05) / (L2 + 0.05) with L1 the lighter. */
export function contrast(a: string, b: string): number {
  const x = luminance(a);
  const y = luminance(b);
  return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
}

/** A CSS colour as the browser computes it (rgb() or rgba()) as #rrggbb, and its alpha. */
export function cssToHex(css: string): { hex: string; alpha: number } | null {
  const m = css.match(/rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:[,\s/]+([\d.]+))?\s*\)/);
  if (m) {
    const hex = '#' + [m[1], m[2], m[3]].map((v) => Math.round(Number(v)).toString(16).padStart(2, '0')).join('');
    return { hex, alpha: m[4] === undefined ? 1 : Number(m[4]) };
  }
  const h = css.trim().match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i);
  if (h) {
    const s = h[1].length === 3 ? h[1].split('').map((c) => c + c).join('') : h[1];
    return { hex: '#' + s.toLowerCase(), alpha: 1 };
  }
  return null;
}
