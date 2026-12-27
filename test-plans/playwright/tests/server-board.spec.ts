import { test, expect, Page } from '@playwright/test';
import { inZone, loadClean, stepSelect, switchTab } from './helpers';

/**
 * Spec 007: every series as usable as E26 can make it. Its sources and series OK, no coverage floor, and the two
 * asserts on series with no point at all disabled: what is left judges, and sparse-coverage over its hole.
 */
const allUsable = (firstSeriesFails?: string) => {
  const W = window as any;
  const d = JSON.parse(JSON.stringify(W.chartData));
  d.serverMetrics.sources.forEach((s: any) => { s.status = 'OK'; delete s.error; });
  d.serverMetrics.series.forEach((x: any) => { x.status = 'OK'; delete x.error; });
  // init() does not replace window.chartData, so a test that changes more passes it here, in the same copy.
  if (firstSeriesFails) {
    d.serverMetrics.series[0].status = 'FAILED';
    d.serverMetrics.series[0].error = firstSeriesFails;
  }
  delete d.annotationsDocument.serverMetrics.collection;
  d.annotationsDocument.serverMetrics.asserts.forEach((a: any) => {
    if (a.id === 'nothing-recorded' || a.id === 'source-never-answered') a.enabled = false;
  });
  W.WIR.serverKpis.init(d);
};

/** A time as the Collection writes it, HH:mm:ss in the zone the report names. */
async function clockOf(page: Page): Promise<(ms: number) => string> {
  const zone = await page.evaluate(() => (window as any).chartData.reportTimeZone as string);
  return (ms: number) => inZone(ms, zone).slice(11);
}

/**
 * The Server tab's board as redesigned (plans/report-design-and-bugs-2026-10.md §3, step 4a):
 * one card per component, rows closed until asked, two panels in an open row, one filter row,
 * the document's Download and unsaved pill on this tab (U1), and the client filter bar hidden
 * here (D4). E26 has two components, kafka and db.
 */

test.describe('Server tab — the component board', () => {
  test('[R] one card per component, in declaration order, each with its own rows and + metric', async ({ page }) => {
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    const cards = page.locator('.wir-component-card');
    await expect(cards).toHaveCount(2);
    expect(await cards.evaluateAll((els) => els.map((e) => e.getAttribute('data-component'))))
      .toEqual(['kafka', 'db']);
    await expect(cards.nth(0).locator('.wir-component-head')).toContainText('Custom · Kafka');
    await expect(cards.nth(0).locator('.wir-component-count')).toHaveText('4 server asserts');
    await expect(cards.nth(1).locator('.wir-component-count')).toHaveText('8 server asserts');
    await expect(cards.nth(0).locator('tbody tr.wir-kpi-row')).toHaveCount(4);
    // Six columns of content and the actions: Source, Gate and Query left the board (design §3).
    const headers = await cards.nth(0).locator('thead th').allTextContents();
    expect(headers.map((h) => h.trim())).toEqual(['Status', 'Server assert', 'Actual', 'Criteria',
      'Coverage', 'Instances', '']);

    // + metric opens the editor on that component.
    await cards.nth(1).locator('.wir-component-add').click();
    await expect(page.locator('#serverEditor select[data-field="component"]')).toHaveValue('db');
  });

  test('[R] spec 011: the box counts every NOT JUDGED row in one number, never the disabled', async ({ page }) => {
    // E26: INVALID_RULE and SOURCE_FAILED (could not run), NO_MATCH, LOW_COVERAGE and LOAD_NOT_ACHIEVED, one DISABLED.
    // The owner's S1 (2026-12-12): one word for "no verdict"; each row says why.
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    const box = page.locator('#serverProblems');
    await expect(box.locator('strong')).toHaveText('5 server asserts were not judged');
    await expect(box).toContainText('webinsight.report.server.failonerror=true makes the 2 that could not run and the 1 '
      + 'under the coverage floor fatal; the others never fail the build.');
    await expect(box).not.toContainText('disabled');
  });

  test('[R] every row starts closed — a FAIL included — and opens to two panels', async ({ page }) => {
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    await expect(page.locator('.wir-chart-row')).toHaveCount(0);
    const fail = page.locator('tr.wir-kpi-row', { has: page.locator('.wir-kpi-name:text-is("lag-spike")') });
    await expect(fail.locator('.wir-row-toggle')).toHaveAttribute('aria-expanded', 'false');

    await fail.locator('.wir-row-toggle').click();
    await expect(fail.locator('.wir-row-toggle')).toHaveAttribute('aria-expanded', 'true');
    const panels = page.locator('.wir-chart-row .wir-panel-title');
    await expect(panels).toHaveText(['Value over time', 'Per instance']);
    // The per-instance panel draws one bar per instance, the reducer's value for each.
    const bars = await page.evaluate(() => {
      const el = document.querySelector('.wir-instance-chart')!;
      const inst = (window as any).echarts.getInstanceByDom(el);
      const opt = inst.getOption();
      return { names: opt.yAxis[0].data, values: opt.series[0].data };
    });
    expect(bars.names).toEqual(['instance=a']);
    expect(bars.values).toEqual([900]);
  });

  test('[R] C1: an instance cell that already reads as a label is shown bare, not as instance=<label>', async ({ page }) => {
    // A CSV's instance cell becomes the label {instance: <cell>}. Petstore's exporter wrote the
    // series' own labels into it, so the CSV path read "instance=routeId=catalog" where the replay of
    // the same run read "routeId=catalog", and the doubled prefix took the Per instance chart's width.
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    await page.evaluate(() => {
      const W = window as any;
      const d = JSON.parse(JSON.stringify(W.chartData));
      const k = d.serverKpis.find((x: any) => x.id === 'cpu-headroom');
      const s = d.serverMetrics.series.find((x: any) => x.query === k.query);
      s.instances[0].labels = { instance: 'routeId=catalog' };
      s.instances[1].labels = { instance: 'plain' };
      W.WIR.serverKpis.init(d);
      const S = W.WIR.serverKpis; S.toggle(S._keyOf('cpu-headroom'));
    });
    await expect.poll(() => page.evaluate(() => {
      const W = (window as any).WIR.serverKpis;
      return !!(window as any).echarts.getInstanceByDom(document.getElementById('serverInstances-' + W._keyOf('cpu-headroom'))!);
    })).toBe(true);
    const named = await page.evaluate(() => {
      const W = (window as any).WIR.serverKpis;
      const key = W._keyOf('cpu-headroom');
      const per = (window as any).echarts.getInstanceByDom(document.getElementById('serverInstances-' + key)!).getOption();
      const time = (window as any).echarts.getInstanceByDom(document.getElementById('serverChart-' + key)!).getOption();
      return { bars: per.yAxis[0].data, lines: (time.series as any[]).map((s) => s.name).filter((n) => n) };
    });
    // The names, whatever order the values put the bars in (5.3 sorts them worst first).
    expect([...named.bars].sort()).toEqual(['instance=plain', 'routeId=catalog']);
    expect(named.lines).toEqual(expect.arrayContaining(['routeId=catalog', 'instance=plain']));
  });

  test('[R] 5.2: instances are named by the labels that tell them apart, as Grafana\'s Auto legend names series', async ({ page }) => {
    // Petstore F2's app-pods rows named two catalog pods "container=catalog, n…" twice: every label
    // was written, the shared namespace and container first, and the pod that tells them apart was cut.
    // Grafana's legend Auto mode writes only the labels whose values differ; one series keeps them all.
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    await page.evaluate(() => {
      const W = window as any;
      const d = JSON.parse(JSON.stringify(W.chartData));
      const series = (id: string) => {
        const k = d.serverKpis.find((x: any) => x.id === id);
        return d.serverMetrics.series.find((x: any) => x.query === k.query);
      };
      const two = series('cpu-headroom');
      two.instances[0].labels = { namespace: 'petstorems', pod: 'catalog-a', container: 'catalog' };
      two.instances[1].labels = { namespace: 'petstorems', pod: 'catalog-b', container: 'catalog' };
      series('lag-spike').instances[0].labels = { pod: 'p', container: 'c' };
      W.WIR.serverKpis.init(d);
      const S = W.WIR.serverKpis;
      S.toggle(S._keyOf('cpu-headroom'));
      S.toggle(S._keyOf('lag-spike'));
    });
    const names = (id: string) => page.evaluate((kid) => {
      const W = (window as any).WIR.serverKpis;
      const key = W._keyOf(kid);
      const per = (window as any).echarts.getInstanceByDom(document.getElementById('serverInstances-' + key)!);
      const time = (window as any).echarts.getInstanceByDom(document.getElementById('serverChart-' + key)!);
      if (!per || !time) return null;
      return { bars: per.getOption().yAxis[0].data, lines: (time.getOption().series as any[]).map((s) => s.name).filter((n) => n) };
    }, id);
    await expect.poll(() => names('cpu-headroom')).not.toBeNull();
    const two = (await names('cpu-headroom'))!;
    expect([...two.bars].sort()).toEqual(['pod=catalog-a', 'pod=catalog-b']);
    expect(two.lines).toEqual(expect.arrayContaining(['pod=catalog-a', 'pod=catalog-b']));
    await expect.poll(() => names('lag-spike')).not.toBeNull();
    expect((await names('lag-spike'))!.bars).toEqual(['container=c, pod=p']);
  });

  test('[R] 5.3: Per instance draws its bars worst first, so the bar a verdict is about leads', async ({ page }) => {
    // Petstore F2's capped slowest-statement row drew its twenty bars alphabetically: the deciding
    // statement was bar 18 of 20. A Datadog top list and a sorted Grafana bar gauge put the worst first.
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    await page.evaluate(() => { const S = (window as any).WIR.serverKpis; S.toggle(S._keyOf('many-instances')); });
    await expect.poll(() => page.evaluate(() => {
      const W = (window as any).WIR.serverKpis;
      return !!(window as any).echarts.getInstanceByDom(document.getElementById('serverInstances-' + W._keyOf('many-instances'))!);
    })).toBe(true);
    const bars = await page.evaluate(() => {
      const W = (window as any).WIR.serverKpis;
      const o = (window as any).echarts.getInstanceByDom(document.getElementById('serverInstances-' + W._keyOf('many-instances'))!).getOption();
      return { names: o.yAxis[0].data as string[], values: o.series[0].data as number[] };
    });
    // E26's values rise p0 -> p20, and across max took p20: it leads, and every bar is no higher than the one above.
    expect(bars.names[0]).toBe('instance=p20');
    for (let i = 1; i < bars.values.length; i++) expect(bars.values[i]).toBeLessThanOrEqual(bars.values[i - 1]);
  });

  test('[R] 5.6 review: a capped series names the gap Java found over the full series, not its copy\'s', async ({ page }) => {
    // E26's many-instances is capped (21 instances, 20 shipped). Given figures under E26's floor of 90%, its
    // row's LOW COVERAGE reason must name judgedFigures' hole - Java's longest stretch over every instance -
    // never one worked out from the twenty the page holds (spec 007: the floor is applied when judging).
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    // The window starts at plain.jtl's first sample, 1700000000026: 2023-11-14T22:13:20.026Z. The planted hole is its
    // first 20 seconds, so the sentence is written out here, not worked out from the page.
    const start = 1700000000026;
    const windowStart = await page.evaluate((from) => {
      const W = window as any;
      const d = JSON.parse(JSON.stringify(W.chartData));
      const k = d.serverKpis.find((x: any) => x.id === 'many-instances');
      const s = d.serverMetrics.series.find((x: any) => x.query === k.query);
      s.judgedFigures = { points: 2, expected: 61, spacingMillis: 1000, firstPoint: from + 20000,
        lastPoint: from + 21000, gapFrom: from, gapTo: from + 20000 };
      W.WIR.serverKpis.init(d);
      return d.serverMetrics.window.start;
    }, start);
    expect(windowStart).toBe(start);
    // The reason is the row under the assert's (tr.wir-reason-row), not the assert's own row.
    const reason = page.locator('tr.wir-kpi-row', { has: page.locator('.wir-kpi-name:text-is("many-instances")') })
      .locator('xpath=following-sibling::tr[1]');
    await expect(reason).toHaveClass(/wir-reason-row/);
    await expect(reason).toContainText('no point between 2023-11-14T22:13:20Z and 2023-11-14T22:13:40Z (20 s)');
  });

  test('[R] Expand all rows opens every row, and a second click closes them', async ({ page }) => {
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    await page.click('#serverExpandAll');
    await expect(page.locator('tr.wir-kpi-row .wir-row-toggle[aria-expanded="true"]')).toHaveCount(12);
    await expect(page.locator('#serverExpandAll')).toHaveText('Collapse all rows');
    await page.click('#serverExpandAll');
    await expect(page.locator('.wir-chart-row')).toHaveCount(0);
  });

  test('[R] U1: the tab has the document\'s Download and unsaved pill — and no pill on an untouched page', async ({ page }) => {
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    // The board rendered once before the document had its baseline, and read "1 unsaved change"
    // on a page nobody had touched until something else redrew it.
    await expect(page.locator('#serverUnsavedPill')).toHaveCount(0);
    await expect(page.locator('#serverSaveBtn')).toHaveText('Download report-annotations.json');

    await page.evaluate(() => {
      const W = (window as any).WIR.serverKpis;
      W.toggleEnabled(W._keyOf('cpu-headroom'));
    });
    await expect(page.locator('#serverUnsavedPill')).toHaveText('1 unsaved change');

    const download = page.waitForEvent('download');
    await page.click('#serverSaveBtn');
    expect((await download).suggestedFilename()).toBe('report-annotations.json');
  });

  test('[R] D4: the client filter bar is hidden on the Server tab and back on the others', async ({ page }) => {
    await loadClean(page, 'E26');
    await expect(page.locator('#filterBar')).toBeVisible();
    await switchTab(page, 'server');
    await expect(page.locator('#filterBar')).toBeHidden();
    await expect(page.locator('#filterBarToggle')).toBeHidden();
    await switchTab(page, 'samplers');
    await expect(page.locator('#filterBar')).toBeVisible();
  });

  test('[R] the Collection is one line, open when the source did not answer in full', async ({ page }) => {
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    const line = page.locator('.wir-collection-line');
    // SF46: the backend's type is not on the line ("metrics (csv)") - no provenance in the GUI.
    await expect(line).toContainText('Collection: metrics PARTIAL');
    await expect(line).not.toContainText('csv');
    // E26's source is PARTIAL, so the detail is open; an OK one stays a line.
    await expect(page.locator('details.wir-collection')).toHaveAttribute('open', '');
    await page.evaluate(allUsable);
    await expect(page.locator('details.wir-collection')).not.toHaveAttribute('open', '');
    // Spec 007 (FR-010): a series an assert was judged on over a hole is listed, and opens nothing.
    await expect(page.locator('.wir-unusable-series li')).toHaveCount(1);
    await expect(page.locator('.wir-unusable-series li')).toContainText('db/sparse-coverage on 2 points');
  });

  test('[R] P3: a series with no usable data opens the Collection and is listed with its reason', async ({ page }) => {
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    await page.evaluate(allUsable, 'm.csv has 3 rows for app/cpu and none inside the run');
    await expect(page.locator('details.wir-collection')).toHaveAttribute('open', '');
    const items = page.locator('.wir-unusable-series li');
    // The failed one first, the reason the panel is open; then allUsable's hole, which opens nothing.
    await expect(items).toHaveCount(2);
    await expect(items.first()).toContainText('none inside the run');
    await expect(items.nth(1)).toContainText('db/sparse-coverage on 2 points');
  });

  test('[R] C6: an unusable series no assert reads is listed, and does not open the Collection; an asserted one does', async ({ page }) => {
    // E27 collects every catalogue metric of its two components (D1), and asserts two of them. A
    // catalogue extra that came back with nothing is worth a line, not an open panel: on petstore F2
    // an INSUFFICIENT heap.live.growth nobody asserted opened it on every load. Spec 007: a series
    // missing points is judged (an INSUFFICIENT one is read as PARTIAL), so the shape is a series
    // with no data.
    await loadClean(page, 'E27');
    await switchTab(page, 'server');
    const mutate = (asserted: boolean) => page.evaluate((assertedToo) => {
      const W = window as any;
      const d = JSON.parse(JSON.stringify(W.chartData));
      const empty = (metric: string) => {
        const s = d.serverMetrics.series.find((x: any) => x.component === 'orders-db' && x.metric === metric);
        s.status = 'EMPTY';
        s.instances = [];
      };
      d.serverMetrics.sources.forEach((s: any) => { s.status = 'OK'; delete s.error; });
      d.serverMetrics.series.forEach((x: any) => { x.status = 'OK'; delete x.error; });
      empty('up');
      if (assertedToo) empty('connections.used.pct');
      W.WIR.serverKpis.init(d);
    }, asserted);

    await mutate(false);
    await expect(page.locator('details.wir-collection')).not.toHaveAttribute('open', '');
    const items = page.locator('.wir-unusable-series li');
    await expect(items).toHaveCount(1);
    await expect(items.first()).toContainText('orders-db/up');
    await expect(items.first()).toContainText('(no assert reads it)');

    await mutate(true);
    await expect(page.locator('details.wir-collection')).toHaveAttribute('open', '');
    await expect(items).toHaveCount(2);
    // The one an assert reads first, and not marked.
    await expect(items.nth(0)).toContainText('orders-db/connections.used.pct');
    await expect(items.nth(0)).not.toContainText('no assert reads it');
    await expect(items.nth(1)).toContainText('(no assert reads it)');
  });

  test('[R] 5.7: the Collection says No data, or what a verdict stands on, and which assert reads it', async ({ page }) => {
    // Petstore F5's Collection listed each series as a bare "INSUFFICIENT", custom ones as raw PromQL,
    // with nothing to match them to a row. Grafana says "No data" for an empty result, its query
    // inspector gives what came back against what was asked, and a notice sits on the panel that used
    // the query. Spec 007 (FR-008): what came back is the row's own figures. E27: a point every 1 s,
    // 48 grid times in the judged window; the 20 points cut from 13:29 to 13:50 leave 28.
    await loadClean(page, 'E27');
    await switchTab(page, 'server');
    await page.evaluate(() => {
      const W = window as any;
      const d = JSON.parse(JSON.stringify(W.chartData));
      d.serverMetrics.series.forEach((x: any) => { x.status = 'OK'; delete x.error; });
      const conn = d.serverMetrics.series.find((x: any) => x.component === 'orders-db' && x.metric === 'connections.used.pct');
      conn.instances.forEach((i: any) => { i.points = i.points.slice(0, 10).concat(i.points.slice(30)); });
      const up = d.serverMetrics.series.find((x: any) => x.component === 'orders-db' && x.metric === 'up');
      up.status = 'EMPTY';
      up.instances = [];
      W.WIR.serverKpis.init(d);
    });
    const at = await clockOf(page);
    const items = page.locator('.wir-unusable-series li');
    await expect(items).toHaveCount(2);
    await expect(items.nth(0)).toHaveText('orders-db/connections.used.pct on 28 points · one point every 1 s'
      + ' · coverage 58% (28 of 48) · no point between ' + at(1700000009000) + ' and ' + at(1700000030000)
      + ' · read by orders-db-connections-used-pct');
    await expect(items.nth(1)).toHaveText('orders-db/up No data (no assert reads it)');
  });

  test('[R] 5.7: a custom series is named by the assert that reads it, never its query, and every other reader is listed', async ({ page }) => {
    // The petstore F5 fix (4.1.23): a custom query is named by its first reader's id. The pins above
    // use catalogue series only, where the name is the metric either way, and E28's blank assert has
    // id == query. E28's heap reads heap.used, E26's sparse-coverage reads sparse, and E26's db/lag is
    // read by two asserts (Stage 6).
    await loadClean(page, 'E28');
    await switchTab(page, 'server');
    const e28 = await page.locator('.wir-unusable-series li').allTextContents();
    expect(e28.filter((t) => t.startsWith('app/heap FAILED')), 'heap named by its assert').toHaveLength(1);
    expect(e28.filter((t) => t.startsWith('app/heap.used')), 'never by its query').toEqual([]);

    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    const at = await clockOf(page);
    const items = page.locator('.wir-unusable-series li');
    // Its last point at 13:40, then nothing to the judged window's end.
    await expect(items.first()).toHaveText('db/sparse-coverage on 2 points · one point every 1 s · coverage 4% (2 of 48)'
      + ' · no point between ' + at(1700000020000) + ' and ' + at(1700000048490));
    await page.evaluate(() => {
      const W = window as any;
      const d = JSON.parse(JSON.stringify(W.chartData));
      const lag = d.serverMetrics.series.find((x: any) => x.component === 'db' && x.query === 'lag');
      lag.status = 'EMPTY';
      lag.instances = [];
      W.WIR.serverKpis.init(d);
    });
    await expect(items.filter({ hasText: /^db\/lag/ })).toHaveText(['db/lag-p50-warns No data · read by lag-sustained']);
  });

  test('[R] 5.7 review: past 10,000 steps the Collection still counts the points exactly', async ({ page }) => {
    // Coverage used to reach the page rounded to four places, so N = coverage x M was exact only below
    // 10,000 steps (the Stage 5 review). Spec 007 counts the points themselves (FR-004), so 48 of
    // 20,000 one-second grid times is exact at any length.
    await loadClean(page, 'E27');
    await switchTab(page, 'server');
    await page.evaluate(() => {
      const W = window as any;
      const d = JSON.parse(JSON.stringify(W.chartData));
      d.serverMetrics.window.end = d.serverMetrics.window.start + 20_000_000;
      d.serverMetrics.series.forEach((x: any) => { x.status = 'OK'; delete x.error; });
      W.WIR.serverKpis.init(d);
    });
    const at = await clockOf(page);
    await expect(page.locator('.wir-unusable-series li').first()).toHaveText('orders-db/connections.used.pct'
      + ' on 48 points · one point every 1 s · coverage 0% (48 of 20000) · no point between ' + at(1700000048000)
      + ' and ' + at(1700020000026) + ' · read by orders-db-connections-used-pct');
  });

  test('[U] SF26: a catalogue assert is named by its label, with its id the dim line under it — on the board and in the editor', async ({ page }) => {
    await loadClean(page, 'E27');
    await switchTab(page, 'server');
    const key = await page.evaluate(() => (window as any).WIR.serverKpis._keyOf('orders-db-connections-used-pct'));
    const row = page.locator(`tr.wir-kpi-row[data-kpi-key="${key}"]`);
    // It read "orders-db-connections-used-pct | derived id | Connections used (%)": the derived id
    // in bold, the metric's name as an afterthought. The id stays on screen — it is the JUnit
    // testcase name, what a CI log is searched for — and still says it is derived.
    await expect(row.locator('.wir-kpi-name')).toHaveText('Connections used (%)');
    await expect(row.locator('.wir-kpi-id')).toHaveText('orders-db-connections-used-pct · derived id');
    // The text box still finds it by either.
    await page.fill('#serverSearch', 'orders-db-connections-used');
    await expect(page.locator('tr.wir-kpi-row')).toHaveCount(1);
    await page.fill('#serverSearch', '');

    // The editor's title names it the same way ("Edit server assert — orders-db-connections-used-pct").
    await row.locator('button', { hasText: 'Edit' }).click();
    const head = page.locator('#serverEditor .wir-slideover-head');
    await expect(head.locator('strong')).toHaveText('Edit server assert — Connections used (%)');
    await expect(head.locator('.wir-kpi-id')).toHaveText('orders-db-connections-used-pct');
    // ...and the dialog is still named by its title.
    await expect(page.locator('#serverEditor .wir-slideover')).toHaveAttribute('aria-labelledby', 'serverEditorTitle');
  });

  test('[U] SF26: a card header names its component\'s description once — the badge is the verdict', async ({ page }) => {
    await loadClean(page, 'E27');
    await switchTab(page, 'server');
    const head = page.locator('.wir-component-card[data-component="orders-db"] .wir-component-head');
    // "orders-db Postgres · Orders DB Orders DB PASS".
    await expect(head.locator('.wir-component-type')).toHaveText('Postgres · Orders DB');
    const badge = head.locator('.wir-gate-badge');
    await expect(badge).toHaveText('PASS');
    expect((await head.innerText()).split('Orders DB').length - 1, 'the description, once').toBe(1);
    // A click narrows the board to this card, so the button is named for the component.
    await expect(badge).toHaveAttribute('aria-label', 'Orders DB PASS — show only this component');
  });

  test('[U] SF24: a LOW COVERAGE row counts the instances the JSON and JUnit count', async ({ page }) => {
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    // sparse-coverage was collected and decided nothing: Coverage read "6%" and Instances "—", while
    // E26-report.json and JUnit said 1 instance. Spec 007: its coverage of the judged time, with the count.
    const cells = await page.evaluate(() => {
      const W = (window as any).WIR.serverKpis;
      const row = document.querySelector(`tr.wir-kpi-row[data-kpi-key="${W._keyOf('sparse-coverage')}"]`)!;
      return Array.from(row.children).map((td) => td.textContent!.trim());
    });
    expect(cells[0]).toContain('NOT JUDGED');   // LOW COVERAGE reads NOT JUDGED (spec 011)
    expect(cells[4]).toBe('4% (2 of 48)');      // Coverage
    expect(cells[5]).toBe('1');       // Instances, as serverAsserts[].instances
    // A row that measured nothing still reads a dash in both (the typo-reducer pin, server-tab).
    const noValue = await page.evaluate(() => {
      const W = (window as any).WIR.serverKpis;
      const row = document.querySelector(`tr.wir-kpi-row[data-kpi-key="${W._keyOf('source-never-answered')}"]`)!;
      return [row.children[4].textContent!.trim(), row.children[5].textContent!.trim()];
    });
    expect(noValue).toEqual(['—', '—']);
    // The count is a line of its own, never broken inside: the cell's anywhere-wrap wrote "100% (3 of" over "3)"
    // in the 90px column (spec 007, 2026-12-10). The share on the first line, the count whole on the second, at a
    // wide window and below 1240px, where the column is 84px.
    for (const width of [1440, 1024]) {
      await page.setViewportSize({ width, height: 900 });
      const lines = await page.evaluate(() => {
        const W = (window as any).WIR.serverKpis;
        const cell = document.querySelector(`tr.wir-kpi-row[data-kpi-key="${W._keyOf('sparse-coverage')}"]`)!.children[4];
        const count = cell.querySelector('.wir-cov-count');
        if (!count) return null;
        const range = document.createRange();
        range.selectNodeContents(count);
        const tops = new Set(Array.from(range.getClientRects()).map((r) => Math.round(r.top)));
        return { share: cell.firstChild!.textContent!.trim(), count: count.textContent, countLines: tops.size,
          countBelowShare: count.getBoundingClientRect().top > cell.getBoundingClientRect().top + 4 };
      });
      expect(lines, `${width}px: the Coverage cell has no count line`).not.toBeNull();
      expect(lines).toEqual({ share: '4%', count: '(2 of 48)', countLines: 1, countBelowShare: true });
    }
  });
});

test.describe('Summary — the server card', () => {
  test('[R] the Summary tab carries a server card beside the Asserts card, worst first, with the way to the tab', async ({ page }) => {
    await loadClean(page, 'E26');
    const card = page.locator('#serverStrip .wir-server-strip');
    await expect(card).toBeVisible();
    await expect(card.locator('.wir-gate-label').first()).toHaveText('Server');
    // The verdict the run was gated on (D24), as the header chip says it, then every server assert counted in one
    // line in the console's words (spec 011: the card names no component in its counts).
    await expect(card.locator('.wir-chip-lg')).toHaveText('FAIL');
    await expect(card.locator('.wir-gate-sub')).toHaveText(
      '12 server asserts: 4 passed, 1 warned, 1 failed, 5 not judged, 1 disabled');
    await expect(card.locator('.wir-gate-counts')).toHaveCount(0);
    // Worst first — the FAIL leads. (FAIL ranks 0, and `rank || 99` once sorted it out of the three.)
    const rows = card.locator('.wir-gate-breach');
    await expect(rows).toHaveCount(3);
    // SF26 (moved deliberately from 'kafka · lag-spike'): a line names its component by its label,
    // "Kafka", not the id, as the Server tab's card does.
    await expect(rows.first()).toContainText('Kafka · lag-spike');
    await expect(rows.first()).toContainText('900 msgs vs > 500 msgs');
    // The third reads NOT JUDGED, and the one that could not run comes before the coverage floor: spec 011 made
    // ERROR and SKIPPED one word, and the reason keeps 5.0.0's order (sparse-coverage is declared first).
    await expect(rows.nth(2).locator('.wir-chip')).toHaveText('NOT JUDGED');
    await expect(rows.nth(2)).toContainText('DB · source-never-answered');
    await card.locator('#openServerBtn').click();
    await expect(page.locator('#tab-server')).toHaveClass(/\bactive\b/);
  });

  test('[R] SF22: the card\'s word is the build\'s serverVerdict, on both server fixtures', async ({ page }) => {
    for (const id of ['E26', 'E27']) {
      await loadClean(page, id);
      const verdict = await page.evaluate(() => (window as any).chartData.serverVerdict);
      expect(verdict, `${id} ships the fold's word`).toBeTruthy();
      const word: Record<string, string> = { PASS: 'PASS', WARN: 'WARN', FAIL: 'FAIL', NOT_EVALUATED: 'NOT JUDGED' };
      await expect(page.locator('#serverStrip .wir-chip-lg'), id).toHaveText(word[verdict.status]);
      // And the count line is Java's, written once (GateSummary.countsText), never counted again here.
      expect(verdict.countLine, id).toMatch(/^\d+ server asserts?: /);
      await expect(page.locator('#serverStrip .wir-gate-sub'), id).toHaveText(verdict.countLine);
    }
  });

  test('[U] SF22: the card prints the fold Java chose and never folds again — the asserts in no component included',
    async ({ page }) => {
      // E27 plus an assert naming the undeclared component 'cache', as Java ships that run (V4 of
      // the 2026-10-03 sweep): its components fold to PASS and WARN, but the reserved entry the
      // asserts in no component are counted under is NOT_EVALUATED, and that is serverStatus and
      // the chip's word. The card folded the declared components with a rank table of its own and
      // read WARN beside a NOT EVALUATED chip, on the very run that exits 1.
      await page.addInitScript(() => {
        let stored: any;
        Object.defineProperty(window, 'chartData', {
          configurable: true,
          get() { return stored; },
          set(value) {
            if (value && value.serverGates) {
              value.annotationsDocument.serverMetrics.asserts.push(
                { id: 'cache-lag', component: 'cache', query: 'lag', fail: { gt: 1 } });
              value.serverKpis.push({
                id: 'cache-lag', component: 'cache', query: 'lag', unit: '', reduce: { kind: 'max' },
                across: 'max', status: 'NOT_JUDGED', notJudged: 'INVALID_RULE',
                reason: "component 'cache' is not declared in serverMetrics.components",
                actual: null, coverage: null, instances: 0, fail: { gt: 1 },
              });
              const counts = { total: 1, disabled: 0, noMatch: 0, invalidRule: 1, loadNotAchieved: 0,
                noValue: 0, sourceFailed: 0, lowCoverage: 0, tooFewPoints: 0 };
              value.serverVerdict = {
                status: 'NOT_EVALUATED', countLine: 'the count line as Java writes it',
                reserved: { id: '(no gate)', label: '(no component)',
                  // evaluated: 1, as Java ships it — an INVALID_RULE assert is counted as evaluated.
                  collectionId: value.serverGates[0].collectionId, status: 'NOT_EVALUATED', declared: 1,
                  evaluated: 1, passed: 0, warned: 0, failed: 0, notJudged: counts },
              };
            }
            stored = value;
          },
        });
      });
      await loadClean(page, 'E27');
      const card = page.locator('#serverStrip .wir-server-strip');
      await expect(card.locator('.wir-chip-lg')).toHaveText('NOT JUDGED');
      // The count line is Java's; the card counts nothing itself (spec 011).
      await expect(card.locator('.wir-gate-sub')).toHaveText('the count line as Java writes it');
      await expect(card.locator('.wir-gate-counts')).toHaveCount(0);
      await expect(card.locator('.wir-gate-breach', { hasText: 'cache-lag' }))
        .toContainText('(no component) · cache-lag');
    });

  test('[U] SF26: one name per assert on the card — a catalogue one by its label, its id the dim line under it', async ({ page }) => {
    await loadClean(page, 'E27');
    const card = page.locator('#serverStrip .wir-server-strip');
    await expect(card.locator('.wir-gate-counts')).toHaveCount(0);
    // "events · events-consumer-lag-max": the component by its id where the Server tab names it "Event
    // bus", and the metric never by name.
    const line = card.locator('.wir-gate-breach').first();
    await expect(line.locator('strong')).toHaveText('Event bus · Consumer lag, worst partition (msgs)');
    await expect(line.locator('.wir-kpi-id')).toHaveText('events-consumer-lag-max');
  });

  test('[R] a run that declared no server asserts has no server card', async ({ page }) => {
    await loadClean(page, 'E10');
    await expect(page.locator('.wir-server-strip')).toHaveCount(0);
  });
});

test.describe('Generate, with a review (U9d)', () => {
  test('[U] Generate opens a review; unticked seeds are not added, an edited band is', async ({ page }) => {
    await loadClean(page, 'E27');
    await switchTab(page, 'server');
    await page.click('.wir-server-actions .wir-btn:has-text("Generate from this run")');
    const review = page.locator('#serverDialog .wir-seed-review');
    // Every collected catalogue series no assert judges whose seed passes this run. Since Q9 E27
    // carries database.size.growth, and pg-1's up = 0: up folds to its worst instance (SF2), so
    // the catalogue's fail < 1 FAILs this run, and a seed that does not pass its own run is no
    // seed — up is not offered.
    await expect(review.locator('tbody tr td:nth-child(3)')).toHaveText(['Longest open transaction (s)',
      'Cache hit ratio (%)', 'Database size growth (bytes/min)', 'Brokers in the cluster', 'Messages in (msg/s)']);
    // Nothing is added until Add.
    expect(await page.evaluate(() => JSON.parse((window as any).WIR.document.text()).serverMetrics.asserts.length)).toBe(2);

    await review.locator('[data-wir-dlg="seed:2"]').uncheck();
    await review.locator('[data-wir-dlg="seedfail:0"]').fill('9');
    await expect(page.locator('#serverAddSeedsBtn')).toHaveText('Add 4 server asserts');
    await page.click('#serverAddSeedsBtn');

    const asserts = await page.evaluate(() => JSON.parse((window as any).WIR.document.text()).serverMetrics.asserts);
    expect(asserts.length).toBe(6);
    const added = asserts.slice(2);
    expect(added.map((k: any) => k.metric)).toEqual(['transaction.longest.seconds', 'cache.hit.pct', 'brokers', 'messages.in.rate']);
    expect(added[0].fail).toEqual({ gt: 9 });
    added.forEach((k: any) => expect(k.query).toBeUndefined());
  });

  test('[U] SF12/SF13: an erased or blank fail is no fail band, and each seed reads what the board will', async ({ page }) => {
    await loadClean(page, 'E27');
    await switchTab(page, 'server');
    await page.click('.wir-server-actions .wir-btn:has-text("Generate from this run")');
    const review = page.locator('#serverDialog .wir-seed-review');
    // Seed 0 is Longest open transaction: warn > 3.6, fail > 4.3. Every seed passes its own run.
    await expect(review.locator('thead th').last()).toHaveText('Verdict');
    await expect(review.locator('tbody tr .wir-chip')).toHaveText(['PASS', 'PASS', 'PASS', 'PASS', 'PASS']);
    // A fail value under its run's own number: judged live, by the board's derivation.
    await review.locator('[data-wir-dlg="seedfail:0"]').fill('2');
    await expect(review.locator('tr[data-seed="0"] .wir-chip')).toHaveText('FAIL');
    // ...with the warning the editor would give the same assert: its warn > 3.6 can no longer fire.
    // Shown, never blocking.
    await expect(review.locator('tr[data-seed="0"] .wir-editor-warning'))
      .toHaveText([/^warn can never fire: fail > 2 s is tested first and already covers warn > 3\.6 s/]);
    await expect(review.locator('tr[data-seed="1"] .wir-editor-warning')).toHaveCount(0);
    await expect(page.locator('#serverAddSeedsBtn')).toBeEnabled();
    // Erased, the seeded fail used to be written anyway; one space wrote fail > 0. Both are no
    // fail band now — the seed keeps its warn, as Set thresholds would.
    await review.locator('[data-wir-dlg="seedfail:0"]').fill('');
    await review.locator('[data-wir-dlg="seedfail:1"]').fill(' ');
    for (const i of [2, 3, 4]) await review.locator(`[data-wir-dlg="seed:${i}"]`).uncheck();
    await expect(page.locator('#serverAddSeedsBtn')).toBeEnabled();
    await page.click('#serverAddSeedsBtn');
    const added = (await page.evaluate(() => JSON.parse((window as any).WIR.document.text()).serverMetrics.asserts)).slice(2);
    expect(added.map((k: any) => [k.metric, k.warn, k.fail])).toEqual([
      ['transaction.longest.seconds', { gt: 3.6 }, undefined],
      ['cache.hit.pct', { lt: 73 }, undefined],
    ]);
  });
});

/** Value over time as drawn for one assert: its points, its first x, and its breach wash. */
async function overTime(page: Page, id: string) {
  return page.evaluate((assertId) => {
    const W = (window as any).WIR.serverKpis;
    const el = document.getElementById('serverChart-' + W._keyOf(assertId));
    const inst = el && (window as any).echarts.getInstanceByDom(el);
    if (!inst) return null;
    const s = inst.getOption().series[0];
    // Red only: what hangs on a value outside the judged time is grey, and named (F-836).
    const areas = s.markArea && s.markArea.data
      ? s.markArea.data.filter((a: any) => a[0].name !== 'Not judged')
        .map((a: any) => [a[0].xAxis, a[1].xAxis]) : [];
    return { points: s.data.length, firstX: s.data[0][0], areas };
  }, id);
}

test.describe('Server tab — Value over time has its own granularity (SF39, SF42)', () => {
  test('[U] SF39: a granularity set on the Timeline tab never re-buckets a server chart — a 10 s spike is not a 48 s wash',
    async ({ page }) => {
      // The client filter bar's granularity (and autoDetectGranularity, which sets it on every run
      // over five minutes) re-bucketed the server charts although D4 hides that bar here. At 10m,
      // E26's lag-spike was two points — one a bucket BEFORE the axis — and one red wash across
      // the whole 48 s window, for a breach of 10 s.
      await loadClean(page, 'E26');
      await switchTab(page, 'server');
      await page.evaluate(() => { const W = (window as any).WIR.serverKpis; W.toggle(W._keyOf('lag-spike')); });
      await expect.poll(() => overTime(page, 'lag-spike').then((c) => c && c.points)).toBe(49);
      const atStep = (await overTime(page, 'lag-spike'))!;
      expect(atStep.areas).toHaveLength(1);
      expect(atStep.areas[0][1] - atStep.areas[0][0], 'the stretch that breached, ten 1s steps').toBe(10000);

      // The bar on another tab, and the rebuild its change sets off for every chart on the page.
      await switchTab(page, 'timeline');
      await page.selectOption('#granularitySelect', '600000');
      await page.waitForTimeout(400);
      await switchTab(page, 'server');
      const after = (await overTime(page, 'lag-spike'))!;
      expect(after, 'still drawn at the collection step').toEqual(atStep);
      // At 10m the first point was a bucket ten minutes before the axis; at the step it is the
      // collector's own first point, one step outside the window at most.
      const w = await page.evaluate(() => (window as any).chartData.serverMetrics.window);
      expect(after.firstX, 'no bucket minutes before the axis').toBeGreaterThan(w.start - 60000);
      // ...and the panel says what it is drawn at.
      await expect(page.locator('.wir-server-granularity')).toHaveValue('0');
      await expect(page.locator('.wir-server-granularity option:checked')).toHaveText('Collection step (1s)');
    });

  test('[U] SF42: the panel\'s selector offers the step and the coarser rungs shorter than the window, and moves every open row',
    async ({ page }) => {
      await loadClean(page, 'E26');
      await switchTab(page, 'server');
      await page.evaluate(() => {
        const W = (window as any).WIR.serverKpis;
        W.toggle(W._keyOf('lag-spike'));
        W.toggle(W._keyOf('lag-sustained'));
      });
      const selects = page.locator('.wir-chart-row .wir-server-granularity');
      await expect(selects).toHaveCount(2);
      // One per open row, on Value over time only: Per instance is one number per instance whatever
      // the bucket. The title stays the panel's name.
      await expect(page.locator('.wir-chart-row .wir-panel-title')).toHaveText(
        ['Value over time', 'Per instance', 'Value over time', 'Per instance']);
      // E26 is 48 s at a 1 s step: 1m and coarser would fold the run into one point.
      expect(await selects.first().locator('option').allTextContents())
        .toEqual(['Collection step (1s)', '5s', '10s', '30s']);
      await expect(selects.first()).toHaveAttribute('aria-label', 'Granularity of Value over time');
      await expect.poll(() => overTime(page, 'lag-sustained').then((c) => c && c.points)).toBe(49);

      // 48 s in 10 s buckets, plus the bucket of the collector's one point before the window:
      // exactly 6 — an upper bound let a chart bucketed coarser than the rung chosen pass.
      await selects.first().selectOption('10000');
      await expect.poll(() => overTime(page, 'lag-spike').then((c) => c && c.points)).toBe(6);
      await expect.poll(() => overTime(page, 'lag-sustained').then((c) => c && c.points)).toBe(6);
      await expect(selects.nth(1), 'one choice for every open row, as the Samplers tab\'s').toHaveValue('10000');
      // A closed select stepped with the arrow keys commits on every press: the select in hand is
      // never rebuilt under them (SF30's rule), so the next press still lands.
      await selects.first().focus();
      await stepSelect(page, selects.first(), -1);
      await expect(selects.first()).toBeFocused();
      await expect(selects.first()).toHaveValue('5000');
      await expect.poll(() => overTime(page, 'lag-spike').then((c) => c && c.points)).toBe(11);
      await stepSelect(page, selects.first(), -1);
      await expect(selects.first()).toBeFocused();
      await expect(selects.first()).toHaveValue('0');
      await expect.poll(() => overTime(page, 'lag-spike').then((c) => c && c.points)).toBe(49);
      // A row opened now draws at the choice in force, and a re-render keeps it.
      await selects.first().selectOption('30000');
      await page.evaluate(() => { const W = (window as any).WIR.serverKpis; W.toggle(W._keyOf('lag-p50-warns')); });
      await expect(page.locator('.wir-chart-row .wir-server-granularity')).toHaveCount(3);
      for (const s of await page.locator('.wir-chart-row .wir-server-granularity').all()) {
        await expect(s).toHaveValue('30000');
      }
      await expect.poll(() => overTime(page, 'lag-p50-warns').then((c) => c && c.points)).toBe(3);
    });
});

test.describe('Server tab — what a coarser rung draws (REV-10)', () => {
  // The drawn line is the verdict's reducer at every rung: a max assert's bucket is the highest point
  // in it, any other reducer's the mean. SF42 counts the points at each rung and nothing read their
  // values, so a max drawn as a mean - the spike the build judged washed out - passed (Stage 6).
  const line = (page: Page, id: string) => page.evaluate((assertId) => {
    const W = (window as any).WIR.serverKpis;
    const el = document.getElementById('serverChart-' + W._keyOf(assertId));
    const inst = el && (window as any).echarts.getInstanceByDom(el);
    return inst ? inst.getOption().series[0].data.map((p: any) => [p[0], p[1]]) : null;
  }, id);

  test('[U] at 10s lag-spike (max) draws the highest point of each bucket and lag-p50-warns (p50) its mean',
    async ({ page }) => {
      await loadClean(page, 'E26');
      await switchTab(page, 'server');
      await page.evaluate(() => {
        const W = (window as any).WIR.serverKpis;
        W.toggle(W._keyOf('lag-spike'));
        W.toggle(W._keyOf('lag-p50-warns'));
      });
      await expect.poll(() => overTime(page, 'lag-spike').then((c) => c && c.points)).toBe(49);
      // Both read `lag` across max: one line at the step, which each rung buckets by its own mode.
      const atStep = (await line(page, 'lag-spike'))!;
      expect(await line(page, 'lag-p50-warns'), 'one series, one line at the step').toEqual(atStep);

      await page.locator('.wir-chart-row .wir-server-granularity').first().selectOption('10000');
      await expect.poll(() => overTime(page, 'lag-spike').then((c) => c && c.points)).toBe(6);
      const maxed = (await line(page, 'lag-spike'))!;
      const meaned = (await line(page, 'lag-p50-warns'))!;
      const inBucket = (b: number) => atStep.filter((p: number[]) => p[1] !== null && p[0] >= b && p[0] < b + 10000)
        .map((p: number[]) => p[1]);
      let differ = 0;
      maxed.forEach((p: number[], i: number) => {
        const vs = inBucket(p[0]);
        expect(vs.length, `bucket ${p[0]} holds points`).toBeGreaterThan(0);
        expect(p[1], `lag-spike at ${p[0]}: the bucket's highest`).toBe(Math.max(...vs));
        const mean = vs.reduce((a: number, v: number) => a + v, 0) / vs.length;
        expect(meaned[i][0]).toBe(p[0]);
        expect(Math.abs(meaned[i][1] - mean), `lag-p50-warns at ${p[0]}: the bucket's mean`).toBeLessThan(1e-9);
        if (p[1] !== meaned[i][1]) differ++;
      });
      expect(differ, 'the spike is in a bucket where the two modes part').toBeGreaterThan(0);
      expect(Math.max(...maxed.map((p: number[]) => p[1])), 'the drawn max reaches the step-level spike')
        .toBe(Math.max(...atStep.filter((p: number[]) => p[1] !== null).map((p: number[]) => p[1])));
    });
});

test.describe('Server tab — the filter row (SF40, SF41)', () => {
  // The board's toolbar is the table toolkit's since spec 002 (stage 7): its chips count every row, whatever the
  // other filters select (FR-062), as the Asserts tab's do.
  const chips = (page: Page) => page.locator('#tab-server .wir-table-toolbar[data-table="serverKpiTable"] .wir-status-chip');

  test('[U] SF40: typing in the filter box narrows the board and offers Clear filters, keeping the focus; the chips keep counting every row',
    async ({ page }) => {
      // U6's residue: Clear filters was rebuilt only by a full render, so "lag" left three rows with no Clear
      // filters. The counts no longer follow the search (FR-062).
      await loadClean(page, 'E26');
      await switchTab(page, 'server');
      const every = await chips(page).allTextContents();
      const box = page.locator('#serverSearch');
      await box.click();
      await page.keyboard.type('lag');
      await expect(page.locator('#serverKpiTable tbody tr.wir-kpi-row')).toHaveCount(3);
      await expect(chips(page)).toHaveText(every);
      await expect(page.locator('#tab-server .wir-table-toolbar[data-table="serverKpiTable"] .wir-clear-filters')).toBeVisible();
      await expect(box).toBeFocused();
      await expect(box).toHaveValue('lag');

      // Nothing left: the board says so, beside its own way out.
      await page.keyboard.type('zz');
      await expect(page.locator('#serverBoard')).toContainText('No server assert matches these filters.');
      await expect(box).toBeFocused();
      await page.locator('#tab-server .wir-table-toolbar[data-table="serverKpiTable"] .wir-clear-filters').click();
      await expect(page.locator('#serverKpiTable tbody tr.wir-kpi-row')).toHaveCount(12);
      await expect(page.locator('#serverSearch')).toHaveValue('');
      await expect(page.locator('#tab-server .wir-table-toolbar[data-table="serverKpiTable"] .wir-clear-filters')).toHaveCount(0);
    });

  test('[U] SF41: the status chips read as the Asserts tab\'s — "FAIL 1" — and say whether they are on, with no "Not judged ▾" on either tab',
    async ({ page }) => {
      await loadClean(page, 'E26');
      await switchTab(page, 'server');
      // They read "All (12) | FAIL (1) | …" with no aria-pressed, beside the Asserts tab's "FAIL 1". Since spec 002
      // they are the Asserts tab's chips: no "All" chip, every chip off until pressed.
      const texts = await chips(page).allTextContents();
      expect(texts).toContain('FAIL 1');
      expect(texts.reduce((n, t) => n + Number(t.split(' ').pop()), 0), 'the chips count every row').toBe(12);
      for (const t of texts) expect(t, 'no parenthesised count').not.toMatch(/\(\d+\)/);
      expect(await chips(page).evaluateAll((els) => els.map((e) => e.getAttribute('aria-pressed'))))
        .toEqual(texts.map(() => 'false'));

      await chips(page).filter({ hasText: /^FAIL 1$/ }).click();
      await expect(chips(page).filter({ hasText: /^FAIL 1$/ })).toHaveAttribute('aria-pressed', 'true');
      await expect(page.locator('#serverKpiTable tbody tr.wir-kpi-row')).toHaveCount(1);

      // "No verdict" is one chip, NOT JUDGED, beside DISABLED (spec 011), on both tabs (Q12):
      // §3's "Not judged ▾" contradicted its own "shaped like the Asserts tab", which has no ▾.
      await chips(page).filter({ hasText: /^FAIL 1$/ }).click();
      await expect(page.locator('#tab-server .wir-table-toolbar[data-table="serverKpiTable"]')).not.toContainText('Not judged');
      await expect(page.locator('#tab-server .wir-table-toolbar[data-table="serverKpiTable"] .wir-status-chips')).not.toContainText('▾');
      expect(texts).toEqual(expect.arrayContaining(['NOT JUDGED 5', 'DISABLED 1']));
      for (const t of texts) expect(t).not.toMatch(/^(ERROR|SKIPPED|NO DATA) /);
      await switchTab(page, 'asserts');
      const asserts = await page.locator('#tab-asserts .wir-status-chip').allTextContents();
      expect(asserts.length).toBeGreaterThan(0);
      for (const t of asserts) expect(t).toMatch(/^[A-Z][A-Z ]* \d+$/);
      await expect(page.locator('#tab-asserts .wir-status-chips')).not.toContainText('Not judged');
    });

  test('[U] SF41: a component badge is a toggle in the same set, and says whether it is on', async ({ page }) => {
    // filterGate flips state.filters.gate as a chip flips the status, but the badge carried no
    // aria-pressed, and once on its name still said "— show only this component".
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    const badge = page.locator('.wir-component-card[data-component="kafka"] .wir-gate-badge');
    await expect(badge).toHaveAttribute('aria-pressed', 'false');
    await expect(badge).toHaveAttribute('aria-label', /— show only this component$/);
    await badge.focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('#serverBoard .wir-component-card')).toHaveCount(1);
    await expect(badge).toHaveAttribute('aria-pressed', 'true');
    await expect(badge).toHaveAttribute('aria-label', /— show every component$/);
    await expect(badge).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(badge).toHaveAttribute('aria-pressed', 'false');
  });
});

test.describe('Server tab — SF46 residue', () => {
  test('[U] SF46: a row whose reducer did not parse prints no "? across max"', async ({ page }) => {
    // F4 took "judged: ? across max" off the chart note; 4a's reducer line put it back on the row.
    // The reason row under it already quotes what the file wrote ('maxx').
    await loadClean(page, 'E26');
    await switchTab(page, 'server');
    const row = page.locator('tr.wir-kpi-row', { has: page.locator('.wir-kpi-name:text-is("typo-reducer")') });
    await expect(row.locator('.wir-chip')).toHaveText('NOT JUDGED');
    await expect(row.locator('.wir-kpi-reduce')).toHaveCount(0);
    await expect(row).not.toContainText('?');
    await expect(row.locator('xpath=following-sibling::tr[1]')).toContainText('maxx');
    // A reducer the assert chose and Java read is still said.
    const sustained = page.locator('tr.wir-kpi-row', { has: page.locator('.wir-kpi-name:text-is("lag-sustained")') });
    await expect(sustained.locator('.wir-kpi-reduce')).toContainText('across');
  });
});
