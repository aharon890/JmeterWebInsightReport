import { test, expect, type Page } from '@playwright/test';
import { MODES, openReport, visibleTabs, showTab, settle, CANDIDATE } from './a11y-lib';
import { MAC, pressTab } from './helpers';

/**
 * Usable with a keyboard alone (M-WIR-USABILITY-01, check family W24), WCAG 2.1 A and AA:
 *
 *   - 2.1.1 and 2.1.2: Tab from the top of each tab the report offers walks every control there and comes back round,
 *     never held in one place; what a pointer can use there (a pointer cursor, an onclick, a drag handle: the page's
 *     own sign that a thing is clickable) is reached by the walk, itself or through a control it labels;
 *   - 2.4.7: every stop shows its focus (an outline drawn, or, where the page draws none, a border that changes), and
 *     its middle can be seen: no fixed bar and no box's edge hides it;
 *   - 4.1.2: a control that shows a state shows it to assistive tech too: the open tab, the chosen button of each
 *     toggle group, the header's two mode toggles; and each header toggle has a name that says what it does.
 *
 * Today's gaps are pinned and name their candidate, so the gate stays green and a change shows; each check also runs
 * on a planted fault and must find it.
 *
 * made with love for performance testing
 */

test.describe.configure({ timeout: 180000 });

const KEY_CANDIDATE = {
  state: CANDIDATE.state,
  hiddenFocus: CANDIDATE.hiddenFocus,
  names: CANDIDATE.selectName,
};

interface Stop { key: string; desc: string; outline: boolean; borderChanged: boolean; hidden: string | null; pastEdge: boolean }

/**
 * Tabs from the page's top (a click on its empty corner, as a reader puts the caret there) until focus comes back to
 * the first stop or leaves the page. Each stop is marked in the page (data-w24-stop), so the pointer sweep can ask
 * whether the walk reached a thing.
 */
async function walk(page: Page, max = 900): Promise<{ stops: Stop[]; trapped: string | null; ended: string }> {
  await page.evaluate(() => document.querySelectorAll('[data-w24-stop]').forEach((e) => e.removeAttribute('data-w24-stop')));
  // a mark of this walk only: every stop is numbered afresh, so a stop of an earlier walk cannot read as a repeat
  // from the page's top: a click in its corner, with the page scrolled back up first (a click lower down would
  // start the walk there)
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.mouse.click(1, 1);
  await page.mouse.move(1, 1);
  const stops: Stop[] = [];
  const seen = new Map<string, number>();
  let trapped: string | null = null;
  let ended = 'limit';
  for (let i = 0; i < max; i++) {
    await pressTab(page);
    const s = await page.evaluate(async (n) => {
      const a = document.activeElement as HTMLElement | null;
      if (!a || a === document.body || a === document.documentElement) return null;
      // WebKit scrolls to the focused control a moment after the key: read it where it comes to rest
      for (let t = 0; t < 30; t++) {
        const b = a.getBoundingClientRect();
        if (b.bottom > 0 && b.top + b.height / 2 < innerHeight) break;
        await new Promise((r) => requestAnimationFrame(r));
      }
      const again = a.getAttribute('data-w24-stop');
      if (again !== null) return { key: again, desc: '', outline: true, borderChanged: true, hidden: null };
      a.setAttribute('data-w24-stop', String(n));
      const cs = getComputedStyle(a);
      const outline = cs.outlineStyle !== 'none' && parseFloat(cs.outlineWidth) >= 1;
      // where no outline is drawn, the border must change with focus: read it focused, then without the focus styles
      // (an unfocused copy beside it, same classes and place: blurring the control itself can make the page redraw)
      let borderChanged = false;
      if (!outline && a.parentElement) {
        const focused = cs.borderTopColor + cs.borderBottomColor + cs.boxShadow;
        const copy = a.cloneNode(false) as HTMLElement;
        copy.removeAttribute('id');
        copy.style.visibility = 'hidden';
        copy.style.position = 'absolute';
        a.parentElement.insertBefore(copy, a.nextSibling);
        const c2 = getComputedStyle(copy);
        const rest = c2.borderTopColor + c2.borderBottomColor + c2.boxShadow;
        copy.remove();
        borderChanged = focused !== rest;
      }
      // its middle must be this control: not under a fixed bar, not past a box's edge
      const r = a.getBoundingClientRect();
      let hidden: string | null = null;
      if (r.width > 0 && r.height > 0) {
        const x = Math.min(Math.max(r.left + r.width / 2, 0), innerWidth - 1);
        const y = Math.min(Math.max(r.top + r.height / 2, 0), innerHeight - 1);
        const top = document.elementFromPoint(x, y);
        if (top && top !== a && !a.contains(top) && !(a.tagName === 'LABEL' && a.contains(top))) {
          hidden = top.tagName.toLowerCase() + (top.id ? '#' + top.id : '') + '.' + String((top as HTMLElement).className || '').split(' ')[0];
        }
      }
      // past the right edge of the box it scrolls in: what the known fault below is
      let pastEdge = false;
      for (let b = a.parentElement; b; b = b.parentElement) {
        if (['auto', 'scroll'].includes(getComputedStyle(b).overflowX) && r.left + r.width / 2 > b.getBoundingClientRect().left + b.clientLeft + b.clientWidth) pastEdge = true;
      }
      const desc = a.tagName.toLowerCase() + (a.id ? '#' + a.id : '') + '.' + String(a.className || '').split(' ')[0]
        + ' "' + ((a.getAttribute('aria-label') || a.textContent || (a as HTMLInputElement).placeholder || '').trim().slice(0, 30)) + '"';
      return { key: String(n), desc, outline, borderChanged, hidden, pastEdge };
    }, i);
    if (!s) { ended = 'left the page'; break; }
    const at = seen.get(s.key);
    if (at !== undefined) {
      if (at === 0) { ended = 'came round'; break; }
      // Headless Firefox does not come round: with nothing to go on to it stays on the page's last control, on a plain page of
      // three buttons too (2026-12-24). A repeat with a control still to come is a trap, as elsewhere.
      if (at === stops.length - 1 && page.context().browser()?.browserType().name() === 'firefox' && await nothingAfterFocus(page)) { ended = 'the end of the page'; break; }
      trapped = `${s.desc} came back after ${stops.length - at} stops, not the first stop`;
      ended = 'trapped';
      break;
    }
    seen.set(s.key, stops.length);
    stops.push(s);
  }
  return { stops, trapped, ended };
}

/** No control the Tab key could still reach stands after the focused one. */
async function nothingAfterFocus(page: Page): Promise<boolean> {
  return page.evaluate(() => {
    const a = document.activeElement!;
    return !Array.from(document.querySelectorAll<HTMLElement>('a[href], button, input, select, textarea, summary, [tabindex]')).some((e) =>
      (a.compareDocumentPosition(e) & Node.DOCUMENT_POSITION_FOLLOWING) && e.tabIndex >= 0 && !(e as HTMLButtonElement).disabled
      && e.getClientRects().length > 0 && getComputedStyle(e).visibility !== 'hidden');
  });
}

/**
 * What a pointer can use in the header, the tab bar, the filter bar and the open tab, and the walk did not reach:
 * the thing itself was no stop, no ancestor was (a control's own parts), and it is not a label of a control that was.
 * A container whose own action differs from its children's (a table row that opens its charts) is not reached
 * through a button inside it. One entry per unreached thing; its parts are not listed again.
 */
async function unreached(page: Page, tab: string): Promise<string[]> {
  return page.evaluate((t) => {
    const roots = [document.querySelector('header.report-header'), document.getElementById('tabNav'),
      document.getElementById('filterBar'), document.getElementById('tab-' + t)];
    const out: Element[] = [];
    const reached = (el: Element) => {
      for (let e: Element | null = el; e; e = e.parentElement) if (e.hasAttribute('data-w24-stop')) return true;
      if (el.tagName === 'LABEL') {
        const c = (el as HTMLLabelElement).control;
        if (c && c.hasAttribute('data-w24-stop')) return true;
      }
      // a row that opens: the button in it that says so (aria-expanded) does what a click on the row does
      if (el.tagName === 'TR') return !!el.querySelector('.wir-row-open[aria-expanded][data-w24-stop]');
      // a heading: its button sorts, and where the mouse can move the column or change its width, has the keys for that too
      // (WIR-W24-054). One without words, over the rows' × and ▼, has nothing to sort: its hand is the look all headings share, and
      // that such a column can be made wider with the mouse alone is known and left, for it holds one sign
      const th = el.closest('thead th');
      if (th) {
        const byMouse = th.getAttribute('draggable') === 'true' || !!th.querySelector('.col-resize-handle');
        if (!th.textContent!.trim()) return (el === th || el.matches('.col-resize-handle')) && !th.querySelector('button, a, input');
        return !!th.querySelector('.wir-sort-btn' + (byMouse ? '[aria-keyshortcuts]' : '') + '[data-w24-stop]');
      }
      return false;
    };
    for (const root of roots) {
      if (!root) continue;
      for (const el of Array.from(root.querySelectorAll('*'))) {
        const he = el as HTMLElement;
        if (he.offsetParent === null) continue;
        const r = he.getBoundingClientRect();
        if (r.width < 2 || r.height < 2) continue;
        const cs = getComputedStyle(he);
        if (cs.visibility === 'hidden' || Number(cs.opacity) === 0) continue;
        const own = he.hasAttribute('onclick') || he.getAttribute('draggable') === 'true';
        const cursor = cs.cursor;
        const parentCursor = he.parentElement ? getComputedStyle(he.parentElement).cursor : '';
        const pointer = ['pointer', 'grab', 'move', 'help', 'col-resize'].includes(cursor) && cursor !== parentCursor;
        if (!own && !pointer) continue;
        if (reached(he)) continue;
        if (out.some((o) => o.contains(he))) continue;
        out.push(he);
      }
    }
    return out.map((e) => {
      const he = e as HTMLElement;
      return he.tagName.toLowerCase() + (he.id ? '#' + he.id : '') + '.' + String(he.className || '').split(' ')[0]
        + (he.hasAttribute('onclick') ? '[onclick]' : '') + (he.getAttribute('draggable') === 'true' ? '[draggable]' : '')
        + ' ' + getComputedStyle(he).cursor;
    });
  }, tab);
}

/**
 * The lists that are one stop of the Tab key: from that stop the arrow keys go over the rest, and each is marked as the
 * walk marks its own. Returns what the lists held.
 */
async function walkLists(page: Page): Promise<number> {
  const stops = page.locator('#samplerFilterList [tabindex="0"]:visible, .tab-panel.active .wir-row-open[tabindex="0"]:visible');
  const mark = () => page.evaluate(() => {
    const a = document.activeElement!;
    if (a.hasAttribute('data-w24-list')) return false;
    a.setAttribute('data-w24-list', '');
    a.setAttribute('data-w24-stop', 'list');
    return true;
  });
  await page.evaluate(() => document.querySelectorAll('[data-w24-list]').forEach((e) => e.removeAttribute('data-w24-list')));
  let held = 0;
  for (let i = 0; i < await stops.count(); i++) {
    await stops.nth(i).focus();
    await page.keyboard.press('Home');
    while (await mark()) {
      held++;
      await page.keyboard.press('ArrowRight');
    }
  }
  return held;
}

/**
 * Where today's walk shows a stop it hides: K2's Requests table, its last column's ⊕ past the table box's edge. Which
 * control sits on that edge follows the width of the system font, so on macOS it is two others, of the same fault.
 */
const HIDDEN_KNOWN: Array<{ id: string; tab: string; re: RegExp; onlyPastEdge?: boolean }> = [
  { id: 'K2', tab: 'samplers', re: /^button\.wir-seed-btn "⊕"$/ },
  // E02 is a live run, so its numbers, and with them its columns, are other ones each time it is built: on 2026-12-23 the
  // table came out 11 px wider than its box (1177 in 1166). Only where the button lies past the box's edge
  { id: 'E02', tab: 'samplers', re: /^button\.wir-seed-btn "⊕"$/, onlyPastEdge: true },
  ...(MAC ? [
    { id: 'K2', tab: 'samplers', re: /^button#samplerTable-sort-14\.wir-sort-btn "Apdex"$/ },
    { id: 'E25', tab: 'asserts', re: /^button\.wir-link "Disable"$/ },
  ] : []),
];

/**
 * The window made as wide as it takes for K2's last ⊕ to lie half past the table box's edge, where Chromium leaves it when it
 * takes focus. Left to the fonts and the headings' words, the table once met that by chance: with the Aggregate Report's
 * longer names the button lies wholly past the edge at 1280 px, and any browser scrolls it into sight.
 */
async function lastButtonOnTheEdge(page: Page): Promise<void> {
  const past = () => page.evaluate(() => {
    const table = document.getElementById('samplerTable')!;
    const box = table.closest('.table-wrapper') as HTMLElement;
    const edge = box.getBoundingClientRect().left + box.clientLeft + box.clientWidth;
    return Math.max(...Array.from(table.querySelectorAll('.wir-seed-btn')).map((b) => {
      const r = b.getBoundingClientRect();
      return r.left + r.width / 2 - edge;
    }));
  });
  const size = page.viewportSize()!;
  await page.setViewportSize({ width: size.width + Math.round(await past() - 3), height: size.height });
  await page.waitForTimeout(300);
  const now = await past();
  expect(now, 'the last ⊕\'s middle is just past the edge').toBeGreaterThan(0);
  expect(now).toBeLessThan(6);
}

/** Where no outline is drawn and the border's change is the focus (the search boxes, the Notes textarea). */
const WALKS: Array<{ id: string; tabs?: string[] }> = [
  { id: 'E26' },
  { id: 'E02', tabs: ['samplers', 'errors'] },
  { id: 'CMP', tabs: ['compare'] },
  { id: 'K2', tabs: ['samplers', 'tool'] },
  { id: 'E25', tabs: ['asserts'] },
];

WALKS.forEach((w, wi) => {
  test(`[WIR-W24-${String(44 + wi).padStart(3, '0')}] keyboard: Tab walks every ${w.tabs ? w.tabs.join(' and ') + ' tab' : 'tab'} of ${w.id}, comes round, shows each focus, and reaches what a pointer can use, but the pinned ones`, async ({ browser }) => {
    const { context, page } = await openReport(browser, w.id, MODES[0]);
    try {
      const tabs = w.tabs || await visibleTabs(page);
      const problems: string[] = [];
      const pinned = new Set<string>();
      for (const tab of tabs) {
        await showTab(page, tab);
        if (w.id === 'K2' && tab === 'samplers') await lastButtonOnTheEdge(page);
        const r = await walk(page);
        const inLists = await walkLists(page);
        if (tab === 'samplers') expect(inLists, 'the chips and the rows, by the arrow keys').toBeGreaterThan(5);
        if (r.stops.length < 10) problems.push(`${tab}: only ${r.stops.length} stops`);
        if (r.ended === 'trapped' || r.ended === 'limit') problems.push(`${tab}: ${r.trapped || 'the walk did not come round in 900 presses'}`);
        for (const s of r.stops) {
          if (!s.outline && !s.borderChanged) problems.push(`${tab}: no focus shown on ${s.desc}`);
          if (s.hidden) {
            if (HIDDEN_KNOWN.some((h) => h.id === w.id && h.tab === tab && h.re.test(s.desc) && (!h.onlyPastEdge || s.pastEdge))) pinned.add(KEY_CANDIDATE.hiddenFocus);
            else problems.push(`${tab}: ${s.desc} is focused under ${s.hidden}`);
          }
        }
        for (const u of await unreached(page, tab)) problems.push(`${tab}: a pointer can use ${u}, the keyboard never reaches it`);
      }
      expect(problems).toEqual([]);
      // Chromium alone leaves a focused button more than half past the box's edge; WebKit and Firefox scroll it into sight (the three
      // on one machine's fonts, six window widths, 2026-12-24)
      if (w.id === 'K2' && tabs.includes('samplers')) expect(pinned.has(KEY_CANDIDATE.hiddenFocus), `${KEY_CANDIDATE.hiddenFocus} pinned on K2`).toBe(browser.browserType().name() === 'chromium');
    } finally {
      await context.close();
    }
  });
});

test('[WIR-W24-049] [R] keyboard: a request is picked, coloured and opened, and an error\'s details too, without a mouse (F-262)', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E26', MODES[0]);
  try {
    // a chip and its colour
    await showTab(page, 'summary');
    const chips = page.locator('#samplerFilterList label:visible');
    const box = chips.nth(1).getByRole('checkbox');
    const name = await chips.nth(1).locator('.sampler-name').innerText();
    await expect(box).toHaveAccessibleName(name);
    await page.locator('#samplerFilterList [tabindex="0"]').focus();
    await page.keyboard.press('Home');
    await page.keyboard.press('ArrowRight');
    await expect(box).toBeFocused();
    await page.keyboard.press('Space');
    await expect(box).not.toBeChecked();
    await expect(chips.nth(1)).not.toHaveClass(/checked/);
    await page.keyboard.press('Space');
    await expect(box).toBeChecked();
    await page.keyboard.press('ArrowRight');
    await page.keyboard.press('Enter');
    const picker = page.getByRole('dialog', { name: 'Colour of ' + name });
    await expect(picker).toBeVisible();
    await expect(picker.locator('.color-swatch.selected')).toBeFocused();
    await page.keyboard.press('End');
    const picked = await page.evaluate(() => getComputedStyle(document.activeElement!).backgroundColor);
    await page.keyboard.press('Enter');
    await expect(picker).toBeHidden();
    const dot = page.getByRole('button', { name: 'Colour of ' + name });
    await expect(dot).toBeFocused();
    await expect(dot).toHaveCSS('background-color', picked);
    await expect(box, 'the chip was not pressed with it').toBeChecked();
    await page.keyboard.press('Enter');
    await page.keyboard.press('Escape');
    await expect(picker).toBeHidden();
    await expect(dot).toBeFocused();
    // a row of each table
    for (const [tab, table, opened] of [['samplers', '#samplerTable', '.sampler-detail-row'], ['errors', '#errorDetailsTable', '.error-detail-row']]) {
      await showTab(page, tab);
      await page.locator(table + ' .wir-row-open[tabindex="0"]').focus();
      await page.keyboard.press('Home');
      await page.keyboard.press('ArrowDown');
      const second = page.locator(table + ' tbody tr[onclick] .wir-row-open').nth(1);
      await expect(second).toBeFocused();
      await expect(second).toHaveAttribute('aria-expanded', 'false');
      await page.keyboard.press('Enter');
      await expect(page.locator(table + ' ' + opened)).toHaveCount(1);
      await expect(second).toHaveAttribute('aria-expanded', 'true');
      await expect(second).toBeFocused();
      await page.keyboard.press('Space');
      await expect(page.locator(table + ' ' + opened)).toHaveCount(0);
    }
  } finally {
    await context.close();
  }
});

test('[WIR-W24-054] [R] keyboard: a chart, a column and a column\'s width are moved without a mouse, and are as they were left after a reload (F-286)', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E26', MODES[0]);
  try {
    const charts = () => page.$$eval('#timelineChartContainer .timeline-chart-section', (ss) => ss.map((x) => x.getAttribute('data-chart-id')));
    const columns = () => page.$$eval('#samplerTable thead th', (ts) => ts.map((x) => x.getAttribute('data-col-id')));
    const width = () => page.$eval('#samplerTable th[data-col-id="1"]', (th) => th.getBoundingClientRect().width);
    await showTab(page, 'timeline');
    const was = await charts();
    const handle = page.locator(`[data-chart-id="${was[0]}"] .chart-drag-handle`);
    await handle.focus();
    await page.keyboard.press('ArrowDown');
    await expect(handle).toBeFocused();
    expect((await charts()).slice(0, 2)).toEqual([was[1], was[0]]);
    await showTab(page, 'samplers');
    const sort = page.locator('#samplerTable th[data-col-id="1"] .wir-sort-btn');
    await sort.focus();
    await page.keyboard.press('Alt+ArrowRight');
    await expect(sort).toBeFocused();
    expect((await columns()).slice(0, 3)).toEqual(['0', '2', '1']);
    expect(await page.locator('#samplerTable tbody tr[data-sampler] td:nth-child(2)').first().innerText(), 'the cells went with it').not.toBe('');
    const before = await width();
    for (let i = 0; i < 3; i++) await page.keyboard.press('Alt+Shift+ArrowRight');
    expect(await width()).toBeCloseTo(Math.round(before) + 48, 0);
    await expect(page.locator('#resetWidthsBtn')).toBeVisible();
    await page.reload();
    await showTab(page, 'samplers');
    expect((await charts()).slice(0, 2)).toEqual([was[1], was[0]]);
    expect((await columns()).slice(0, 3)).toEqual(['0', '2', '1']);
    expect(await width()).toBeCloseTo(Math.round(before) + 48, 0);
  } finally {
    await context.close();
  }
});

test('[WIR-W24-053] [R] keyboard: Compare\'s i says its words while the keyboard is on it, and Escape closes them; a name cut in its column is whole then (F-262, F-286)', async ({ browser }) => {
  let { context, page } = await openReport(browser, 'CMP', MODES[0]);
  const words = (selector: string) => page.evaluate((s) => getComputedStyle(document.querySelector(s)!, '::after').content, selector);
  try {
    await showTab(page, 'compare');
    const title = await page.getAttribute('.info-icon', 'title');
    expect(await words('.info-icon')).toBe('none');
    await page.focus('#thP95');
    await page.keyboard.press('Shift+Tab');
    await expect(page.locator('.info-icon')).toBeFocused();
    expect(await words('.info-icon')).toContain(title!.slice(0, 20));
    await page.keyboard.press('Escape');
    expect(await words('.info-icon')).toBe('none');
    // opened by itself, the first press keeps it open when the keyboard goes on
    await page.keyboard.press('Tab');
    await page.keyboard.press('Shift+Tab');
    await page.keyboard.press('Enter');
    await page.keyboard.press('Tab');
    expect(await words('.info-icon'), 'kept').toContain(title!.slice(0, 20));
    const lines = (space: string) => page.evaluate((s) => {
      const icon = document.querySelector('.info-icon')!;
      document.head.insertAdjacentHTML('beforeend', `<style>.info-icon.expanded::after { white-space: ${s} !important; }</style>`);
      return parseFloat(getComputedStyle(icon, '::after').height);
    }, space);
    const shown = await page.evaluate(() => parseFloat(getComputedStyle(document.querySelector('.info-icon')!, '::after').height));
    expect(title, 'the note has paragraphs').toContain('\n\n');
    expect(shown, 'and shows them').toBeGreaterThan(await lines('normal') + 20);
  } finally {
    await context.close();
  }
  ({ context, page } = await openReport(browser, 'K2', MODES[0]));
  try {
    await showTab(page, 'samplers');
    const cut = () => page.evaluate(() => {
      const text = document.activeElement!.parentElement!.querySelector('.sampler-name-text')!;
      return text.scrollWidth > text.clientWidth + 1;
    });
    // a column made narrow, as a reader's own width does
    await page.addStyleTag({ content: '#samplerTable td.sampler-name-td, #samplerTable .sampler-name-cell { max-width: 160px !important; min-width: 0 !important; }' });
    const row = await page.evaluate(() => Array.from(document.querySelectorAll('#samplerTable .wir-row-open')).findIndex((b) => {
      const text = b.parentElement!.querySelector('.sampler-name-text')!;
      return b.getClientRects().length > 0 && text.scrollWidth > text.clientWidth + 1;
    }));
    expect(row, 'a name is cut').toBeGreaterThanOrEqual(0);
    await page.locator('#samplerTable .wir-row-open').nth(row).focus();
    await page.keyboard.press('Shift');   // the keyboard is in use: the ring shows
    expect(await cut(), 'the name under the keyboard is whole').toBe(false);
  } finally {
    await context.close();
  }
});

test('[WIR-W24-050] keyboard: the time range is set by a chart\'s own keys, and Reset gives the whole run back; its two boxes only show it (F-286)', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E26', MODES[0]);
  try {
    await showTab(page, 'timeline');
    const range = async () => [await page.inputValue('#timeRangeStart'), await page.inputValue('#timeRangeEnd')];
    const whole = await range();
    await page.focus('#timeRangeStart');
    await page.keyboard.type('2023-11-15 00:13:40');
    expect(await range(), 'the boxes are read-only').toEqual(whole);
    await page.focus('#response-time-chart');
    await page.keyboard.press('+');
    const zoomed = await range();
    expect(zoomed[0] > whole[0] && zoomed[1] < whole[1], `${zoomed} inside ${whole}`).toBe(true);
    await page.keyboard.press('Shift+ArrowRight');
    expect((await range())[0] > zoomed[0], 'the part shown moved on').toBe(true);
    await page.keyboard.press('0');
    expect(await range()).toEqual(whole);
  } finally {
    await context.close();
  }
});

test('[WIR-W24-056] [R] mouse: after a click Space, the arrows and Alt+Left are the page\'s, and a request\'s name can be marked (F-262, F-286)', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E02', MODES[0], { width: 1280, height: 500 });
  try {
    const scrolls = async (key: string, what: string) => {
      const at = await page.evaluate(() => { scrollTo(0, 0); return scrollY; });
      await page.keyboard.press(key);
      await expect.poll(() => page.evaluate(() => scrollY), { message: `${key} after a click on ${what}` }).toBeGreaterThan(at);
    };
    await showTab(page, 'samplers');
    const row = page.locator('#samplerTable tbody tr[data-sampler]').first(), panel = page.locator('#samplerTable .sampler-detail-row');
    await row.locator('.wir-row-open').click();
    await expect(panel).toHaveCount(1);
    await scrolls('ArrowDown', 'a request\'s ▼');
    await row.locator('.wir-row-open').click();
    await row.locator('.wir-row-open').click();
    await scrolls('Space', 'a request\'s ▼');
    await expect(panel, 'Space did not close the charts').toHaveCount(1);

    const name = row.locator('.sampler-name-text');
    await name.dblclick();
    expect((await page.evaluate(() => String(getSelection()))).trim(), 'a word of the name is marked').not.toBe('');
    expect(await name.innerText()).toContain((await page.evaluate(() => String(getSelection()))).trim());

    const chip = page.locator('#samplerFilterList label[data-sampler-name]').nth(1);
    await chip.locator('.sampler-name').click();
    await expect(chip.locator('input')).not.toBeChecked();
    await scrolls('ArrowDown', 'a chip');
    await scrolls('Space', 'a chip');
    await expect(chip.locator('input'), 'Space did not press it again').not.toBeChecked();

    const columns = () => page.$$eval('#samplerTable thead th', (ts) => ts.map((x) => x.getAttribute('data-col-id')).join());
    const was = await columns();
    await page.locator('#samplerTable th[data-col-id="1"] .wir-sort-btn').click();
    await page.evaluate(() => addEventListener('keydown', (e) => { (window as any).backIsTheBrowsers = !e.defaultPrevented; e.preventDefault(); }));
    await page.keyboard.press('Alt+ArrowLeft');
    expect(await page.evaluate(() => (window as any).backIsTheBrowsers), 'Alt+Left is the browser\'s Back').toBe(true);
    expect(await columns()).toBe(was);
  } finally {
    await context.close();
  }
});

test('[WIR-W24-058] [R] mouse: another window in between leaves the keys the page\'s after a click (F-262, F-286, F-297)', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E02', MODES[0], { width: 1280, height: 500 });
  try {
    // A browser without a window never leaves its page (Chromium says hasFocus() with Playwright's focus emulation off too), so
    // the page is told what a browser tells it then: the focus goes, and comes back to the same element
    const leaveAndReturn = () => page.evaluate(() => {
      const at = document.activeElement!;
      at.dispatchEvent(new FocusEvent('blur'));
      at.dispatchEvent(new FocusEvent('focusout', { bubbles: true }));
      window.dispatchEvent(new FocusEvent('blur'));
      window.dispatchEvent(new FocusEvent('focus'));
      at.dispatchEvent(new FocusEvent('focus'));
      at.dispatchEvent(new FocusEvent('focusin', { bubbles: true }));
    });
    await showTab(page, 'samplers');
    const panel = page.locator('#samplerTable .sampler-detail-row');
    await page.locator('#samplerTable .wir-row-open').first().click();
    await expect(panel).toHaveCount(1);
    await page.keyboard.press('ArrowDown');
    await leaveAndReturn();
    const at = await page.evaluate(() => { scrollTo(0, 0); return scrollY; });
    await page.keyboard.press('Space');
    await expect.poll(() => page.evaluate(() => scrollY), { message: 'Space scrolls the page' }).toBeGreaterThan(at);
    await expect(panel, 'and did not close the charts').toHaveCount(1);

    await showTab(page, 'timeline');
    await page.click('#throughput-chart', { position: { x: 200, y: 150 } });
    await page.keyboard.press('ArrowDown');
    await leaveAndReturn();
    await page.keyboard.press('ArrowDown');
    await expect(page.locator('#chartSays'), 'the arrow keys are not the chart\'s').toHaveText('');
  } finally {
    await context.close();
  }
});

test('[WIR-W24-057] [R] keyboard: a hover box longer than its chart is scrolled with Page Down, and read out in whole lines (F-297)', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'K2', MODES[0]);
  try {
    await showTab(page, 'timeline');
    // a chart low enough for any box, as fifty requests make it on a chart of any height
    await page.addStyleTag({ content: '#response-time-chart .wir-hover-box { max-height: 60px !important; }' });
    const id = 'response-time-chart', top = () => page.evaluate((i) => document.querySelector('#' + i + ' .wir-hover-box')!.scrollTop, id);
    // nine tenths of what is seen, or to the end where that is nearer
    const pageOn = () => page.evaluate((i) => {
      const box = document.querySelector('#' + i + ' .wir-hover-box')!;
      return Math.min(box.clientHeight * 0.9, box.scrollHeight - box.clientHeight);
    }, id);
    await page.focus('#' + id);
    await page.keyboard.press('ArrowRight');
    await expect.poll(async () => (await boxAndWords(page, id)).box).not.toBeNull();
    expect(await top()).toBe(0);
    const at = await page.evaluate(() => scrollY);
    await page.keyboard.press('PageDown');
    expect(await pageOn(), 'the box is longer than its chart').toBeGreaterThan(10);
    expect(Math.abs(await top() - await pageOn())).toBeLessThan(1);
    await page.keyboard.press('PageUp');
    expect(await top()).toBe(0);
    expect(await page.evaluate(() => scrollY), 'the page stays').toBe(at);
  } finally {
    await context.close();
  }
});

/** The hover box now shown on a chart, and what the page last read out. */
async function boxAndWords(page: Page, id: string): Promise<{ box: string | null; words: string }> {
  return page.evaluate((i) => {
    const box = document.querySelector('#' + i + ' .wir-hover-box') as HTMLElement | null;
    const cs = box && getComputedStyle(box);
    const shown = !!cs && cs.visibility !== 'hidden' && cs.display !== 'none' && Number(cs.opacity) > 0.9;
    return { box: shown ? box!.innerText : null, words: document.getElementById('chartSays')!.textContent || '' };
  }, id);
}

test('[WIR-W24-052] [R] keyboard: a chart\'s values are read out as its hover box shows them, its lines are switched, and a click leaves the keys to the page (F-297)', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E26', MODES[0]);
  try {
    await showTab(page, 'timeline');
    await page.keyboard.press('Tab');   // the keyboard is in use: after a click alone the browser shows no focus on a chart
    for (const id of ['response-time-chart', 'percentile-bar-chart', 'scatter-chart', 'heatmap-chart']) {
      await page.focus('#' + id);
      const help = await page.evaluate((i) => getComputedStyle(document.getElementById(i)!, '::after').content, id);
      expect(help, `${id}: its keys are shown while the keyboard is on it`).toContain('Left and right: the values');
      await page.keyboard.press('ArrowRight');
      await page.keyboard.press('ArrowRight');
      await expect.poll(async () => (await boxAndWords(page, id)).box, { message: id + ': the hover box' }).not.toBeNull();
      const { box, words } = await boxAndWords(page, id);
      const figures = (text: string) => text.match(/\d+(?:[.:]\d+)*/g) || [];
      expect(figures(words).length, `${id}: ${words}`).toBeGreaterThan(1);
      expect(figures(words), id + ': what is read out is what the box shows').toEqual(figures(box!));
      await page.keyboard.press('Escape');
      await expect.poll(async () => (await boxAndWords(page, id)).box, { message: id + ': Escape closes the box' }).toBeNull();
    }
    // the first line of the legend, off and on again
    const id = 'response-time-chart';
    const shown = () => page.evaluate((i) => {
      const w = window as unknown as { echarts: any };
      return Object.values(w.echarts.getInstanceByDom(document.getElementById(i)).getOption().legend[0].selected || {}).filter((on) => on === false).length;
    }, id);
    await page.focus('#' + id);
    await page.keyboard.press('ArrowDown');
    expect((await boxAndWords(page, id)).words).toMatch(/: shown, Enter hides it$/);
    await page.keyboard.press('Enter');
    expect(await shown()).toBe(1);
    await page.keyboard.press('Space');
    expect(await shown()).toBe(0);
    // a chart the mouse clicked: Down scrolls the page, as before
    await page.keyboard.press('Tab');
    await page.locator('#' + id).scrollIntoViewIfNeeded();
    await page.click('#' + id, { position: { x: 200, y: 150 } });
    const at = await page.evaluate(() => scrollY);
    await page.keyboard.press('ArrowDown');
    await expect.poll(() => page.evaluate(() => scrollY)).toBeGreaterThan(at);
  } finally {
    await context.close();
  }
});

/** The open tab, each toggle group's chosen button and the header's mode toggles: their state as assistive tech reads it. */
async function states(page: Page): Promise<{ tabs: string[]; groups: string[]; header: string[] }> {
  return page.evaluate(() => {
    const said = (el: Element) => el.getAttribute('aria-selected') === 'true' || el.getAttribute('aria-current') === 'true'
      || el.getAttribute('aria-current') === 'page' || el.getAttribute('aria-pressed') === 'true' || el.getAttribute('aria-checked') === 'true';
    const tabs = Array.from(document.querySelectorAll('.tab-btn.active')).filter((b) => !said(b)).map((b) => (b as HTMLElement).dataset.tab || '');
    const groups = Array.from(document.querySelectorAll('#filterBar .filter-btn-group')).map((g) => {
      const on = g.querySelector('.active');
      return on && !said(on) ? (g.id || g.className) + ': ' + (on.textContent || '').trim() : '';
    }).filter(Boolean);
    const header = ['cbModeToggle', 'darkModeToggle'].map((id) => {
      const b = document.getElementById(id);
      return b && !b.hasAttribute('aria-pressed') && !b.hasAttribute('aria-checked') ? id : '';
    }).filter(Boolean);
    return { tabs, groups, header };
  });
}

test('[WIR-W24-051] state: the open tab, each toggle group\'s choice and the header\'s mode toggles say their state to assistive tech, but the pinned ones', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E26', MODES[0]);
  try {
    const s = await states(page);
    // today: none says it (C-0279); pinned as exactly what is there, so a fix of any one shows
    expect(s.tabs, `${KEY_CANDIDATE.state}: the open tab is shown by colour only`).toEqual(['summary']);
    expect(s.groups.length, `${KEY_CANDIDATE.state}: every toggle group of the filter bar shows its choice by colour only`).toBeGreaterThanOrEqual(3);
    expect(s.header, `${KEY_CANDIDATE.state}: the header's mode toggles carry no pressed state`).toEqual(['cbModeToggle', 'darkModeToggle']);
    // and the header's toggles are named by their icon (C-0270): the name a screen reader reads
    const names = await page.evaluate(() => ['cbModeToggle', 'darkModeToggle', 'timeModeToggle'].map((id) => {
      const b = document.getElementById(id) as HTMLElement;
      return (b.getAttribute('aria-label') || b.textContent || '').trim();
    }));
    expect(names, `${KEY_CANDIDATE.names}: the three icon toggles' names are their icons`).toEqual(['\u{1F441}', '\u263E', '\u{1F553}']);
  } finally {
    await context.close();
  }
});

// ---------------------------------------------------------------- planted faults

test('[WIR-W24-105] planted: the walk finds a focus drawn with no outline, a control taken out of the walk, a trap and a fixed bar over a control', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E26', MODES[0]);
  try {
    await showTab(page, 'summary');
    await page.addStyleTag({ content: '.tab-btn:focus-visible { outline: none !important; }' });
    await page.evaluate(() => {
      (document.getElementById('filterBarToggle') as HTMLElement).tabIndex = -1;
      const bar = document.createElement('div');
      bar.id = 'w24-planted-bar';
      bar.style.cssText = 'position:fixed;left:0;top:0;width:100%;height:110px;background:#fff;z-index:9999';
      // first in the page: the walk begins with a click on this bar, and from the page's end an installed Chrome or Edge
      // tabs out to the browser's own controls (Playwright's Chromium comes round), so the walk would see no control
      document.body.prepend(bar);
    });
    const r = await walk(page);
    expect(r.stops.some((s) => /^button\.tab-btn/.test(s.desc) && !s.outline && !s.borderChanged), 'a tab button with no focus shown').toBe(true);
    expect(r.stops.some((s) => s.hidden === 'div#w24-planted-bar.'), 'a control under the planted bar').toBe(true);
    const u = await unreached(page, 'summary');
    expect(u.some((x) => /^button#filterBarToggle/.test(x)), 'the Filters button the walk no longer reaches').toBe(true);
    // a trap: Tab from the Palette's first button always comes back to it
    await page.evaluate(() => {
      const b = document.querySelector('#paletteToggle .filter-toggle-btn') as HTMLElement;
      b.addEventListener('keydown', (e) => { if (e.key === 'Tab') { e.preventDefault(); b.focus(); } });
      document.getElementById('w24-planted-bar')!.remove();
    });
    const t = await walk(page);
    expect(t.ended, `the walk is held on the Palette button (${t.stops.length} stops: ${t.stops.slice(-3).map((s) => s.desc).join(' | ')})`).toBe('trapped');
  } finally {
    await context.close();
  }
});

test('[WIR-W24-106] planted: the state check finds a tab that says its state once the page says it', async ({ browser }) => {
  const { context, page } = await openReport(browser, 'E26', MODES[0]);
  try {
    await page.evaluate(() => {
      document.querySelectorAll('.tab-btn').forEach((b) => { b.setAttribute('role', 'tab'); b.setAttribute('aria-selected', String(b.classList.contains('active'))); });
      document.getElementById('darkModeToggle')!.setAttribute('aria-pressed', 'false');
    });
    const s = await states(page);
    expect(s.tabs, 'a tab that says it is selected is not listed').toEqual([]);
    expect(s.header).toEqual(['cbModeToggle']);
  } finally {
    await context.close();
  }
});
