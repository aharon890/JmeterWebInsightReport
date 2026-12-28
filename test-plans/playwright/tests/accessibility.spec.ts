import { test, expect, type Page } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';
import { MODES, type ModeName, openReport, visibleTabs, showTab, settle, contrast, drawnContrast, CANDIDATE } from './a11y-lib';

/**
 * Readable (M-WIR-USABILITY-01, check family W24): the report held to WCAG 2.1 A and AA.
 *
 *   - axe-core (tags wcag2a, wcag2aa, wcag21a, wcag21aa) on every tab the report offers, in the four colour modes
 *     Tutorial 09 lists (light, dark, light + colour-blind, dark + colour-blind), on two runs of different shape (E26:
 *     asserts, server data and errors; E02: a plain run with transactions), the Compare tab on CMP, the k6 tab on K2,
 *     every assert state on E25, and the page's open states (menus, the colour picker, a sampler's chart panel, the
 *     two editors) in the light and the dark theme;
 *   - 1.4.11 (non-text contrast, 3:1) for every colour of the three palettes as the charts draw it, against the
 *     ground the chart is drawn on, in both themes (WCAG's formula, a11y-lib.ts; Tutorial 09 claims 3:1 on the light
 *     and the dark card);
 *   - 1.4.3 (text contrast, 4.5:1) for everything the page draws as switched off or set back (an unticked chip, a
 *     disabled rule and its buttons, the small x, plus, drag and CSV buttons), in the four colour modes;
 *   - 1.4.10 (reflow): at 320 CSS px, the width WCAG names, nothing outside a table's or a chart's own box may reach
 *     past the window, on every tab but Server (the mission's scope); and at 768 px;
 *
 * Where today's page does not meet the standard, the test pins what it does and names the candidate that reports it,
 * so the gate stays green and any new result, or a pinned one that changes, fails. A pinned entry names the rule, the
 * elements and, for contrast, the colours that cause it (LID's lesson: an entry that matched any node of a control
 * would explain the same control failing for a new reason). Each check also runs once on a planted fault, a copy of
 * the page with one thing broken, and must find it.
 *
 * made with love for performance testing
 */

test.describe.configure({ timeout: 180000 });

/** A check's id in the test system's result lines (family W24): stable, by its place in this file. */
const checkId = (n: number) => 'WIR-W24-' + String(n).padStart(3, '0');

const TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'];
const LIGHT: ModeName[] = ['light', 'light-cb'];
const DARK: ModeName[] = ['dark', 'dark-cb'];
const ALL: ModeName[] = ['light', 'dark', 'light-cb', 'dark-cb'];


interface AxeNode { target: string; html: string; summary: string }
interface Known {
  candidate: string;
  rule: string;
  modes: ModeName[];
  /** the element, as axe quotes it */
  html?: RegExp;
  /** contrast only: foreground and background as axe measured them; every pair listed is a cause the candidate names */
  pairs?: Array<[string, string]>;
  why: string;
}

/**
 * What today's page does where it falls short, one entry a cause. Colours are axe's own measurement of the drawn
 * colours; each pair was worked out again with WCAG's formula (a11y-lib.ts) and is below 4.5:1 for normal text.
 */
const KNOWN: Known[] = [
  {
    candidate: CANDIDATE.selectName, rule: 'select-name', modes: ALL,
    html: /id="(granularitySelect|presetSelect|editorSampler|editorMetric|editor(warn|fail)Op)"|class="detail-chart-select"/,
    why: 'the Granularity and Presets selects (their "Granularity:" and "Presets:" labels are tied to nothing), the assert editor\'s Sampler, Metric and operator selects, and the chart choosers of a sampler\'s chart panel',
  },
  {
    candidate: CANDIDATE.blue, rule: 'color-contrast', modes: LIGHT,
    pairs: [['#3b82f6', '#ffffff'], ['#ffffff', '#3b82f6'], ['#3b82f6', '#fdf2f2'], ['#3b82f6', '#f8fafc']],
    why: 'the light theme\'s accent #3b82f6 as text (the open tab, links, All / None / Save / Del / Reset) and behind white text (the chosen toggles, primary buttons): 3.67:1',
  },
  {
    candidate: CANDIDATE.statusText, rule: 'color-contrast', modes: ALL,
    pairs: [
      ['#ef4444', '#ffffff'], ['#ef4444', '#fafbfc'], ['#ef4444', '#fdf2f2'], ['#ef4444', '#1e293b'],
      ['#ef4444', '#1a2332'], ['#ef4444', '#29293a'],
      ['#ea580c', '#ffffff'], ['#ea580c', '#fafbfc'], ['#ea580c', '#fdf2f2'], ['#ea580c', '#1e293b'],
      ['#ea580c', '#1a2332'], ['#ea580c', '#29293a'],
      ['#16a34a', '#ffffff'], ['#16a34a', '#fafbfc'], ['#22c55e', '#ffffff'],
    ],
    why: 'the status colours written as words: errors and breaches in #ef4444 (3.43-4.19), the colour-blind orange #ea580c (3.24-4.43), Compare\'s better change #16a34a (3.18-3.29), What Changed\'s improvement #22c55e (2.27)',
  },
  {
    candidate: CANDIDATE.greyOnTint, rule: 'color-contrast', modes: ALL,
    pairs: [['#64748b', '#eef2ff'], ['#64748b', '#fdf2f2'], ['#64748b', '#fef2f2'], ['#64748b', '#fff7ed'], ['#94a3b8', '#1e3a5f']],
    why: 'the secondary grey on a tinted panel: the Error Rate tile\'s label (4.35:1, 4.48:1 colour-blind), the k6 tab\'s group counts (4.25:1, dark 4.48:1) and tags (4.34:1)',
  },
  {
    candidate: CANDIDATE.placeholder, rule: 'color-contrast', modes: DARK,
    pairs: [['#64748b', '#1e293b'], ['#64748b', '#111827']],
    html: /color:\s*(#64748b|rgb\(100, 116, 139\))/,
    why: 'a chart\'s placeholder sentence ("No errors recorded during the test.", "k6 does not measure ...") and the colour picker\'s "Custom..." keep the light theme\'s #64748b, written inline, in dark mode: 3.07:1 and 3.75:1',
  },
];

function pairOf(summary: string): [string, string] | null {
  const m = summary.match(/foreground color: (#[0-9a-f]{6}), background color: (#[0-9a-f]{6})/i);
  return m ? [m[1].toLowerCase(), m[2].toLowerCase()] : null;
}

interface ScanResult { unexplained: string[]; seen: Set<string>; counts: Record<string, number> }

/** axe over what is on screen now; every result is either a known entry's or unexplained. */
async function scan(page: Page, mode: ModeName, where: string, known: Known[] = KNOWN): Promise<ScanResult> {
  const r = await new AxeBuilder({ page }).withTags(TAGS).analyze();
  const out: ScanResult = { unexplained: [], seen: new Set(), counts: {} };
  for (const v of r.violations) {
    for (const n of v.nodes as unknown as Array<{ target: string[]; html: string; failureSummary?: string }>) {
      const node: AxeNode = { target: n.target.join(' '), html: n.html, summary: n.failureSummary || '' };
      const pair = pairOf(node.summary);
      let hit: Known | undefined;
      for (const k of known) {
        if (k.rule !== v.id || !k.modes.includes(mode)) continue;
        if (k.html && !k.html.test(node.html)) continue;
        if (k.pairs && !(pair && k.pairs.some(([f, b]) => f === pair[0] && b === pair[1]))) continue;
        hit = k;
        break;
      }
      const key = `${v.id}(${v.impact})`;
      out.counts[key] = (out.counts[key] || 0) + 1;
      if (hit) out.seen.add(hit.candidate);
      else out.unexplained.push(`${where}: ${v.id} (${v.impact}) ${pair ? pair.join(' on ') + ' ' : ''}${node.target} :: ${node.html.slice(0, 140)}`);
    }
  }
  return out;
}

/**
 * Which tabs of which fixture are scanned, and which candidates each fixture must show (in the modes named). A third
 * element names the element the candidate is drawn on, where the run decides whether the page draws it: the pin then
 * holds only on a page that draws one.
 */
const SCANS: Array<{ id: string; tabs?: string[]; mustSee: Array<[string, ModeName[], string?]> }> = [
  {
    id: 'E26',
    mustSee: [[CANDIDATE.selectName, ALL], [CANDIDATE.blue, LIGHT], [CANDIDATE.statusText, ALL],
      [CANDIDATE.greyOnTint, LIGHT]],
  },
  {
    id: 'E02',
    mustSee: [[CANDIDATE.selectName, ALL], [CANDIDATE.blue, LIGHT], [CANDIDATE.statusText, ALL],
      [CANDIDATE.greyOnTint, LIGHT]],
  },
  { id: 'E25', tabs: ['asserts'], mustSee: [[CANDIDATE.selectName, ALL]] },
  // In Dark, Compare writes its deltas in #f87171 and #4ade80 (over 4.5:1), so C-0272 is drawn only on What Changed's
  // "Regressions" line (#ef4444), which a live CMP draws only when the run regressed against its baseline: a
  // regeneration on 2026-12-23 drew none, and the pin failed on a page with nothing to report (M-WIR-EXPLORING-01).
  { id: 'CMP', tabs: ['compare', 'notes'], mustSee: [[CANDIDATE.statusText, LIGHT], [CANDIDATE.statusText, DARK, '.what-changed-regression'],
    [CANDIDATE.blue, LIGHT]] },
  { id: 'K2', tabs: ['tool', 'timeline'], mustSee: [[CANDIDATE.greyOnTint, ALL], [CANDIDATE.placeholder, DARK]] },
];

SCANS.forEach((s, si) => {
  MODES.forEach((mode, mi) => {
    test(`[${checkId(1 + si * 4 + mi)}] axe: every ${s.tabs ? s.tabs.join(' and ') + ' tab' : 'tab'} of ${s.id} in ${mode.name} has no result but the pinned ones`, async ({ browser }) => {
      const { context, page } = await openReport(browser, s.id, mode);
      try {
        const tabs = s.tabs || await visibleTabs(page);
        expect(tabs.length, `${s.id} offers its tabs`).toBeGreaterThan(0);
        const unexplained: string[] = [];
        const seen = new Set<string>();
        for (const tab of tabs) {
          await showTab(page, tab);
          const r = await scan(page, mode.name, `${s.id} ${mode.name} ${tab}`);
          unexplained.push(...r.unexplained);
          r.seen.forEach((c) => seen.add(c));
        }
        expect(unexplained, 'axe results no candidate explains').toEqual([]);
        for (const [cand, modes, onlyWhere] of s.mustSee) {
          if (onlyWhere && await page.locator(onlyWhere).count() === 0) continue;
          if (modes.includes(mode.name)) {
            expect(seen.has(cand), `${cand} is pinned on ${s.id} in ${mode.name} and axe no longer reports it: read the page again, and close the candidate if the cause is gone`).toBe(true);
          }
        }
      } finally {
        await context.close();
      }
    });
  });
});

/** The page's open states: what a reader opens on top of a tab. */
const STATES: Array<{ name: string; id: string; tab: string; open: (p: Page) => Promise<void> }> = [
  { name: 'the Filters menu', id: 'E26', tab: 'summary', open: async (p) => { await p.click('#filterBarToggle'); } },
  { name: 'the colour picker of a sampler chip', id: 'E26', tab: 'summary', open: async (p) => { await p.click('#samplerFilterList label.checked .sampler-color-dot'); } },
  { name: 'a sampler\'s chart panel', id: 'E02', tab: 'samplers', open: async (p) => { await p.click('#samplerTable tbody tr[onclick] td:nth-child(3)'); await p.waitForSelector('.sampler-detail-row'); } },
  { name: 'the Samplers table\'s Columns menu', id: 'E26', tab: 'samplers', open: async (p) => { await p.click('#tab-samplers button:has-text("Columns")'); } },
  { name: 'an error\'s details', id: 'E26', tab: 'errors', open: async (p) => { await p.click('#errorDetailsTable tbody tr td:nth-child(2)'); } },
  { name: 'the assert editor', id: 'E26', tab: 'asserts', open: async (p) => { await p.click('#addAssertBtn'); await p.waitForSelector('#assertEditor .wir-slideover, .wir-slideover'); } },
  { name: 'the server assert editor', id: 'E26', tab: 'server', open: async (p) => { await p.click('.wir-server-actions .wir-btn-primary'); await p.waitForSelector('#serverEditor *'); } },
];

STATES.forEach((st, si) => {
  [MODES[0], MODES[1]].forEach((mode, mi) => {
    test(`[${checkId(21 + si * 2 + mi)}] axe: ${st.name} on ${st.id} in ${mode.name} has no result but the pinned ones`, async ({ browser }) => {
      const { context, page } = await openReport(browser, st.id, mode);
      try {
        await showTab(page, st.tab);
        await st.open(page);
        await page.mouse.move(1, 1);
        await settle(page);
        const r = await scan(page, mode.name, `${st.id} ${mode.name} ${st.tab} + ${st.name}`);
        expect(r.unexplained, 'axe results no candidate explains').toEqual([]);
      } finally {
        await context.close();
      }
    });
  });
});

// ---------------------------------------------------------------- palettes (1.4.11)

const PALETTE_IDS = ['default', 'okabe-ito', 'high-contrast'];

/**
 * Every colour the charts draw their samplers' lines in, for each palette, read from the charts themselves (the
 * ECharts options of every drawn chart on the Timeline), with the ground each chart is drawn on: the first
 * ancestor of its canvas with a background that is not transparent (Tutorial 09: "drawn on the card's own
 * background (the chart paints none)").
 */
async function drawnColours(page: Page): Promise<Array<{ colour: string; ground: string; chart: string }>> {
  return page.evaluate(() => {
    const w = window as unknown as { echarts: { getInstanceByDom: (el: Element) => { getOption: () => Record<string, unknown> } | undefined } };
    const out: Array<{ colour: string; ground: string; chart: string }> = [];
    const toHex = (c: string) => {
      const m = c.match(/rgba?\(\s*(\d+)[,\s]+(\d+)[,\s]+(\d+)/);
      if (m) return '#' + [m[1], m[2], m[3]].map((v) => Number(v).toString(16).padStart(2, '0')).join('');
      return c.toLowerCase();
    };
    document.querySelectorAll('#tab-timeline [id$="-chart"]').forEach((el) => {
      const inst = w.echarts.getInstanceByDom(el);
      if (!inst) return;
      let ground = '';
      for (let a: Element | null = el; a; a = a.parentElement) {
        const bg = getComputedStyle(a).backgroundColor;
        if (bg && !/rgba\(0, 0, 0, 0\)|transparent/.test(bg)) { ground = toHex(bg); break; }
      }
      const opt = inst.getOption() as { backgroundColor?: string; series?: Array<{ name?: string; type?: string; itemStyle?: { color?: unknown }; lineStyle?: { color?: unknown } }> };
      if (opt.backgroundColor && typeof opt.backgroundColor === 'string' && !/transparent|rgba\(0, ?0, ?0, ?0\)/.test(opt.backgroundColor)) ground = toHex(opt.backgroundColor);
      (opt.series || []).forEach((s) => {
        if (s.type !== 'line' && s.type !== 'bar' && s.type !== 'scatter') return;
        const c = (s.lineStyle && s.lineStyle.color) || (s.itemStyle && s.itemStyle.color);
        if (typeof c === 'string' && /^#|^rgb/.test(c)) out.push({ colour: toHex(c), ground, chart: el.id + ' / ' + (s.name || '') });
      });
    });
    return out;
  });
}

/** The palette's colours as the page says it draws them in the theme now on, per slot. */
async function paletteSlots(page: Page, name: string): Promise<string[]> {
  return page.evaluate((n) => {
    const s = (window as unknown as { WIR: { chartStyle: { paletteFor: (n: string, dark: boolean) => string[] } } }).WIR.chartStyle;
    return s.paletteFor(n, document.body.classList.contains('dark-mode')).map((c) => c.toLowerCase());
  }, name);
}

async function underThree(page: Page, palette: string): Promise<{ under: string[]; drawnUnder: string[]; checked: number; grounds: string[] }> {
  await page.click(`#paletteToggle .filter-toggle-btn[data-palette="${palette}"]`);
  await page.mouse.move(1, 1);
  await settle(page);
  const slots = await paletteSlots(page, palette);
  const drawn = await drawnColours(page);
  const grounds = Array.from(new Set(drawn.map((d) => d.ground)));
  const under = slots.filter((c) => grounds.some((g) => contrast(c, g) < 3));
  const drawnUnder = Array.from(new Set(drawn.filter((d) => contrast(d.colour, d.ground) < 3).map((d) => d.colour)));
  return { under, drawnUnder, checked: drawn.length, grounds };
}

/** The charts, or series, of the Timeline that keep their colours when another palette is chosen (C-0276). */
const KEEP_COLOURS: RegExp[] = [/^connect-latency-chart \//, /^percentile-bar-chart \//, /^response-codes-chart \//, /^response-time-chart \/ Max Active Threads$/];

[MODES[0], MODES[1]].forEach((mode, mi) => {
  test(`[${checkId(35 + mi * 2)}] palettes: Okabe-Ito and High Contrast reach every chart line of the Timeline in ${mode.name}, but the pinned ones`, async ({ browser }) => {
    const { context, page } = await openReport(browser, 'E02', mode);
    try {
      await showTab(page, 'timeline');
      const problems: string[] = [];
      const kept = new Set<string>();
      for (const p of ['okabe-ito', 'high-contrast']) {
        await underThree(page, p);
        const slots = await paletteSlots(page, p);
        for (const d of await drawnColours(page)) {
          if (slots.includes(d.colour)) continue;
          if (KEEP_COLOURS.some((re) => re.test(d.chart))) { kept.add(d.chart.split(' /')[0]); continue; }
          problems.push(`${p}: ${d.chart} is drawn ${d.colour}, not a colour of the palette`);
        }
      }
      expect(problems).toEqual([]);
      expect(Array.from(kept).sort(), `${CANDIDATE.paletteScope}: these charts keep their colours today`).toEqual(['connect-latency-chart', 'percentile-bar-chart', 'response-codes-chart', 'response-time-chart']);
    } finally {
      await context.close();
    }
  });

  test(`[${checkId(36 + mi * 2)}] palettes: every colour of Default, Okabe-Ito and High Contrast and every colour a chart fixes itself keep 3:1 on the chart's ground in ${mode.name}`, async ({ browser }) => {
    const { context, page } = await openReport(browser, 'E02', mode);
    try {
      await showTab(page, 'timeline');
      const problems: string[] = [];
      for (const p of PALETTE_IDS) {
        const r = await underThree(page, p);
        expect(r.checked, `${p}: the Timeline draws coloured series`).toBeGreaterThan(5);
        if (r.under.length) problems.push(`${p} (${mode.name}): under 3:1 on ${r.grounds.join(', ')}: [${r.under.join(', ')}]`);
        // what the charts really draw: the palette's own colours, or the colours of the charts that keep theirs
        // whatever the palette (C-0276: the default palette's, and the Response Codes chart's fixed ones)
        if (r.drawnUnder.length) problems.push(`${p} (${mode.name}): charts draw [${r.drawnUnder.join(', ')}] under 3:1 on ${r.grounds.join(', ')}`);
      }
      expect(problems).toEqual([]);
    } finally {
      await context.close();
    }
  });
});

// ---------------------------------------------------------------- switched off, and still read (1.4.3)

/** Everything the page sets back, by the page state that shows it: an "off" look says off, it is never hard to read. */
const SET_BACK: Array<{ id: string; tab: string; open?: (p: Page) => Promise<void>; looks: Array<[string, string]> }> = [
  {
    id: 'E02', tab: 'timeline',
    open: async (p) => { await p.click('#samplerFilterList label.checked .sampler-name'); },
    looks: [['an unticked sampler chip', '#samplerFilterList label:not(.checked) .sampler-name'],
      ['a chart\'s drag handle', '#tab-timeline .chart-drag-handle'],
      ['the colour-blind button while off', 'body:not(.cb-mode) #cbModeIcon']],
  },
  {
    id: 'E02', tab: 'samplers',
    looks: [['a row\'s x', '#samplerTable .wir-row-hide'], ['a number\'s plus', '#samplerTable .wir-seed-btn']],
  },
  { id: 'E02', tab: 'summary', looks: [['the CSV button', '#tab-summary .table-csv-btn']] },
  {
    id: 'E25', tab: 'asserts',
    looks: [['a disabled rule', '#assertsTable .wir-row-disabled *'],
      ['a disabled rule\'s buttons', '#assertsTable .wir-row-disabled .wir-link'],
      ['the second line of the broken rules\' banner', '.wir-broken-sub']],
  },
  {
    id: 'E25', tab: 'asserts',
    open: async (p) => {
      await p.evaluate(() => (window as unknown as { WIR: { asserts: { generate: () => void } } }).WIR.asserts.generate());
      await p.click('#wizardSamplerTable tbody input:checked');
    },
    looks: [['a sampler left out of the generated asserts', '.wir-wz-off td, .wir-wz-off td *'],
      ['a metric left out of them', '.wir-wz-dim, .wir-wz-dim .wir-wz-unit']],
  },
  {
    id: 'CMPH', tab: 'compare',
    looks: [['a removed sampler\'s badge', '#comparisonTable .cmp-removed'], ['the Removed chip', '.wir-chip-removed']],
  },
];

MODES.forEach((mode, mi) => {
  test(`[${checkId(90 + mi)}] switched off: every look the page sets back reads at 4.5:1 in ${mode.name}`, async ({ browser }) => {
    const problems: string[] = [];
    for (const state of SET_BACK) {
      const { context, page } = await openReport(browser, state.id, mode);
      try {
        await showTab(page, state.tab);
        if (state.open) await state.open(page);
        await page.mouse.move(1, 1);
        await settle(page);
        for (const [look, selector] of state.looks) {
          if (mode.cb && selector.includes(':not(.cb-mode)')) continue;   // the button is on in this mode
          const drawn = await drawnContrast(page, selector);
          if (!drawn.length) { problems.push(`${look}: ${state.id} draws none (${selector})`); continue; }
          const worst = drawn.reduce((a, b) => (b.ratio < a.ratio ? b : a));
          if (worst.ratio < 4.5) problems.push(`${look}: ${worst.ratio.toFixed(2)}:1, ${worst.ink} on ${worst.ground} (${worst.what} "${worst.text}")`);
        }
      } finally {
        await context.close();
      }
    }
    expect(problems).toEqual([]);
  });
});

// ---------------------------------------------------------------- reflow (1.4.10)

/**
 * What reaches past the window's right edge and is not inside a box that scrolls or clips by itself (a table's
 * container, a chart): 1.4.10 lets data tables and charts scroll in two directions, nothing else.
 */
async function pastTheEdge(page: Page): Promise<{ scrollWidth: number; width: number; elements: string[] }> {
  return page.evaluate(() => {
    const vw = document.documentElement.clientWidth;
    const out: string[] = [];
    for (const el of Array.from(document.body.querySelectorAll('*'))) {
      const he = el as HTMLElement;
      if (he.offsetParent === null && getComputedStyle(he).position !== 'fixed') continue;
      const r = he.getBoundingClientRect();
      if (r.width === 0 || r.height === 0 || r.right <= vw + 1) continue;
      let own = false;
      for (let a = he.parentElement; a && a !== document.body; a = a.parentElement) {
        const o = getComputedStyle(a).overflowX;
        if (o === 'auto' || o === 'scroll' || o === 'hidden' || o === 'clip') { own = true; break; }
      }
      if (own) continue;
      // a parent already listed carries its children
      if (he.parentElement && out.some((x) => x.startsWith('#' + (he.parentElement as HTMLElement).id + ' ') && (he.parentElement as HTMLElement).id)) continue;
      out.push((he.id ? '#' + he.id + ' ' : '') + he.tagName.toLowerCase() + '.' + String(he.className).split(' ')[0] + ' right ' + Math.round(r.right));
    }
    return { scrollWidth: document.documentElement.scrollWidth, width: vw, elements: out };
  });
}

/**
 * The controls a box cuts off without scrolling (the Metric group's Max at 320 px, until F-302), and a Top 5 row's name
 * that is not whole to read. pastTheEdge does not see either: their boxes hide what is past their edge.
 */
async function cutOff(page: Page, tab: string): Promise<string[]> {
  return page.evaluate((t) => {
    const out: string[] = [];
    const roots = [document.querySelector('header.report-header'), document.getElementById('filterBar'), document.getElementById('tab-' + t)];
    roots.forEach((root) => (root ? Array.from(root.querySelectorAll('button, input, select')) : []).forEach((el) => {
      const r = el.getBoundingClientRect();
      if (r.width === 0 || r.height === 0 || el.closest('table')) return;   // a table scrolls in its own box
      for (let a = el.parentElement; a && a !== document.body; a = a.parentElement) {
        const o = getComputedStyle(a).overflowX;
        if (o === 'auto' || o === 'scroll') return;
        const b = a.getBoundingClientRect();
        if ((o === 'hidden' || o === 'clip') && (r.right > b.right + 1 || r.left < b.left - 1)) {
          out.push(`${el.tagName.toLowerCase()} "${(el.textContent || el.id).trim()}" is cut by ${a.id || a.className}`);
          return;
        }
      }
    }));
    document.querySelectorAll('#tab-' + t + ' .top-sampler-name').forEach((n) => {
      if (n.clientWidth < 60 || n.scrollWidth > n.clientWidth + 1) out.push(`the Top 5 name "${n.textContent}" shows ${n.clientWidth} of ${n.scrollWidth} px`);
    });
    return out;
  }, tab);
}

[320, 768].forEach((width, wi) => {
  ['E26', 'E02'].forEach((id, ii) => {
    test(`[${checkId(39 + wi * 2 + ii)}] [R] reflow: at ${width} px no tab of ${id} but Server reaches past the window, and nothing is cut off (F-302)`, async ({ browser }) => {
      const { context, page } = await openReport(browser, id, MODES[0], { width, height: 800 });
      try {
        const tabs = (await visibleTabs(page)).filter((t) => t !== 'server');
        const problems: string[] = [];
        for (const tab of tabs) {
          await page.evaluate((t) => (document.querySelector(`.tab-btn[data-tab="${t}"]`) as HTMLElement).click(), tab);
          await settle(page);
          const r = await pastTheEdge(page);
          for (const e of r.elements) problems.push(`${tab}: ${e} (window ${r.width}, page ${r.scrollWidth})`);
          if (width === 320) for (const c of await cutOff(page, tab)) problems.push(`${tab}: ${c}`);
        }
        expect(problems).toEqual([]);
        if (width === 320) {
          // a chip's colours open inside the window, whichever chip it is
          await showTab(page, 'summary');
          // a button each; Σ Total's dot is only a mark, its colour is fixed
          const dots = page.locator('#samplerFilterList button.sampler-color-dot:visible');
          const popup = page.locator('.color-picker-popup.open');
          const count = await dots.count();
          expect(count, 'chips with a colour to pick').toBeGreaterThan(0);
          for (let i = 0; i < Math.min(4, count); i++) {
            await dots.nth(i).focus();
            await page.keyboard.press('Enter');
            await expect(popup, `the picker of chip ${i + 1}`).toBeVisible();
            const box = (await popup.boundingBox())!;
            expect(box.x >= 0 && box.x + box.width <= width, `the picker of chip ${i + 1}: ${box.x} to ${box.x + box.width}`).toBe(true);
            await page.keyboard.press('Escape');
            await expect(popup, `the picker of chip ${i + 1} after Escape`).toHaveCount(0);
          }
        }
      } finally {
        await context.close();
      }
    });
  });
});

test('[WIR-W24-055] [R] reflow: Compare\'s note opens inside a window of 320 to 768 px, and the page does not scroll sideways (F-302)', async ({ browser }) => {
  for (const width of [320, 400, 560, 768]) {
    const { context, page } = await openReport(browser, 'CMP', MODES[0], { width, height: 800 });
    try {
      await showTab(page, 'compare');
      const pageWide = () => page.evaluate(() => document.documentElement.scrollWidth);
      const before = await pageWide();
      await page.focus('#thP95');
      await page.keyboard.press('Shift+Tab');
      await expect(page.locator('.info-icon')).toBeFocused();
      const note = await page.evaluate(() => {
        const icon = document.querySelector('.info-icon')!, s = getComputedStyle(icon, '::after');
        const from = icon.getBoundingClientRect().left + parseFloat(s.left);
        return { open: s.content !== 'none', from, to: from + parseFloat(s.width) };
      });
      expect(note.open, `${width} px: the note is open`).toBe(true);
      expect(note.from >= 0 && note.to <= width, `${width} px: the note goes from ${note.from} to ${note.to}`).toBe(true);
      expect(await pageWide(), `${width} px: the page is no wider with it`).toBe(before);
    } finally {
      await context.close();
    }
  }
});

// ---------------------------------------------------------------- charts (1.1.1)

/**
 * The charts with no text alternative: a drawn ECharts chart whose box has no name with a role that carries one, on the
 * tab now shown. The role is application and not img, since the chart takes keys (WIR-W24-052). 1.1.1: "All non-text
 * content ... has a text alternative".
 */
async function chartsWithoutText(page: Page, tab: string): Promise<string[]> {
  return page.evaluate((t) => {
    const w = window as unknown as { echarts: { getInstanceByDom: (el: Element) => unknown } };
    return Array.from(document.querySelectorAll('#tab-' + t + ' [_echarts_instance_]')).filter((el) => {
      if (!w.echarts.getInstanceByDom(el)) return false;
      return !(el.getAttribute('aria-label') || '').trim() || !['img', 'application'].includes(el.getAttribute('role') || '');
    }).map((el) => el.id);
  }, tab);
}

test('[WIR-W24-043] [R] charts: every chart says to a screen reader what it is, its range and its lines (F-292)', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E02', MODES[0]);
  try {
    const none: string[] = [];
    for (const tab of ['summary', 'timeline', 'errors', 'samplers']) {
      await showTab(page, tab);
      if (tab === 'samplers') {
        await page.click('#samplerTable tbody tr[data-sampler] td:nth-child(3)');
        await expect(page.locator('.sampler-detail-row [_echarts_instance_]').first()).toBeVisible();
      }
      expect(await page.locator(`#tab-${tab} [_echarts_instance_]`).count(), `${tab} has charts`).toBeGreaterThan(0);
      none.push(...await chartsWithoutText(page, tab));
    }
    expect(none).toEqual([]);
    await showTab(page, 'timeline');
    const name = () => page.getAttribute('#response-time-chart', 'aria-label');
    const whole = await name();
    expect(whole).toMatch(/^Response Time Over Time, line chart, \d\d:\d\d:\d\d to \d\d:\d\d:\d\d, \d+ lines: /);
    // a zoom on another chart is in its name too
    await page.focus('#throughput-chart');
    await page.keyboard.press('+');
    expect(await name(), 'the part now shown').not.toBe(whole);
  } finally {
    await context.close();
  }
});

// ---------------------------------------------------------------- planted faults: each check must find its fault

test('[WIR-W24-101] planted: axe finds a control that lost its name, a text colour dropped under 4.5:1, and a ticked chip dimmed', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E26', MODES[0]);
  try {
    await showTab(page, 'summary');
    // 1. a tab button that loses its name
    await page.evaluate(() => {
      const b = document.querySelector('.tab-btn[data-tab="timeline"]') as HTMLElement;
      b.textContent = '';
    });
    // 2. the Summary tiles' labels made pale (#9ca3af on white, 2.54:1)
    await page.addStyleTag({ content: '#tab-summary .card-label { color: #9ca3af !important; }' });
    // 3. a ticked chip faded, as an unticked one was before its look was given a colour
    await page.evaluate(() => {
      const l = document.querySelector('#samplerFilterList label.checked') as HTMLElement;
      l.style.opacity = '0.45';
    });
    await settle(page);
    const r = await scan(page, 'light', 'planted');
    const text = r.unexplained.join('\n');
    expect(text, 'the nameless tab button is found').toMatch(/button-name.*data-tab="timeline"/);
    expect(text, 'the pale tile labels are found').toMatch(/color-contrast.*#9ca3af/);
    expect(text, 'the faded chip is found').toMatch(/color-contrast.*sampler-name/);
  } finally {
    await context.close();
  }
});

test('[WIR-W24-102] planted: the palette check finds a colour under 3:1 in either theme', async ({ browser }) => {
  for (const [mode, planted] of [[MODES[1], '#2a3a55'], [MODES[0], '#56b4e9']] as const) {
    const { context, page } = await openReport(browser, 'E02', mode);
    try {
      await showTab(page, 'timeline');
      await page.evaluate(([dark, colour]) => {
        const s = (window as unknown as { WIR: { chartStyle: { paletteFor: (n: string, dark: boolean) => string[] } } }).WIR.chartStyle;
        s.paletteFor('okabe-ito', dark as boolean)[1] = colour as string;
      }, [mode.dark, planted] as const);
      const r = await underThree(page, 'okabe-ito');
      expect(r.under, `${planted} is found in ${mode.name}`).toContain(planted);
      expect(r.drawnUnder, `${planted} is found on a chart in ${mode.name}`).toContain(planted);
    } finally {
      await context.close();
    }
  }
});

test('[WIR-W24-107] planted: the switched-off check finds a chip and an x faded again', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E02', MODES[0]);
  try {
    await showTab(page, 'samplers');
    await page.addStyleTag({ content: '.filter-sampler-list label:not(.checked) { opacity: 0.45; } .wir-row-hide { opacity: 0.55; }' });
    await settle(page);
    for (const selector of ['#samplerFilterList label:not(.checked) .sampler-name', '#samplerTable .wir-row-hide']) {
      const drawn = await drawnContrast(page, selector);
      expect(drawn.length, `${selector} is drawn`).toBeGreaterThan(0);
      expect(Math.min(...drawn.map((d) => d.ratio)), selector).toBeLessThan(4.5);
    }
  } finally {
    await context.close();
  }
});

test('[WIR-W24-103] planted: the reflow check finds a header that no longer wraps at 768 px', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E02', MODES[0], { width: 768, height: 800 });
  try {
    await page.addStyleTag({ content: '.report-header h1 { white-space: nowrap; min-width: 1100px; }' });
    await settle(page);
    const r = await pastTheEdge(page);
    expect(r.elements.join('\n')).toMatch(/h1/);
  } finally {
    await context.close();
  }
});

test('[WIR-W24-104] planted: the chart check finds a chart that lost its name or its role', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E02', MODES[0]);
  try {
    await showTab(page, 'timeline');
    expect(await chartsWithoutText(page, 'timeline')).toEqual([]);
    await page.evaluate(() => {
      document.getElementById('throughput-chart')!.removeAttribute('aria-label');
      document.getElementById('scatter-chart')!.removeAttribute('role');
    });
    expect((await chartsWithoutText(page, 'timeline')).sort()).toEqual(['scatter-chart', 'throughput-chart']);
  } finally {
    await context.close();
  }
});
