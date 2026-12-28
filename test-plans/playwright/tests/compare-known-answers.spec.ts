import { test, expect, Page } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';

/**
 * The Compare tab and What Changed, held to answers worked out by hand (M-WIR-BEHAVIOUR-03).
 *
 * CMPH is -g over two hand-made results files, test-plans/compare-known-answers/baseline.jtl and current.jtl, written
 * by make-files.js. Each sampler is one designed change: a change exactly on each of the five limits and just over it,
 * a sampler gone, a sampler new, a baseline of 0, a mean and a rate whose two-decimal rounding moves their text.
 * expected.json holds every figure, cell, change, status, Apply outcome and What Changed line, worked out from the
 * design and the rules of docs/Tutorial/06-Compare-Tab.md, never read off a report. The fixture is judged under all
 * five thresholds (expected.json's "fixture"), and Apply is driven over each threshold alone, on and over its limit.
 *
 * Where the page and the hand answer differ, the difference is listed in expected.json's "known", naming the candidate
 * that reports it. Each test fails on a difference not listed, and on a listed one that is no longer there, so a fix
 * moves the list with it.
 */

const ROOT = path.resolve(__dirname, '..', '..', '..');
const KNOWN = path.join(ROOT, 'test-plans', 'compare-known-answers');
const FIXTURE_DIR = path.join(ROOT, 'test-results', 'CMPH');
const FIXTURE = path.join(FIXTURE_DIR, 'CMPH-report.html');
const expected = JSON.parse(fs.readFileSync(path.join(KNOWN, 'expected.json'), 'utf8'));
const FIGURES = ['samples', 'errors', 'errorPct', 'mean', 'median', 'p90', 'p95', 'p99', 'min', 'max', 'throughput', 'recv'];
const THRESHOLD_INPUTS: Record<string, string> = { p95: 'thP95', errorRate: 'thErrorRate', mean: 'thMean', p99: 'thP99',
  throughput: 'thThroughput' };

type Cell = { text: string; sup: string | null; supClass: string | null };
type Row = { key: string; status: string; cells: Record<string, Cell> };

async function open(page: Page, file: string): Promise<void> {
  const url = 'file://' + file;
  await page.goto(url, { waitUntil: 'networkidle' });
  await page.evaluate(() => Object.keys(localStorage).filter((k) => k.startsWith('wir_')).forEach((k) => localStorage.removeItem(k)));
  await page.goto(url, { waitUntil: 'networkidle' });
  await page.waitForFunction(() => (window as any).globalChartData != null);
}

async function tab(page: Page, name: string): Promise<void> {
  await page.click(`.tab-btn[data-tab="${name}"]`);
  await page.waitForTimeout(300);
}

/** The Σ Total chip on, as a reader turns it on, so the Compare table carries the whole run's row. */
async function withSigmaTotal(page: Page): Promise<void> {
  await tab(page, 'samplers');
  await page.locator('#samplerFilterList label[data-sampler-name="σ total"]').click();
  await expect(page.locator('#samplerTable tr.total-sampler-row')).toHaveCount(1);
}

/** Every row of the Compare table as shown: its badge, and each figure's text with its superscript apart. */
async function readTable(page: Page): Promise<Row[]> {
  return page.locator('#comparisonTable tbody tr[data-key]').evaluateAll((trs) => trs.map((tr) => {
    const cells: Record<string, { text: string; sup: string | null; supClass: string | null }> = {};
    tr.querySelectorAll('td[data-col-id]').forEach((td) => {
      const sup = td.querySelector('sup');
      const copy = td.cloneNode(true) as HTMLElement;
      copy.querySelectorAll('sup').forEach((s) => s.remove());
      cells[td.getAttribute('data-col-id') || ''] = {
        text: (copy.textContent || '').trim(),
        sup: sup ? (sup.textContent || '').trim() : null,
        supClass: sup ? sup.className : null,
      };
    });
    const badge = tr.querySelector('td[data-col-id="status"] .status-badge');
    return { key: tr.getAttribute('data-key') || '', status: badge ? (badge.textContent || '').trim() : '', cells };
  }));
}

/** The colour the docs give a change: # Samples neutral, Throughput and Received KB/sec better up, every other column better down. */
function classOf(column: string, change: string): string {
  if (column === 'samples') return 'delta-neutral';
  const down = change.startsWith('-');
  const higherIsBetter = column === 'throughput' || column === 'recv';
  return (higherIsBetter ? down : !down) ? 'delta-bad' : 'delta-good';
}

/** One row's figures and changes against the hand answer, as sentences. */
function rowDiffs(where: string, row: Row | undefined, want: any): string[] {
  if (!row) return [`${where}: no row in the Compare table`];
  const out: string[] = [];
  for (const c of FIGURES) {
    const got = row.cells[c];
    if (!got) { out.push(`${where} ${c}: no cell`); continue; }
    const text = want.cells ? want.cells[c] : '—';
    if (got.text !== text) out.push(`${where} ${c}: expected "${text}", read "${got.text}"`);
    const change = (want.changes || {})[c];
    if ((change === undefined ? null : change) !== got.sup) {
      out.push(`${where} ${c} change: expected ${change === undefined ? 'none' : `"${change}"`}, read ${got.sup === null ? 'none' : `"${got.sup}"`}`);
    } else if (change !== undefined && got.supClass !== classOf(c, change)) {
      out.push(`${where} ${c} change "${change}": expected ${classOf(c, change)}, read ${got.supClass}`);
    }
  }
  return out;
}

function statusDiffs(where: string, rows: Row[], statusOf: (name: string) => string, total: string): string[] {
  const out: string[] = [];
  const byKey = new Map(rows.map((r) => [r.key, r]));
  for (const s of expected.samplers) {
    const r = byKey.get(s.name);
    const want = statusOf(s.name);
    if (!r) out.push(`${where}: "${s.name}" has no row`);
    else if (r.status !== want) out.push(`${where}: "${s.name}" expected ${want}, read ${r.status}`);
  }
  const t = byKey.get('Σ');
  if (!t) out.push(`${where}: no Σ Total row`);
  else if (t.status !== total) out.push(`${where}: Σ Total expected ${total}, read ${t.status}`);
  return out;
}

/** The differences a test found against those expected.json lists for it: what is new, and what has gone. */
function judgeAgainstKnown(testName: string, diffs: string[]): { unexpected: string[]; gone: string[] } {
  const known: string[] = (expected.known || []).filter((k: any) => k.test === testName).map((k: any) => k.difference);
  return { unexpected: diffs.filter((d) => !known.includes(d)), gone: known.filter((k) => !diffs.includes(k)) };
}

function show(r: { unexpected: string[]; gone: string[] }): string {
  return [`${r.unexpected.length} difference(s) not listed in expected.json's known:`, ...r.unexpected.slice(0, 20).map((d) => '  ' + d),
    `${r.gone.length} listed difference(s) no longer there:`, ...r.gone.map((d) => '  ' + d)].join('\n');
}

async function applySet(page: Page, th: Record<string, number>): Promise<void> {
  for (const [k, id] of Object.entries(THRESHOLD_INPUTS)) await page.locator('#' + id).fill(String(th[k]));
  await page.locator('#comparison-thresholds-section button', { hasText: 'Apply' }).click();
  await page.waitForTimeout(300);
}

/** What Changed as written: each list's count and its entries, the "…and N more" apart. */
async function readWhatChanged(page: Page) {
  return page.evaluate(() => {
    const box = document.getElementById('whatChangedContent')!;
    const line = (cls: string) => {
      const el = box.querySelector('.' + cls);
      if (!el) return null;
      const badge = (el.querySelector('.status-badge')?.textContent || '').trim();
      const rest = (el.textContent || '').trim().slice(badge.length).trim();
      const more = rest.match(/, …and \d+ more$/);
      const list = more ? rest.slice(0, more.index) : rest;
      /* a regression names every change that crossed a threshold, so a comma inside its brackets is not the next entry */
      return { badge, entries: list ? list.split(/, (?![^()]*\))/) : [], more: more ? more[0].slice(2) : null };
    };
    return {
      regressions: line('what-changed-regression'), improvements: line('what-changed-improvement'),
      newSamplers: line('what-changed-new'), totalsRows: box.querySelectorAll('table.what-changed-totals tbody tr').length,
    };
  });
}

/* ---------------------------------------------------------------- the checks, each a function of a page */

const statusFixture = (name: string) => expected.samplers.find((s: any) => s.name === name).status.fixture;

async function pageDiffs(page: Page): Promise<string[]> {
  const out: string[] = [];
  /* the thresholds the page opened with are the fixture's */
  const shown = await page.evaluate((ids) => Object.fromEntries(Object.entries(ids).map(([k, id]) =>
    [k, (document.getElementById(id as string) as HTMLInputElement).value])), THRESHOLD_INPUTS);
  for (const [k, v] of Object.entries(expected.thresholds.fixture)) {
    if (Number(shown[k]) !== v) out.push(`threshold ${k}: expected ${v}, the box reads "${shown[k]}"`);
  }
  const rows = await readTable(page);
  const byKey = new Map(rows.map((r) => [r.key, r]));
  out.push(...statusDiffs('as generated', rows, statusFixture, expected.total.status.fixture));
  for (const s of expected.samplers) out.push(...rowDiffs(`"${s.name}"`, byKey.get(s.name), s));
  out.push(...rowDiffs('Σ Total', byKey.get('Σ'), expected.total));
  if (rows.length !== expected.samplers.length + 1) out.push(`rows: expected ${expected.samplers.length + 1}, read ${rows.length}`);
  return out;
}

async function applyDiffs(page: Page): Promise<string[]> {
  const out: string[] = [];
  for (const set of expected.apply) {
    await applySet(page, set.thresholds);
    const rows = await readTable(page);
    const want = (name: string) => name === 'gone' ? 'REMOVED' : name === 'new' ? 'NEW'
      : set.regressions.includes(name) ? 'REGRESSION' : 'OK';
    out.push(...statusDiffs(`Apply ${set.name}`, rows, want, 'OK'));
  }
  return out;
}

async function whatChangedDiffs(page: Page): Promise<string[]> {
  const out: string[] = [];
  const w = expected.whatChanged;
  await tab(page, 'notes');
  let got = await readWhatChanged(page);
  if (got.totalsRows !== 2) out.push(`What Changed: expected the two runs' Σ Total rows, read ${got.totalsRows}`);
  const reg = got.regressions;
  if (!reg) out.push('What Changed: no regressions line');
  else {
    if (reg.badge !== `Regressions (${w.regressionsCount})`) out.push(`What Changed: expected "Regressions (${w.regressionsCount})", read "${reg.badge}"`);
    if (reg.entries[0] !== w.firstRegression) out.push(`What Changed first regression: expected "${w.firstRegression}", read "${reg.entries[0]}"`);
    if (reg.entries[1] !== w.secondRegression) out.push(`What Changed second regression: expected "${w.secondRegression}", read "${reg.entries[1]}"`);
    if (reg.entries[2] !== w.thirdRegression) out.push(`What Changed third regression: expected "${w.thirdRegression}", read "${reg.entries[2]}"`);
    if (reg.more !== w.more) out.push(`What Changed: expected "${w.more}", read "${reg.more}"`);
  }
  const imp = got.improvements;
  if (!imp || imp.badge !== `Improvements (${w.improvements.length})` || JSON.stringify(imp.entries) !== JSON.stringify(w.improvements)) {
    out.push(`What Changed improvements: expected ${JSON.stringify(w.improvements)}, read ${JSON.stringify(imp)}`);
  }
  const nw = got.newSamplers;
  if (!nw || nw.badge !== `New samplers (${w.newSamplers.length})` || JSON.stringify(nw.entries) !== JSON.stringify(w.newSamplers)) {
    out.push(`What Changed new: expected ${JSON.stringify(w.newSamplers)}, read ${JSON.stringify(nw)}`);
  }
  /* rebuilt on Apply: P95 alone leaves three, all named */
  await tab(page, 'compare');
  await applySet(page, expected.apply.find((s: any) => s.name === 'P95 alone').thresholds);
  await tab(page, 'notes');
  got = await readWhatChanged(page);
  const a = w.afterP95Alone;
  const r = got.regressions;
  if (!r || r.badge !== `Regressions (${a.regressionsCount})`) out.push(`What Changed after P95 alone: expected "Regressions (${a.regressionsCount})", read "${r && r.badge}"`);
  else {
    for (const e of a.entries) if (!r.entries.includes(e)) out.push(`What Changed after P95 alone: "${e}" is not listed (read ${JSON.stringify(r.entries)})`);
    if (r.entries[0] !== a.first) out.push(`What Changed after P95 alone, first: expected "${a.first}", read "${r.entries[0]}"`);
  }
  return out;
}

/* ---------------------------------------------------------------- the tests */

test.describe.configure({ timeout: 120000 });

test.describe('Compare with known answers (CMPH, two hand-made results files)', () => {
  test('[C] the fixture compared the committed files', async () => {
    for (const [copy, file] of [['results.jtl', 'current.jtl'], ['baseline.jtl', 'baseline.jtl']]) {
      const a = fs.readFileSync(path.join(FIXTURE_DIR, copy));
      const b = fs.readFileSync(path.join(KNOWN, file));
      expect(a.equals(b), `test-results/CMPH/${copy} is compare-known-answers/${file}: regenerate CMPH`).toBe(true);
    }
  });

  test('[C] every row\'s status, figure and change as generated, the Σ Total row included', async ({ page }) => {
    await open(page, FIXTURE);
    await withSigmaTotal(page);
    await tab(page, 'compare');
    const r = judgeAgainstKnown('page', await pageDiffs(page));
    expect(r.unexpected.length + r.gone.length, show(r)).toBe(0);
  });

  test('[C] Apply: each threshold alone on and over its limit, the defaults, all off, and the thresholds the page opened with', async ({ page }) => {
    await open(page, FIXTURE);
    await withSigmaTotal(page);
    await tab(page, 'compare');
    const r = judgeAgainstKnown('apply', await applyDiffs(page));
    expect(r.unexpected.length + r.gone.length, show(r)).toBe(0);
  });

  test('[C] What Changed as generated, and rebuilt by Apply', async ({ page }) => {
    await open(page, FIXTURE);
    const r = judgeAgainstKnown('whatChanged', await whatChangedDiffs(page));
    expect(r.unexpected.length + r.gone.length, show(r)).toBe(0);
  });
});

/**
 * A request that got faster and failed more often is worse, once: the Notes tab says what the Compare tab's badge says.
 * The run's own numbers with one row's error rate raised, judged by the page's Apply.
 */
test('[C] What Changed lists a request that got faster but crossed another threshold under Regressions only, with that change', async ({ page }) => {
  await open(page, FIXTURE);
  await page.evaluate(() => {
    const d = (window as any).globalChartData.comparisonDiffs.find((x: any) => x.name === 'p95 down 10 percent');
    d.currErrorRate = 6.7; d.deltaErrorRate = 6.7; d.change.errorRate = 6.7;
  });
  await tab(page, 'compare');
  /* only this row and the removed one cross anything, so it is one of the three named */
  await applySet(page, { p95: -1, errorRate: 5, mean: -1, p99: -1, throughput: -1 });
  const row = (await readTable(page)).find((r) => r.key === 'p95 down 10 percent')!;
  expect(row.status, 'the Compare tab').toBe('REGRESSION');
  await tab(page, 'notes');
  const got = await readWhatChanged(page);
  expect(got.regressions!.badge).toBe('Regressions (2)');
  expect(got.regressions!.entries).toContain('p95 down 10 percent (+6.7 points Error %)');
  expect(got.improvements, 'no longer an improvement as well').toBeNull();
});

/* ---------------------------------------------------------------- red proof: each check sees a planted fault */

function mutant(anchor: string, replacement: string, dir: string, name: string): string {
  const html = fs.readFileSync(FIXTURE, 'utf8');
  const parts = html.split(anchor);
  if (parts.length !== 2) throw new Error(`planted fault "${name}": its anchor occurs ${parts.length - 1} times in CMPH's page`);
  const file = path.join(dir, `CMPH-${name}.html`);
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(file, parts.join(replacement));
  return file;
}

const JUDGED = "return (figure === 'throughput' ? -change[figure] : change[figure]) > limits[figure];";

const faults: { name: string; anchor: string; replacement: string; check: 'page' | 'apply' | 'whatChanged' }[] = [
  { name: 'apply-p95-on-its-limit-counted', check: 'apply', anchor: JUDGED,
    replacement: "var v = figure === 'throughput' ? -change[figure] : change[figure]; return figure === 'p95' ? v >= limits[figure] : v > limits[figure];" },
  { name: 'apply-error-rate-on-its-limit-counted', check: 'apply', anchor: JUDGED,
    replacement: "var v = figure === 'throughput' ? -change[figure] : change[figure]; return figure === 'errorRate' ? v >= limits[figure] : v > limits[figure];" },
  { name: 'apply-mean-on-its-limit-counted', check: 'apply', anchor: JUDGED,
    replacement: "var v = figure === 'throughput' ? -change[figure] : change[figure]; return figure === 'mean' ? v >= limits[figure] : v > limits[figure];" },
  { name: 'apply-p99-on-its-limit-counted', check: 'apply', anchor: JUDGED,
    replacement: "var v = figure === 'throughput' ? -change[figure] : change[figure]; return figure === 'p99' ? v >= limits[figure] : v > limits[figure];" },
  { name: 'apply-throughput-on-its-limit-counted', check: 'apply', anchor: JUDGED,
    replacement: "var v = figure === 'throughput' ? -change[figure] : change[figure]; return figure === 'throughput' ? v >= limits[figure] : v > limits[figure];" },
  { name: 'apply-judges-the-rounded-figures', check: 'apply', anchor: JUDGED,
    replacement: "return Math.round((figure === 'throughput' ? -change[figure] : change[figure]) * 100) / 100 > limits[figure];" },
  { name: 'apply-throughput-rise-read-as-drop', check: 'apply', anchor: JUDGED, replacement: 'return change[figure] > limits[figure];' },
  { name: 'throughput-drop-coloured-good', check: 'page',
    anchor: "throughput: [d.deltaThroughput, null, true]", replacement: "throughput: [d.deltaThroughput, null, false]" },
  { name: 'error-pct-change-one-percent-off', check: 'page',
    anchor: "errorPct: [d.deltaErrorRate, '%']", replacement: "errorPct: [d.deltaErrorRate * 1.01, '%']" },
  { name: 'removed-not-a-regression-on-apply', check: 'whatChanged',
    anchor: 'if (diff.removed) { diff.regression = true; return; }', replacement: 'if (diff.removed) { diff.regression = false; return; }' },
  { name: 'what-changed-names-two', check: 'whatChanged',
    anchor: 'var topReg = regressions.slice(0, 3);', replacement: 'var topReg = regressions.slice(0, 2);' },
  { name: 'what-changed-quotes-p95-whatever-crossed', check: 'whatChanged',
    anchor: 'return changedFigures(diff, diff.crossed || []);', replacement: "return changedFigures(diff, ['p95']);" },
];

test.describe('Compare with known answers: each check sees a planted fault (CMPH)', () => {
  for (const f of faults) {
    test(`[C] planted: ${f.name}`, async ({ page }, testInfo) => {
      const file = mutant(f.anchor, f.replacement, testInfo.outputPath('planted'), f.name);
      await open(page, file);
      if (f.check !== 'whatChanged') { await withSigmaTotal(page); await tab(page, 'compare'); }
      const diffs = f.check === 'page' ? await pageDiffs(page) : f.check === 'apply' ? await applyDiffs(page) : await whatChangedDiffs(page);
      const r = judgeAgainstKnown(f.check, diffs);
      expect(r.unexpected.length, `the check found nothing new with planted fault ${f.name}`).toBeGreaterThan(0);
    });
  }
});
