// SC-006 and the cost check (W29): how long a report's Summary tab takes to draw, opened over file:// in
// Playwright's Chromium. Called by measure-run-data.sh and run-cost-tests.sh:
//   node measure-summary-draw.js <playwright dir> <report.html> [runs] [timeout seconds]
// Prints one JSON line: for each of the runs, from navigation to the first Summary chart holding a drawn canvas
// (firstChart) and to every Summary chart holding one (runs), each with its median. A page that draws nothing within
// the timeout (120 s by default) prints {"report", "error"} and exits 1: that is a measurement too.
'use strict';
const path = require('path');

(async () => {
  const [pwDir, report, runsArg, timeoutArg] = process.argv.slice(2);
  const { chromium } = require(path.join(path.resolve(pwDir), 'node_modules', 'playwright'));
  const runs = Number(runsArg || 3);
  const timeout = Number(timeoutArg || 120) * 1000;
  const url = 'file:///' + path.resolve(report).replace(/\\/g, '/');
  const browser = await chromium.launch();
  const times = [];
  const firsts = [];
  const visibleCharts = () => Array.from(document.querySelectorAll('#tab-summary .chart-container'))
    .filter((c) => c.offsetParent !== null);
  try {
    for (let i = 0; i < runs; i++) {
      const page = await browser.newPage({ viewport: { width: 1600, height: 1000 } });
      const t0 = Date.now();
      await page.goto(url, { waitUntil: 'commit', timeout });
      await page.waitForFunction(`(${visibleCharts})().some((c) => c.querySelector('canvas'))`, null,
        { timeout: Math.max(1, timeout - (Date.now() - t0)), polling: 50 });
      firsts.push((Date.now() - t0) / 1000);
      await page.waitForFunction(`(() => { const c = (${visibleCharts})(); return c.length > 0 && c.every((x) => x.querySelector('canvas')); })()`,
        null, { timeout: Math.max(1, timeout - (Date.now() - t0)), polling: 50 });
      times.push((Date.now() - t0) / 1000);
      await page.close();
    }
  } catch (e) {
    await browser.close();
    console.log(JSON.stringify({ report: path.basename(report), error: e.message.split('\n')[0], firstChart: firsts, runs: times }));
    process.exit(1);
  }
  await browser.close();
  const median = (xs) => xs.slice().sort((a, b) => a - b)[Math.floor(xs.length / 2)];
  console.log(JSON.stringify({
    report: path.basename(report),
    runs: times,
    median: median(times),
    firstChart: { runs: firsts, median: median(firsts) },
  }));
})().catch((e) => { console.error(e.message); process.exit(1); });
