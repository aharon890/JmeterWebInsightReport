// Many and odd (M-WIR-ROBUSTNESS-02, run-error-tests.sh N21-N25): what a reader is shown, read from a report
// opened over file:// in Playwright's Chromium (Light theme, UTC), as many-and-odd.py check compares it with the
// generator's list. Reading only: it judges nothing.
//
//   node many-and-odd-page.js <playwright dir> <report.html> <page.json>
//
// It writes: the console's and the page's errors; window.__wirPwned (the markup-like names and messages set it
// if any of them ever runs) and the elements a name or message would make if written as HTML; every Samplers
// row (its data-sampler, the name cell's text and title, its verdict badge) and every sampler chip of the
// filter bar (text, title, ticked); the legend text each name is drawn with (the Timeline's response-time
// chart's own formatter); the Errors tab's tables, notes and captions; each body case's stored record and the
// panel a click opens (as UTF-16 code units, so a broken character survives the trip); and each rule row of
// the Asserts tab with its expanded match list.
'use strict';
const path = require('path');
const fs = require('fs');

function units(s) {
  // run inside the page too (toString'd): a string as hex UTF-16 code units
  if (s === null || s === undefined) return null;
  const out = [];
  for (let i = 0; i < s.length; i++) out.push(s.charCodeAt(i).toString(16).padStart(4, '0'));
  return out.join('');
}

(async () => {
  const [pwDir, report, outFile] = process.argv.slice(2);
  const { chromium } = require(path.join(path.resolve(pwDir), 'node_modules', 'playwright'));
  const url = 'file:///' + path.resolve(report).replace(/\\/g, '/');
  const browser = await chromium.launch();
  const context = await browser.newContext({ viewport: { width: 1600, height: 1000 }, timezoneId: 'UTC', locale: 'en-US' });
  await context.addInitScript(() => { try { localStorage.setItem('wir_darkMode', 'false'); } catch (e) { /* file:// */ } });
  const page = await context.newPage();
  const consoleErrors = [];
  const pageErrors = [];
  page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text().slice(0, 300)); });
  page.on('pageerror', (e) => pageErrors.push(String(e && e.message || e).slice(0, 300)));
  page.on('dialog', (d) => { pageErrors.push('dialog: ' + d.message().slice(0, 100)); d.dismiss().catch(() => {}); });
  const t0 = Date.now();
  await page.goto(url, { waitUntil: 'load', timeout: 180000 });
  await page.waitForFunction(() => window.globalChartData && document.querySelectorAll('#samplerFilterList label').length > 0,
    null, { timeout: 180000, polling: 100 });
  const loadSeconds = (Date.now() - t0) / 1000;
  await page.evaluate(`window.__units = ${units.toString()}`);

  const out = { report: path.basename(report), loadSeconds };

  out.samplers = await page.evaluate(() => {
    const rows = Array.from(document.querySelectorAll('#samplerTable tbody tr[data-sampler]'));
    return rows.map((tr) => {
      const name = tr.querySelector('.sampler-name-text');
      const badge = tr.querySelector('.assert-badge-mini');
      return { dataSampler: tr.getAttribute('data-sampler'), text: name ? name.textContent : null,
        title: name ? name.getAttribute('title') : null, badge: badge ? badge.textContent.trim() : null };
    });
  });
  out.chips = await page.evaluate(() => Array.from(document.querySelectorAll('#samplerFilterList label')).map((l) => {
    const n = l.querySelector('.sampler-name');
    const cb = l.querySelector('input[type=checkbox]');
    return { text: n ? n.textContent : l.textContent.trim(), title: n ? n.getAttribute('title') : null,
      value: cb ? cb.value : null, checked: cb ? cb.checked : null };
  }));
  out.legend = await page.evaluate(() => {
    // The Timeline's response-time chart, drawn: its legend's own formatter over each series name
    if (typeof switchTab === 'function') switchTab('timeline');
    const doms = Array.from(document.querySelectorAll('#tab-timeline .chart-container'));
    for (const dom of doms) {
      const inst = window.echarts && echarts.getInstanceByDom(dom);
      if (!inst) continue;
      const opt = inst.getOption();
      const lg = opt && opt.legend && opt.legend[0];
      if (!lg || typeof lg.formatter !== 'function' || !Array.isArray(lg.data) || lg.data.length < 100) continue;
      return { chart: dom.id, entries: lg.data.map((d) => {
        const name = typeof d === 'string' ? d : d.name;
        return { name, shownUnits: window.__units(lg.formatter(name)) };
      }) };
    }
    return null;
  });

  out.errors = await page.evaluate(async () => {
    if (typeof switchTab === 'function') switchTab('errors');
    await new Promise((r) => setTimeout(r, 1500));
    const summary = Array.from(document.querySelectorAll('#errorSummaryTable tbody tr[data-sampler]')).map((tr) => ({
      sampler: tr.getAttribute('data-sampler'), count: tr.cells[4] ? tr.cells[4].textContent.trim() : null,
      typeText: tr.cells[2] ? tr.cells[2].textContent : null }));
    const details = Array.from(document.querySelectorAll('#errorDetailsTable tbody tr.error-row-main')).map((tr) => ({
      idx: Number(tr.getAttribute('data-error-idx')), sampler: tr.getAttribute('data-sampler'),
      time: Number(tr.getAttribute('data-time')), message: tr.cells[4] ? tr.cells[4].textContent : null }));
    const notes = Array.from(document.querySelectorAll('#tab-errors .truncation-note')).map((n) => ({
      cls: n.className, text: n.textContent.trim() }));
    const d = window.globalChartData || {};
    return { summary, details, notes, recordsKept: (d.errorRecords || []).length,
      truncated: !!d.errorRecordsTruncated, requestErrorCount: d.requestErrorCount === undefined ? null : d.requestErrorCount };
  });

  out.bodies = await page.evaluate(async () => {
    const d = window.globalChartData || {};
    const recs = d.errorRecords || [];
    const res = [];
    for (let i = 0; i < recs.length; i++) {
      const r = recs[i];
      const who = r.sampler || r.samplerName || '';
      if (who.indexOf('body ') !== 0) continue;
      const row = document.querySelector('#errorDetailsTable tbody tr.error-row-main[data-error-idx="' + i + '"]');
      let panel = null;
      if (row) {
        row.click();
        await new Promise((r2) => setTimeout(r2, 50));
        const next = row.nextElementSibling;
        const pre = next && next.querySelector('pre.response-body-content');
        panel = { opened: !!(next && next.classList.contains('error-detail-row')),
          rawUnits: pre ? window.__units(pre.getAttribute('data-raw')) : null,
          truncatedMarker: !!(next && next.querySelector('.body-truncated')),
          textLength: pre ? pre.textContent.length : null,
          notAvailable: !!(next && /Response body not available/.test(next.textContent)) };
        row.click();
      }
      const body = r.body || r.responseBody || null;
      res.push({ sampler: who, storedUnits: window.__units(body), panel });
    }
    return res;
  });

  out.asserts = await page.evaluate(async () => {
    if (typeof switchTab === 'function') switchTab('asserts');
    await new Promise((r) => setTimeout(r, 800));
    const d = window.globalChartData || {};
    const wait = (ms) => new Promise((r) => setTimeout(r, ms));
    const rows = [];
    for (const tr of Array.from(document.querySelectorAll('#assertsTableWrap tr[data-rule-key]'))) {
      const btn = tr.querySelector('.wir-matches-btn');
      const entry = { key: tr.getAttribute('data-rule-key'), text: tr.textContent.replace(/\s+/g, ' ').trim().slice(0, 200),
        matchesCell: btn ? btn.textContent.replace(/[\u25b2\u25bc\u25b4\u25be]/g, '').trim() : null };
      if (btn) {
        btn.click();
        await wait(300);
        const again = document.querySelector('#assertsTableWrap tr[data-rule-key="' + entry.key + '"]');
        let n = 0; let more = null; let el = again && again.nextElementSibling;
        while (el && !el.hasAttribute('data-rule-key')) {
          if (el.querySelector('code.wir-target')) n++;
          if (/and \d+ more/.test(el.textContent)) more = el.textContent.replace(/\s+/g, ' ').trim();
          el = el.nextElementSibling;
        }
        entry.expandedRows = n;
        entry.moreText = more;
        const b2 = again && again.querySelector('.wir-matches-btn');
        if (b2) { b2.click(); await wait(200); }
      }
      rows.push(entry);
    }
    // An edit that changes no verdict: the last rule disabled, then enabled again. The page judges again
    // uncapped after an edit, so every badge must read as it did on load, before, between and after
    const badges = () => Array.from(document.querySelectorAll('#samplerTable tbody tr[data-sampler]')).map((tr) => {
      const b = tr.querySelector('.assert-badge-mini');
      return b ? b.textContent.trim() : null;
    });
    const edit = { disabled: null, enabled: null };
    const last = Array.from(document.querySelectorAll('#assertsTableWrap tr[data-rule-key]')).pop();
    const key = last && last.getAttribute('data-rule-key');
    const toggle = () => {
      const t = document.querySelector('#assertsTableWrap tr[data-rule-key="' + key + '"] .wir-toggle-btn');
      if (t) t.click();
      return !!t;
    };
    if (key && toggle()) {
      await wait(800);
      edit.disabled = badges();
      if (toggle()) { await wait(800); edit.enabled = badges(); }
    }
    const payload = (d.assertions || []).map((a) => ({ id: a.id,
      matched: a.matched, results: (a.results || []).length, resultsCapped: !!a.resultsCapped,
      statuses: (a.results || []).reduce((n, m) => { n[m.status] = (n[m.status] || 0) + 1; return n; }, {}) }));
    return { rows, payload, edit };
  });

  out.injected = await page.evaluate(() => {
    const sel = 'img[src="x"], svg[onload], iframe[src="about:blank"], input[autofocus][onfocus], details[ontoggle], math, a[href^="javascript:"], [onerror], [onfocus], [ontoggle]';
    const made = Array.from(document.querySelectorAll(sel)).map((e) => e.tagName.toLowerCase());
    const bold = Array.from(document.querySelectorAll('b, i')).filter((e) => /^(bold|out|ok)$/.test(e.textContent.trim())).length;
    return { made, boldOrItalicFromText: bold, pwned: window.__wirPwned === undefined ? null : String(window.__wirPwned),
      bodyHidden: getComputedStyle(document.body).display === 'none' };
  });
  out.consoleErrors = consoleErrors;
  out.pageErrors = pageErrors;
  fs.writeFileSync(outFile, JSON.stringify(out, null, 1));
  await browser.close();
  console.log(JSON.stringify({ report: out.report, loadSeconds, samplers: out.samplers.length, chips: out.chips.length,
    consoleErrors: consoleErrors.length, pageErrors: pageErrors.length }));
})().catch((e) => { console.error(e && e.stack || e); process.exit(1); });
