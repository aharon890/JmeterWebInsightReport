import { defineConfig } from '@playwright/test';

const isCI = !!process.env.CI;

// Screenshots and traces for every test, 275 at the time, produced a 397 MB report
// directory, which CI uploaded on every run, pass or fail — 461 MiB as stored, against
// the 500 MB of artifact storage a private repo gets on the Free plan. One green run
// very nearly filled the account's entire quota, and it was retained for 14 days.
//
// Failure-only capture costs nothing in debuggability, because a passing test's trace
// is never opened. Measured on a green 275-test run: 764 KB. Set WIR_FULL_TRACE=1 to
// get the old behaviour back while chasing something locally.
//
// Kept means saved, not recorded: 'retain-on-failure' records every test's trace and throws
// it away when the test passes. With DOM snapshots and the screencast, that is the report
// itself (about 3 MB, as a snapshot resource) and a frame film for every test, about 6 MB
// for a short test and 40 MB for an every-reader-same-page one. On the Windows PC
// (2026-12-22) Windows Defender scanned all of it, at 20-30 % of the machine, and opening a
// new page waited behind it for up to 50 s: 1 to 9 tests a regression ran out of their 30 s
// "while setting up page", never in the report's own steps. With the same tests and only
// the trace changed (173 tests, 12 workers): 67-85 s, a new page's p90 4-6 s, against
// 43 s and 0.2 s for this lean trace, which is also what no trace at all measured. It still
// saves, for each failure, every action with its time, the error, the console and network
// log and the source; the screenshot on failure stays, and WIR_FULL_TRACE=1 records the
// snapshots and the screencast again for one failure you are chasing.
const fullCapture = !!process.env.WIR_FULL_TRACE;

// The browser. Chromium unless WIR_BROWSER names another: every runner, gate and count uses Chromium,
// and Firefox and WebKit are run by hand or by the test system (M-WIR-COMPATIBILITY-01):
//   node node_modules/playwright-core/cli.js install firefox webkit
//   WIR_BROWSER=webkit node node_modules/@playwright/test/cli.js test
// Playwright's Firefox does not start on macOS 27 (2026-12-23, builds 1509 and 1522); there it runs in Playwright's own
// container, from the repository's folder:
//   docker run --rm --init --ipc=host -e WIR_BROWSER=firefox -v "$PWD":/wir -w /wir/test-plans/playwright \
//     mcr.microsoft.com/playwright:v1.58.2-noble node node_modules/@playwright/test/cli.js test
// WIR_BROWSER=chrome or msedge runs the Google Chrome or Microsoft Edge installed on this computer, without a window
// and with a new, empty profile (the Windows PC, 2026-12-25).
// A name it does not know is refused, so a misspelt one never passes as a green run of another browser.
const BROWSERS = ['chromium', 'firefox', 'webkit', 'chrome', 'msedge'] as const;
const browser = (process.env.WIR_BROWSER || 'chromium') as typeof BROWSERS[number];
if (!BROWSERS.includes(browser)) {
  throw new Error(`WIR_BROWSER=${process.env.WIR_BROWSER}: expected one of ${BROWSERS.join(', ')}`);
}

export default defineConfig({
  testDir: './tests',
  // Refuses to start when the pre-generated reports are missing or older than the
  // built plugin. Without it a forgotten regeneration produces a fully green run
  // against the previous build's output. See global-setup.ts.
  globalSetup: require.resolve('./global-setup'),
  timeout: 30000,
  expect: { timeout: 5000 },
  fullyParallel: true,        // Each test gets its own browser context (loadClean handles isolation)

  // A stray `test.only` narrows the run from the whole suite to 1 test and still exits green —
  // the same false-pass shape the fixture stamps exist to prevent, so CI refuses it.
  forbidOnly: isCI,

  // Locally, a flake should be seen. In CI a single flaky test costs a 22-minute rerun
  // of the whole regression workflow, nearly all of it regenerating fixtures that had
  // nothing to do with the flake. Playwright reports a test that only passed on retry
  // as "flaky", distinct from "passed", so retries surface flakiness rather than
  // burying it.
  retries: isCI ? 2 : 0,

  reporter: [
    ['list'],
    ['html', { open: 'never', outputFolder: '../../test-results/playwright-report' }],
    ['json', { outputFile: '../../test-results/playwright-results.json' }],
  ],
  use: {
    headless: true,
    screenshot: fullCapture ? 'on' : 'only-on-failure',
    trace: fullCapture ? 'on' : { mode: 'retain-on-failure', snapshots: false, screenshots: false },
    video: 'off',
  },
  projects: [
    { name: browser, use: browser === 'chrome' || browser === 'msedge' ? { browserName: 'chromium', channel: browser } : { browserName: browser } },
  ],
});
