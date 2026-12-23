import { test, expect, type Page } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';
import { getReportPath } from './helpers';

/**
 * What an edit on the Asserts tab leaves on every surface (M-WIR-EXPLORING-01, check family W31).
 *
 * The exploring mission found the page right in these two cases, which no spec held whole: each existing test reads one
 * surface (the row is gone, the strip says "Draft differs"), and the exploring sessions found surfaces that do not
 * follow an edit (the Samplers tab's status chips, a candidate of the test system), so the ones that do are pinned here:
 *
 *   - a rule deleted on the Asserts tab is gone from its rows, its count line, its chips, the judging row and badge of
 *     the sampler it judged, and the Download, while the header keeps the verdict the run was gated on and the strip
 *     says the draft differs (FEATURES "Authoring — six ways in": "The header badge and gate strip keep showing the
 *     verdict the run was actually gated on"; Tutorial 12-Asserts-Tab.md "Drafts": the count line beside the tab's
 *     chip, and "The badges in the Samplers table follow the draft too");
 *   - a band edited in the editor recounts the Asserts tab's chips and count line at once (spec 002, FR-062: every chip
 *     counts all rows), re-marks the sampler it judges, and the Download carries the new band.
 *
 * Every expected value comes from E25's own CI/CD JSON, the verdicts Java gave (`assertions[].status`, `notJudged`,
 * `results[].sampler`, `actual`), and from a Download taken before the edit, never from the page's own mirror: the
 * mirror is what is being checked.
 *
 * Each check returns its differences. A planted fault, a copy of the page with one line changed, must make its check
 * find at least one: the proof the check can fail.
 */

const E25 = () => getReportPath('E25');
const E25_JSON = () => path.join(path.dirname(E25()), 'E25-report.json');

type Assertion = { id: string; status: string; notJudged?: string; results?: { sampler: string; status: string; actual: number }[];
  warn?: { gt?: number }; fail?: { gt?: number } };
type Run = { gate: { status: string }; assertions: Assertion[] };

const run = (): Run => JSON.parse(fs.readFileSync(E25_JSON(), 'utf8'));

const RANK: Record<string, number> = { FAIL: 3, WARN: 2, PASS: 1 };
const worst = (statuses: string[]) => statuses.filter((s) => RANK[s]).sort((a, b) => RANK[b] - RANK[a])[0] || 'PASS';
const HEADER: Record<string, string> = { FAIL: 'ASSERTS FAIL', WARN: 'ASSERTS WARNING', PASS: 'ASSERTS PASS' };
/** The strip's line once a rule was added, edited or deleted: it keeps the run's verdict and says a draft differs. */
const DRAFT_LINE = 'Draft differs — see Asserts';

/** A rule's chip word, as the Asserts tab shows its status: a disabled rule is DISABLED, any other not judged NOT JUDGED. */
const chipWord = (a: Assertion) => a.status !== 'NOT_JUDGED' ? a.status : (a.notJudged === 'DISABLED' ? 'DISABLED' : 'NOT JUDGED');

/** What the Asserts tab's chips and count line should read over these rules. */
function expectedCounts(rules: Assertion[]) {
  const n = (w: string) => rules.filter((a) => chipWord(a) === w).length;
  const chips = ['FAIL', 'WARN', 'NOT JUDGED', 'PASS', 'DISABLED'].filter((w) => n(w) > 0).map((w) => `${w} ${n(w)}`).sort();
  const line = `${rules.length} declared · ${rules.length - n('DISABLED')} evaluated · ${n('PASS')} passed · ${n('WARN')} warned · `
    + `${n('FAIL')} failed · ${n('NOT JUDGED')} not judged · ${n('DISABLED')} disabled`;
  return { chips, line };
}

/** The rules that judged a sampler, and the worst status they gave it. */
function onSampler(rules: Assertion[], sampler: string) {
  const judging = rules.filter((a) => (a.results || []).some((r) => r.sampler === sampler));
  const statuses = judging.map((a) => (a.results || []).find((r) => r.sampler === sampler)!.status);
  return { ids: judging.map((a) => a.id).sort(), badge: worst(statuses) };
}

/** What the page shows, on every surface these checks read. */
async function seen(page: Page, sampler: string) {
  return page.evaluate((s) => {
    const text = (e: Element | null) => (e ? (e.textContent || '').replace(/\s+/g, ' ').trim() : '');
    const row = Array.from(document.querySelectorAll('#samplerTable tbody tr[data-sampler]'))
      .find((r) => r.getAttribute('data-sampler') === s);
    const line = Array.from(document.querySelectorAll('#tab-asserts *'))
      .find((e) => e.children.length === 0 && /^\d+ declared · /.test(text(e)));
    return {
      header: text(document.querySelector('.header-badge .wir-asserts-chip')),
      strip: text(document.getElementById('gateStripDraft')),
      line: text(line || null),
      chips: Array.from(document.querySelectorAll('#tab-asserts .wir-status-chip')).map(text).sort(),
      rows: Array.from(document.querySelectorAll('#assertsTable tr[data-rule-id]')).map((r) => r.getAttribute('data-rule-id') || ''),
      badge: text(row ? row.querySelector('.assert-badge-mini') : null),
      judging: ((window as any).WIR.asserts._judgingLines(s) as { id: string }[]).map((l) => l.id).sort(),
    };
  }, sampler);
}

async function open(page: Page, file: string) {
  const url = 'file://' + file;
  await page.goto(url, { waitUntil: 'networkidle' });
  await page.evaluate(() => Object.keys(localStorage).filter((k) => k.startsWith('wir_')).forEach((k) => localStorage.removeItem(k)));
  await page.goto(url, { waitUntil: 'networkidle' });
  await page.click('.tab-btn[data-tab="asserts"]');
  await expect(page.locator('#assertsTable tr[data-rule-id]').first()).toBeVisible();
}

/** The file the Download button writes, or null when the tab shows no Download button. */
async function download(page: Page): Promise<any> {
  const button = page.locator('#saveAssertsBtn');
  if (!(await button.isVisible())) return null;
  const [file] = await Promise.all([page.waitForEvent('download'), button.click()]);
  return JSON.parse(fs.readFileSync((await file.path())!, 'utf8'));
}

const differ = (d: string[], what: string, got: unknown, want: unknown) => {
  if (JSON.stringify(got) !== JSON.stringify(want)) d.push(`${what}: ${JSON.stringify(got)}, expected ${JSON.stringify(want)}`);
};

const DELETED = 'slow-api-p95';
const SAMPLER = 'Slow API';

/** WIR-W31-001: delete DELETED and read every surface. */
async function deleteDiffs(page: Page, file: string): Promise<string[]> {
  const r = run();
  const d: string[] = [];
  await open(page, file);
  const before = await download(page);
  if (!before) return ['the Asserts tab shows no Download button'];
  const pageErrors: string[] = [];
  page.on('pageerror', (e) => pageErrors.push(e.message));
  await page.click(`tr[data-rule-id="${DELETED}"] .wir-del-btn`);
  await page.waitForTimeout(300);
  const rest = r.assertions.filter((a) => a.id !== DELETED);
  const want = expectedCounts(rest);
  const s = await seen(page, SAMPLER);
  const on = onSampler(rest, SAMPLER);
  if (s.rows.includes(DELETED)) d.push(`the row of ${DELETED} is still in the Assertion Rules table`);
  differ(d, 'the count line', s.line, want.line);
  differ(d, 'the Asserts chips', s.chips, want.chips);
  differ(d, `the judging row of ${SAMPLER}`, s.judging, on.ids);
  differ(d, `the Samplers badge of ${SAMPLER}`, s.badge, on.badge);
  differ(d, 'the header badge (the run\'s verdict)', s.header, HEADER[r.gate.status]);
  differ(d, 'the gate strip\'s draft line', s.strip, DRAFT_LINE);
  const after = await download(page);
  const ids = (doc: any) => ((doc && doc.assertions) || []).map((a: any) => a.id);
  differ(d, 'the Download\'s rule ids', ids(after), ids(before).filter((id: string) => id !== DELETED));
  differ(d, 'page errors', pageErrors, []);
  return d;
}

const RETUNED = 'slow-api-p95';
const NEW_FAIL = 999999;

/** WIR-W31-002: move RETUNED's fail band in the editor and read every surface. */
async function retuneDiffs(page: Page, file: string): Promise<string[]> {
  const r = run();
  const d: string[] = [];
  await open(page, file);
  await page.locator(`tr[data-rule-id="${RETUNED}"] .wir-edit-btn`).click();
  await page.fill('#editorfailValue', String(NEW_FAIL));
  await page.click('#editorSave');
  await expect(page.locator('.wir-slideover')).toHaveCount(0);
  await page.waitForTimeout(300);
  const rule = r.assertions.find((a) => a.id === RETUNED)!;
  const actual = rule.results![0].actual;
  const status = actual > NEW_FAIL ? 'FAIL' : (rule.warn && rule.warn.gt !== undefined && actual > rule.warn.gt ? 'WARN' : 'PASS');
  const rules = r.assertions.map((a) => (a.id === RETUNED ? { ...a, status, results: [{ ...a.results![0], status }] } : a));
  const want = expectedCounts(rules);
  const s = await seen(page, SAMPLER);
  differ(d, 'the count line', s.line, want.line);
  differ(d, 'the Asserts chips', s.chips, want.chips);
  differ(d, `the Samplers badge of ${SAMPLER}`, s.badge, onSampler(rules, SAMPLER).badge);
  differ(d, 'the header badge (the run\'s verdict)', s.header, HEADER[r.gate.status]);
  differ(d, 'the gate strip\'s draft line', s.strip, DRAFT_LINE);
  const doc = await download(page);
  differ(d, `the Download's fail band of ${RETUNED}`, ((doc && doc.assertions) || []).find((a: any) => a.id === RETUNED)?.fail, { gt: NEW_FAIL });
  return d;
}

const show = (d: string[]) => d.join('\n');

test.describe('W31: an edit on the Asserts tab, on every surface it reaches (M-WIR-EXPLORING-01)', () => {
  test('[WIR-W31-001] a deleted rule is gone from the rules, counts, chips, the sampler it judged and the Download; the header keeps the run\'s verdict (E25)', async ({ page }) => {
    const d = await deleteDiffs(page, E25());
    expect(d, show(d)).toEqual([]);
  });

  test('[WIR-W31-002] a band edited in the editor recounts the chips and the count line, re-marks its sampler and reaches the Download (E25)', async ({ page }) => {
    const d = await retuneDiffs(page, E25());
    expect(d, show(d)).toEqual([]);
  });
});

/* ---------------------------------------------------------------- planted faults */

/** A copy of a report with one line changed: a planted fault. */
function mutant(source: string, anchor: string, replacement: string, dir: string, name: string): string {
  const html = fs.readFileSync(source, 'utf8');
  const parts = html.split(anchor);
  if (parts.length !== 2) throw new Error(`planted fault "${name}": its anchor occurs ${parts.length - 1} times in ${source}`);
  fs.mkdirSync(dir, { recursive: true });
  const file = path.join(dir, `${path.basename(source, '.html')}-${name}.html`);
  fs.writeFileSync(file, parts.join(replacement));
  return file;
}

test.describe('W31: each check fails on its planted fault', () => {
  const faults: { checkId: string; name: string; what: string; anchor: string; replacement: string;
    run: (page: Page, file: string) => Promise<string[]> }[] = [
    { checkId: 'WIR-W31-101', name: 'delete-keeps-the-rule', what: 'Delete leaves the rule in the draft',
      anchor: 'state.rules = state.rules.filter(function (r) { return r.key !== key; });',
      replacement: 'state.rules = state.rules.slice();', run: deleteDiffs },
    { checkId: 'WIR-W31-102', name: 'samplers-badges-not-refreshed', what: 'an edit leaves the Samplers badges as they were',
      anchor: '        renderWizard();\n        refreshSamplerBadges();', replacement: '        renderWizard();', run: deleteDiffs },
    { checkId: 'WIR-W31-103', name: 'strip-never-says-draft', what: 'the gate strip never says the draft differs',
      anchor: "            (model.draftDiffers\n                ? '<div class=\"wir-gate-draft\"",
      replacement: "            (false\n                ? '<div class=\"wir-gate-draft\"", run: retuneDiffs },
    { checkId: 'WIR-W31-104', name: 'count-line-keeps-the-run', what: 'the count line keeps the run\'s counts after an edit',
      anchor: '        var g = state.draftGate || state.gate || EMPTY_GATE;', replacement: '        var g = state.gate || EMPTY_GATE;',
      run: retuneDiffs },
  ];
  for (const f of faults) {
    test(`[${f.checkId}] planted on E25: ${f.name}, ${f.what}`, async ({ page }, testInfo) => {
      const file = mutant(E25(), f.anchor, f.replacement, testInfo.outputPath('planted'), f.name);
      const d = await f.run(page, file);
      testInfo.annotations.push({ type: 'found', description: `${d.length} differences; first: ${d[0] || 'none'}` });
      expect(d.length, `the check found nothing wrong with planted fault ${f.name}`).toBeGreaterThan(0);
    });
  }
});
