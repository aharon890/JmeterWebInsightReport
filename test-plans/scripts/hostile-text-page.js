// Hostile text (M-WIR-SECURITY-01, run-error-tests.sh N28-N32): what a report does with the generator's markers, read
// from the page opened over file:// in Playwright's Chromium (a new context, Light theme, UTC), every request that is
// not file: or data: blocked and listed. Reading only: hostile-text.py check judges.
//
//   node hostile-text-page.js <playwright dir> <report.html> <page.json>
//
// Before the page loads it defines ws1Mark (the one function a marker calls: it only writes to the console), wraps
// every way a script writes markup (innerHTML and outerHTML of an element or a shadow root, insertAdjacentHTML,
// document.write, Range.createContextualFragment) to count each write by its line of report.js and to note a write
// whose markup carries a marker as markup rather than as text, and watches the document for an element a marker
// makes (img[onerror], b[data-ws1], svg[data-ws1], a script that calls ws1Mark). It then opens every tab, shows the
// tooltip of every chart at its first points, asks every legend's tooltip formatter, opens each error row and its raw
// body, each sampler row and badge, the notes preview, the rule and server editors, the document editor, the
// component dialog and the k6 tab's request panels, and records which fields the page showed as text.
//
// WIR_SECURITY_PLANT plants a fault in a copy of the page beside it (the sidecar still resolves), to show the checks
// red: escape-off (escapeHtml returns its input) and banner-markup (the sidecar banner's lines written as markup).
'use strict';
const path = require('path');
const fs = require('fs');

const PLANTS = {
  'escape-off': [/return String\(text\)\.replace\(\/&\/g, '&amp;'\)\.replace\(\/<\/g, '&lt;'\)\.replace\(\/>\/g, '&gt;'\)\.replace\(\/"\/g, '&quot;'\);/,
    'return String(text);'],
  'banner-markup': [/line\.textContent = lines\[i\];/, 'line.innerHTML = lines[i];'],
};

function init() {
  try { localStorage.setItem('wir_darkMode', 'false'); } catch (e) { /* file:// */ }
  const W = window;
  const S = W.__ws1 = { marks: [], writes: 0, lines: {}, raw: [], made: [], shown: {} };
  W.ws1Mark = function (id) { S.marks.push(String(id)); try { console.log('WS1-MARK ' + id); } catch (e) { /* none */ } };
  const RAW = [/<img src="data:x" onerror="ws1Mark\('([A-Z0-9-]+)'\)"/g, /<svg data-ws1="([A-Z0-9-]+)"/g,
    /<b data-ws1="([A-Z0-9-]+)"/g, /<script>ws1Mark\('([A-Z0-9-]+)'\)<\/script>/g];
  function where() {
    const frames = (new Error().stack || '').split('\n');
    for (const f of frames) {
      const m = /(file:[^\s)]+):(\d+):(\d+)\)?\s*$/.exec(f);
      if (m) return Number(m[2]);
    }
    return null;
  }
  function note(via, html) {
    if (typeof html !== 'string' || html.indexOf('ws1') < 0) return;
    const line = where();
    for (const re of RAW) {
      re.lastIndex = 0;
      let m;
      while ((m = re.exec(html))) S.raw.push({ via, id: m[1], htmlLine: line });
    }
  }
  S.note = note;
  function wrote(via, html) {
    S.writes++;
    const line = where();
    if (line != null) S.lines[line] = (S.lines[line] || 0) + 1;
    note(via, html);
  }
  const props = [[Element.prototype, 'innerHTML'], [Element.prototype, 'outerHTML']];
  if (W.ShadowRoot) props.push([ShadowRoot.prototype, 'innerHTML']);
  for (const [proto, prop] of props) {
    const d = Object.getOwnPropertyDescriptor(proto, prop);
    if (!d || !d.set) continue;
    Object.defineProperty(proto, prop, { configurable: true, enumerable: d.enumerable, get: d.get,
      set: function (v) { wrote(prop, v); return d.set.call(this, v); } });
  }
  const iah = Element.prototype.insertAdjacentHTML;
  Element.prototype.insertAdjacentHTML = function (pos, html) { wrote('insertAdjacentHTML', html); return iah.call(this, pos, html); };
  const dw = Document.prototype.write;
  Document.prototype.write = function () { wrote('document.write', Array.prototype.join.call(arguments, '')); return dw.apply(this, arguments); };
  const ccf = Range.prototype.createContextualFragment;
  Range.prototype.createContextualFragment = function (h) { wrote('createContextualFragment', h); return ccf.call(this, h); };
  const SEL = 'img[onerror*="ws1Mark"], b[data-ws1], svg[data-ws1], a[href^="javascript:ws1"]';
  new MutationObserver((list) => {
    for (const r of list) {
      for (const n of r.addedNodes) {
        if (n.nodeType !== 1) continue;
        const hits = (n.matches && n.matches(SEL)) ? [n] : [];
        if (n.querySelectorAll) hits.push(...n.querySelectorAll(SEL));
        for (const e of hits) {
          S.made.push({ tag: e.tagName.toLowerCase(), ws1: e.getAttribute('data-ws1') ||
            String(e.getAttribute('onerror') || e.getAttribute('href') || '').slice(0, 40) });
        }
        const scripts = n.tagName === 'SCRIPT' ? [n] : (n.querySelectorAll ? Array.from(n.querySelectorAll('script')) : []);
        for (const s of scripts) {
          if (/^\s*ws1Mark\('[A-Z0-9-]+'\)\s*$/.test(s.textContent || '')) S.made.push({ tag: 'script', ws1: s.textContent.trim() });
        }
      }
    }
  }).observe(document, { childList: true, subtree: true });
}

async function interact(page) {
  return page.evaluate(async () => {
    const W = window;
    const S = W.__ws1;
    const wait = (ms) => new Promise((r) => setTimeout(r, ms));
    let n = 0;
    const scan = () => {
      const texts = [document.title, document.body ? document.body.innerText : ''];
      document.querySelectorAll('input, textarea, select').forEach((e) => texts.push(e.value || ''));
      document.querySelectorAll('[title]').forEach((e) => texts.push(e.getAttribute('title')));
      const all = texts.join('\n');
      const re = /ws1-([A-Z][0-9]{2})/g;
      let m;
      while ((m = re.exec(all))) S.shown[m[1]] = (S.shown[m[1]] || 0) + 1;
      if (/\[\[1337\]\]|__1337__|1337 1337/.test(all)) S.thymeleaf = true;
    };
    // The reader's own marker, typed into editors (R01: no field of the run's; the same shape as the generator's)
    const TYPED = 'ws1-R01<img src="data:x" onerror="ws1Mark(\'R01\')"><b data-ws1="R01">R01</b>'
      + '"><svg data-ws1="R01-q" onload="ws1Mark(\'R01-q\')">\');ws1Mark(\'R01-j\');(\'';
    const act = async (fn, ms) => { try { await fn(); n++; } catch (e) { /* a control that is not there */ } await wait(ms || 150); scan(); };
    const click = async (sel, max, after) => {
      const els = Array.from(document.querySelectorAll(sel)).slice(0, max || 3);
      for (const el of els) { await act(() => el.click(), 250); if (after) await act(after, 150); }
    };
    const charts = async () => {
      if (!W.echarts) return;
      const doms = Array.from(document.querySelectorAll('[_echarts_instance_]')).filter((d) => d.offsetParent !== null);
      for (const dom of doms) {
        const inst = W.echarts.getInstanceByDom(dom);
        if (!inst) continue;
        let opt = null;
        try { opt = inst.getOption(); } catch (e) { continue; }
        const series = (opt && opt.series) || [];
        for (let si = 0; si < Math.min(series.length, 6); si++) {
          for (let di = 0; di < 3; di++) {
            await act(() => inst.dispatchAction({ type: 'showTip', seriesIndex: si, dataIndex: di }), 30);
          }
        }
        await act(() => inst.dispatchAction({ type: 'hideTip' }), 20);
        for (const lg of (opt.legend || [])) {
          const f = lg && lg.tooltip && lg.tooltip.formatter;
          if (typeof f !== 'function') continue;
          for (const d of (lg.data || []).slice(0, 40)) {
            const name = typeof d === 'string' ? d : d && d.name;
            try { S.note('legend tooltip formatter', String(f({ name }))); n++; } catch (e) { /* none */ }
          }
        }
        for (const s of series) {
          for (const k of ['markLine', 'markArea']) {
            const ml = s[k];
            const tf = ml && ml.tooltip && ml.tooltip.formatter;
            if (typeof tf === 'function') {
              for (const d of (ml.data || []).slice(0, 10)) { try { S.note(k + ' tooltip formatter', String(tf({ data: d, name: d && d.name }))); n++; } catch (e) { /* none */ } }
            }
          }
        }
      }
    };
    // Every field of an open editor or dialog, as if typed into: input and change, so each live refresh rebuilds its
    // markup from the rule the page holds (whose id and description are markers). With `typed`, a text field first
    // takes the reader's own marker R01, as a tester would type it. The fields are found again before each one: a
    // field that rebuilds the editor (a select) would leave the rest detached.
    const FIELDS = '.wir-slideover input, .wir-slideover textarea, .wir-slideover select,'
      + ' [role="dialog"] input, [role="dialog"] textarea, [role="dialog"] select';
    const textField = (el) => el.tagName === 'TEXTAREA' || (el.tagName === 'INPUT' && /^(text|search|)$/.test(el.type));
    const poke = async (max, typed) => {
      for (let i = 0; i < (max || 14); i++) {
        const el = Array.from(document.querySelectorAll(FIELDS)).filter((e) => e.offsetParent !== null && e.type !== 'file')[i];
        if (!el) break;
        await act(() => {
          if (typed && textField(el)) el.value = TYPED;
          el.dispatchEvent(new Event('input', { bubbles: true }));
          el.dispatchEvent(new Event('change', { bubbles: true }));
        }, 60);
      }
    };
    // Each search box of the open tab typed into and cleared, so the tables redraw their rows and fold lines
    const search = async (id) => {
      const pane = document.getElementById('tab-' + id) || document;
      const els = Array.from(pane.querySelectorAll('input[data-wir-table-search], input[type="search"], input[oninput]'))
        .filter((e) => e.offsetParent !== null && !e.closest('.wir-slideover, [role="dialog"]')).slice(0, 6);
      for (const el of els) {
        for (const v of ['ws1-T', '']) {
          await act(() => { el.value = v; el.dispatchEvent(new Event('input', { bubbles: true })); }, 120);
        }
      }
    };
    const tab = async (id) => {
      if (typeof W.switchTab === 'function') await act(() => W.switchTab(id), 700);
      await charts();
      await search(id);
    };
    scan();
    for (const id of ['summary', 'timeline', 'samplers', 'errors', 'compare', 'asserts', 'server', 'tool', 'notes']) {
      await tab(id);
      // Not the Clock/Elapsed toggle: it writes a constant glyph, and after it every chart with a category axis throws
      // "Invalid time value" (tracker F-191, known), which would read here as a page error of the hostile text
      if (id === 'samplers') {
        await click('#samplerTable tbody tr[data-sampler]', 4, charts);
        await click('#samplerTable .assert-badge-mini', 3);
      }
      if (id === 'errors') {
        const rows = Array.from(document.querySelectorAll('#errorDetailsTable tbody tr.error-row-main')).slice(0, 12);
        for (const row of rows) {
          await act(() => row.click(), 120);
          const next = row.nextElementSibling;
          const raw = next && next.querySelector('button[onclick^="toggleBodyRaw"]');
          if (raw) { await act(() => raw.click(), 80); await act(() => raw.click(), 80); }
          await act(() => row.click(), 60);
        }
        await click('#errorSummaryTable tbody tr[data-sampler]', 4);
      }
      if (id === 'asserts') {
        await click('[onclick^="WIR.asserts.edit("]', 4, async () => { await poke(); W.WIR.asserts.closeEditor(); });
        await click('[onclick^="WIR.asserts.edit("]', 1, async () => { await poke(14, true); W.WIR.asserts.closeEditor(); });
        // The document editor: the reader's marker typed as text that is not JSON (the refusal quotes it), then as
        // keys and values of a document, then the page's own text back, applied
        await click('[onclick^="WIR.asserts.openDocument("]', 1, async () => {
          const box = document.querySelector('.wir-slideover textarea');
          const own = box ? box.value : null;
          const type = async (text) => { if (box) await act(() => { box.value = text; box.dispatchEvent(new Event('input', { bubbles: true })); }, 120); };
          await type(TYPED);
          await type(JSON.stringify({ assertions: [{ id: TYPED, metric: TYPED, target: { sampler: TYPED } }],
            serverMetrics: { components: { [TYPED]: { type: TYPED } }, asserts: [{ component: TYPED, id: TYPED, query: TYPED }] } }));
          await type(JSON.stringify({ serverMetrics: { components: { [TYPED]: TYPED } } }));
          if (own !== null) await type(own);
          await act(() => W.WIR.asserts.applyDocument(), 300);
          W.WIR.asserts.closeDocument();
        });
        await click('.wir-matches-btn', 3);
        await click('[onclick^="WIR.asserts.add("]', 1, async () => { await poke(); W.WIR.asserts.closeEditor(); });
        if (W.WIR && W.WIR.asserts && typeof W.WIR.asserts.generate === 'function') {
          await act(() => W.WIR.asserts.generate(), 300);
          await act(() => W.WIR.asserts.setWizardSearch('ws1'), 150);
          await click('input[data-wz-sampler]', 2);
          await act(() => W.WIR.asserts.setWizardSearch(''), 150);
          await poke(6);
          await act(() => W.WIR.asserts.closeWizard(), 150);
        }
        await charts();
      }
      if (id === 'server') {
        await click('[onclick^="WIR.serverKpis.toggle("]', 3, charts);
        await click('[onclick^="WIR.serverKpis.expandAll("]', 1, charts);
        await click('[onclick^="WIR.serverKpis.edit("]', 3, async () => { await poke(); W.WIR.serverKpis.closeEditor(); });
        await click('[onclick^="WIR.serverKpis.edit("]', 1, async () => { await poke(14, true); W.WIR.serverKpis.closeEditor(); });
        await click('[onclick^="WIR.serverKpis.componentMenu("]', 2);
        await click('[onclick^="WIR.serverKpis.editComponent("]', 1, async () => { await poke(); W.WIR.serverKpis.closeDialog(); });
        await click('[onclick^="WIR.serverKpis.open("]', 2);
      }
      if (id === 'tool') {
        await click('[onclick^="WIR.toolTab.openRequest("]', 3, charts);
        await click('[onclick^="WIR.toolTab.toggleTiming("]', 2);
      }
      if (id === 'notes') {
        const p = document.getElementById('notesPreview');
        if (p && p.style.display === 'none' && typeof W.toggleNotesPreview === 'function') await act(() => W.toggleNotesPreview(), 200);
        await click('#notesPreview a', 5);
      }
    }
    scan();
    const banner = Array.from(document.querySelectorAll('[data-wir-payload-error]')).map((b) => b.textContent).join(' | ');
    return { interactions: n, banner, chartsDrawn: document.querySelectorAll('[_echarts_instance_]').length,
      hasData: !!W.globalChartData };
  });
}

(async () => {
  const [pwDir, report, outFile] = process.argv.slice(2);
  const plant = process.env.WIR_SECURITY_PLANT || '';
  const out = { report: path.basename(report), plant: plant || null };
  let target = path.resolve(report);
  const html = fs.readFileSync(target, 'utf8');
  const lines = html.split('\n');
  const jsAt = lines.findIndex((l) => l.indexOf(' * JMeter Web Insight Report') === 0);
  const jsOffset = jsAt >= 0 ? (jsAt + 1) - 2 : null;  // the HTML line of report.js's line 2, less 2
  let jsEnd = jsAt;                                       // the HTML line that closes report.js's script
  while (jsAt >= 0 && jsEnd < lines.length && lines[jsEnd].indexOf('</script>') < 0) jsEnd++;
  if (PLANTS[plant]) {
    const [re, to] = PLANTS[plant];
    if (!re.test(html)) {
      out.error = 'the plant ' + plant + ' did not apply';
      fs.writeFileSync(outFile, JSON.stringify(out, null, 1));
      console.log(JSON.stringify(out));
      return;
    }
    target = target.replace(/\.html$/, '.planted.html');
    fs.writeFileSync(target, html.replace(re, to));
  }
  const { chromium } = require(path.join(path.resolve(pwDir), 'node_modules', 'playwright'));
  const browser = await chromium.launch();
  const blocked = [];
  try {
    const context = await browser.newContext({ viewport: { width: 1600, height: 1000 }, timezoneId: 'UTC', locale: 'en-US',
      colorScheme: 'light' });
    await context.route('**/*', (r) => {
      const u = r.request().url();
      if (u.startsWith('file:') || u.startsWith('data:')) return r.continue();
      blocked.push(u.slice(0, 120));
      return r.abort();
    });
    await context.addInitScript(init);
    const page = await context.newPage();
    const consoleErrors = [];
    const pageErrors = [];
    page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text().slice(0, 300)); });
    page.on('pageerror', (e) => pageErrors.push(String(e && e.message || e).slice(0, 300)));
    page.on('dialog', (d) => { pageErrors.push('dialog: ' + d.message().slice(0, 100)); d.dismiss().catch(() => {}); });
    const t0 = Date.now();
    await page.goto('file:///' + target.replace(/\\/g, '/'), { waitUntil: 'load', timeout: 120000 });
    await page.waitForFunction(() => window.globalChartData || document.querySelector('[data-wir-payload-error]'),
      null, { timeout: 60000, polling: 100 }).catch(() => {});
    await page.waitForTimeout(800);
    out.loadSeconds = (Date.now() - t0) / 1000;
    Object.assign(out, await interact(page));
    const S = await page.evaluate(() => {
      const s = window.__ws1;
      return { marks: s.marks, writes: s.writes, lines: s.lines, raw: s.raw, made: s.made, shown: s.shown, thymeleaf: !!s.thymeleaf };
    });
    const where = (h) => {
      if (h == null) return 'unknown';
      if (jsOffset != null && h - jsOffset >= 1 && h <= jsEnd) return String(h - jsOffset);
      return (lines[h - 1] || '').length > 100000 ? 'echarts.min.js' : 'template line ' + h;
    };
    out.marks = S.marks;
    out.made = S.made;
    out.rawWrites = S.raw.map((w) => ({ via: w.via, id: w.id, line: where(w.htmlLine) }));
    out.writes = S.writes;
    out.writeLines = Object.keys(S.lines).map((h) => ({ line: where(Number(h)), count: S.lines[h] }));
    out.shown = S.shown;
    out.thymeleaf = S.thymeleaf;
    out.blocked = blocked;
    out.consoleErrors = consoleErrors;
    out.pageErrors = pageErrors;
  } finally {
    await browser.close();
    if (target !== path.resolve(report)) fs.rmSync(target, { force: true });
  }
  fs.writeFileSync(outFile, JSON.stringify(out, null, 1));
  console.log(JSON.stringify({ report: out.report, plant: out.plant, loadSeconds: out.loadSeconds, interactions: out.interactions,
    marks: (out.marks || []).length, made: (out.made || []).length, rawWrites: (out.rawWrites || []).length, writes: out.writes,
    pageErrors: (out.pageErrors || []).length, blocked: blocked.length }));
})().catch((e) => { console.error(e && e.stack || e); process.exit(1); });
