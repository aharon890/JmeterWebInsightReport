import { test, expect, type Page } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';
import { expectNoJsErrors, loadClean, switchTab } from './helpers';

/**
 * Spec 005, iteration 1b: each tab saves its own file. E26/two-files/ is E26's inputs with the annotations split in two
 * (split-annotations.js): e26-client.json, without serverMetrics, given as webinsight.report.annotations, and
 * e26-server-asserts.json, a _comment of its own and the block, as webinsight.report.serverasserts. On that page the
 * Asserts tab, its draft banner, Copy file and the Notes tab's Save write the client file, and the Server tab's
 * Download the server file; each tab's pill counts its own file. Owner, 2026-12-08: fixed names, report-annotations.json
 * and server-asserts.json, and the message after a save names the run's file to replace.
 *
 * A one-file page is today's, byte for byte: E26 itself, and every other save spec, pin that.
 */

const RESULTS = path.resolve(__dirname, '..', '..', '..', 'test-results');
const TWO_FILES = path.join(RESULTS, 'E26', 'two-files', 'E26-two-files.html');

async function openTwoFiles(page: Page) {
  const url = 'file://' + TWO_FILES;
  await page.goto(url, { waitUntil: 'networkidle' });
  await page.evaluate(() => Object.keys(localStorage).filter(k => k.startsWith('wir_'))
    .forEach(k => localStorage.removeItem(k)));
  await page.goto(url, { waitUntil: 'networkidle' });
}

async function downloadFrom(page: Page, selector: string): Promise<{ name: string; doc: any; text: string }> {
  await page.evaluate(() => { document.getElementById('wir-toast')?.remove(); });
  const [download] = await Promise.all([page.waitForEvent('download'), page.click(selector)]);
  const text = fs.readFileSync((await download.path())!, 'utf-8');
  return { name: download.suggestedFilename(), doc: JSON.parse(text), text };
}

/** The document the page holds, both files' worth: what text() has always been. */
async function whole(page: Page): Promise<any> {
  return page.evaluate(() => JSON.parse((window as any).WIR.document.text()));
}

async function parkCpuHeadroom(page: Page) {
  await page.evaluate(() => {
    const W = (window as any).WIR.serverKpis;
    W.toggleEnabled(W._keyOf('cpu-headroom'));
  });
}

test.describe('Each tab saves its own file (spec 005, 1b) [E26/two-files]', () => {
  test.beforeEach(async ({ page }) => {
    await openTwoFiles(page);
  });

  test('[R] the page knows the two files the run read, by their bare names', async ({ page }) => {
    const files = await page.evaluate(() => (window as any).chartData.assertsFiles);
    expect(files.annotationsFile).toBe('e26-client.json');
    expect(files.serverAssertsFile).toBe('e26-server-asserts.json');
    expect(Object.keys(files.serverFileKeys)).toEqual(['_comment']);
    expect(files.serverSaveRefusal).toBeNull();
    expect(files.annotationsSaveRefusal).toBeNull();
  });

  test('[R] the Asserts tab\'s Download writes the client file: every block but serverMetrics', async ({ page }) => {
    await expectNoJsErrors(page, async () => {
      await switchTab(page, 'asserts');
      await expect(page.locator('#saveAssertsBtn')).toHaveText('Download report-annotations.json');
      const saved = await downloadFrom(page, '#saveAssertsBtn');
      const all = await whole(page);

      expect(saved.name).toBe('report-annotations.json');
      expect(saved.doc).not.toHaveProperty('serverMetrics');
      expect(saved.doc.assertions.length, 'precondition: E26 declares client rules').toBeGreaterThan(0);
      const { serverMetrics, ...client } = all;
      expect(saved.doc).toEqual(client);
      await expect(page.locator('#wir-toast')).toContainText(
        'save it over e26-client.json, the annotations file this run read');
      await expect(page.locator('#wir-toast')).toContainText('The server asserts are saved from the Server tab.');
    });
  });

  test('[R] the Server tab\'s Download writes the server asserts file: its own keys, then the block', async ({ page }) => {
    await expectNoJsErrors(page, async () => {
      await switchTab(page, 'server');
      await expect(page.locator('#serverSaveBtn')).toHaveText('Download server-asserts.json');
      const saved = await downloadFrom(page, '#serverSaveBtn');
      const all = await whole(page);

      expect(saved.name).toBe('server-asserts.json');
      expect(Object.keys(saved.doc)).toEqual(['$schema', '_comment', 'serverMetrics']);
      expect(saved.doc._comment).toBe('The server asserts of e26-server.json, in a file of their own.');
      expect(saved.doc.serverMetrics).toEqual(all.serverMetrics);
      await expect(page.locator('#wir-toast')).toHaveText('Downloaded server-asserts.json, the server asserts — '
        + 'save it over e26-server-asserts.json, the server asserts file this run read, or pass '
        + '-Jwebinsight.report.serverasserts=<path>');
    });
  });

  test('[R] each tab\'s pill counts its own file, and each edit lands in its own file only', async ({ page }) => {
    await expectNoJsErrors(page, async () => {
      await switchTab(page, 'server');
      await expect(page.locator('#serverUnsavedPill')).toHaveCount(0);
      await parkCpuHeadroom(page);
      await expect(page.locator('#serverUnsavedPill')).toHaveText('1 unsaved change');

      // A server edit is not the client file's: no pill, and the banner points at the Server tab's file.
      await switchTab(page, 'asserts');
      await expect(page.locator('#assertsUnsavedPill')).toHaveCount(0);
      await expect(page.locator('#assertsServerDrafts')).toHaveText(
        'server asserts: 1 changed — saved from the Server tab, in server-asserts.json');
      await expect(page.locator('#applyDraftsBtn'), 'nothing in the client file to apply').toHaveCount(0);

      // A client edit: the notes.
      await switchTab(page, 'notes');
      await page.fill('#notesTextarea', 'Two files, one note.');
      await switchTab(page, 'asserts');
      await expect(page.locator('#assertsUnsavedPill')).toHaveText('1 unsaved change');
      await expect(page.locator('#applyDraftsBtn')).toHaveCount(1);
      await switchTab(page, 'server');
      await expect(page.locator('#serverUnsavedPill'), 'the note is not the server file\'s')
        .toHaveText('1 unsaved change');

      const server = await downloadFrom(page, '#serverSaveBtn');
      const parked = server.doc.serverMetrics.asserts.find((a: any) => a.id === 'cpu-headroom');
      expect(parked.enabled).toBe(false);
      expect(server.doc).not.toHaveProperty('testNotes');

      await switchTab(page, 'asserts');
      const client = await downloadFrom(page, '#applyDraftsBtn');
      expect(client.name).toBe('report-annotations.json');
      expect(client.doc.testNotes).toBe('Two files, one note.');
      expect(client.doc).not.toHaveProperty('serverMetrics');
    });
  });

  test('[R] the Notes tab\'s Save Annotations writes the client file', async ({ page }) => {
    await expectNoJsErrors(page, async () => {
      await switchTab(page, 'notes');
      const saved = await downloadFrom(page, '#saveAnnotationsBtn');
      expect(saved.name).toBe('report-annotations.json');
      expect(saved.doc).not.toHaveProperty('serverMetrics');
      expect(saved.doc.assertions.length).toBeGreaterThan(0);
    });
  });

  test('[R] Copy file copies the client file, the Asserts tab\'s Download byte for byte', async ({ page }) => {
    await expectNoJsErrors(page, async () => {
      await switchTab(page, 'asserts');
      await page.evaluate(() => {
        const w = window as any;
        w.__copied = [];
        Object.defineProperty(navigator, 'clipboard', {
          configurable: true,
          value: { writeText: (t: string) => { w.__copied.push(t); return Promise.resolve(); } },
        });
      });
      await page.evaluate(() => { document.getElementById('wir-toast')?.remove(); });
      await page.click('#copyAssertsFileBtn');
      await expect(page.locator('#wir-toast')).toHaveText('Client file copied to the clipboard');
      const copied: string[] = await page.evaluate(() => (window as any).__copied);
      expect(copied).toHaveLength(1);
      const saved = await downloadFrom(page, '#saveAssertsBtn');
      expect(copied[0]).toBe(saved.text);
    });
  });

  test('[R] Open file takes the client part only: the server asserts stay the server file\'s', async ({ page }) => {
    await expectNoJsErrors(page, async () => {
      await switchTab(page, 'asserts');
      const before = await whole(page);
      const opened = { ...before, testNotes: 'from the opened file',
        serverMetrics: { components: { other: { type: 'custom' } }, asserts: [] } };
      await page.evaluate(() => { document.getElementById('wir-toast')?.remove(); });
      await page.setInputFiles('#assertsFileInput', {
        name: 'combined.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(opened, null, 2)),
      });
      await expect(page.locator('#wir-toast')).toContainText('Loaded combined.json');
      await expect(page.locator('#wir-toast')).toContainText('Its serverMetrics block was not taken: on this run '
        + 'the server asserts come from e26-server-asserts.json, edited and saved on the Server tab.');

      const after = await whole(page);
      expect(after.testNotes).toBe('from the opened file');
      expect(after.serverMetrics, 'the server asserts are the server file\'s, not the opened file\'s')
        .toEqual(before.serverMetrics);
      await switchTab(page, 'server');
      await expect(page.locator('#serverUnsavedPill'), 'opening a client file changed nothing in the server file')
        .toHaveCount(0);
    });
  });

  test('[R] Open file with unsaved client changes asks first, counting the client file\'s only', async ({ page }) => {
    await expectNoJsErrors(page, async () => {
      await parkCpuHeadroom(page);
      await switchTab(page, 'notes');
      await page.fill('#notesTextarea', 'unsaved note');
      await switchTab(page, 'asserts');
      const before = await whole(page);
      await page.setInputFiles('#assertsFileInput', {
        name: 'other.json', mimeType: 'application/json',
        buffer: Buffer.from(JSON.stringify({ ...before, testNotes: 'other' }, null, 2)),
      });
      await expect(page.locator('#assertsFileConflict')).toContainText(
        'Opening other.json would replace 1 unsaved change you have not downloaded.');
    });
  });

  test('[R] Edit document… is one editor over both files, and says so', async ({ page }) => {
    await switchTab(page, 'asserts');
    await page.click('#editDocumentBtn');
    await expect(page.locator('#documentEditor .wir-slideover-head strong'))
      .toHaveText('Edit document — report-annotations.json + server-asserts.json');
  });

  test('[R] a Download the run refused says why and writes nothing', async ({ page }) => {
    await expectNoJsErrors(page, async () => {
      let downloads = 0;
      page.on('download', () => { downloads++; });
      await page.evaluate(() => {
        (window as any).globalChartData.assertsFiles.serverSaveRefusal = 'This run could not read the server asserts '
          + 'file e26-server-asserts.json.';
      });
      await switchTab(page, 'server');
      await page.evaluate(() => { document.getElementById('wir-toast')?.remove(); });
      await page.click('#serverSaveBtn');
      await expect(page.locator('#wir-toast')).toHaveText('Download of server-asserts.json is off on this page. '
        + 'This run could not read the server asserts file e26-server-asserts.json.');
      // The client file's Download is not refused.
      await switchTab(page, 'asserts');
      const saved = await downloadFrom(page, '#saveAssertsBtn');
      expect(saved.name).toBe('report-annotations.json');
      expect(downloads, 'only the client file was written').toBe(1);
    });
  });
});

test.describe('A one-file page saves as before (spec 005, 1b) [E26]', () => {
  test('[R] E26, one file, is told nothing about two files, and both tabs write the one combined file',
      async ({ page }) => {
    await loadClean(page, 'E26');
    expect(await page.evaluate(() => (window as any).chartData.assertsFiles)).toBeUndefined();
    await switchTab(page, 'server');
    const server = await downloadFrom(page, '#serverSaveBtn');
    await switchTab(page, 'asserts');
    const client = await downloadFrom(page, '#saveAssertsBtn');
    expect(server.name).toBe('report-annotations.json');
    expect(client.name).toBe('report-annotations.json');
    expect(server.text, 'one file: the same text from either tab').toBe(client.text);
    expect(client.doc).toHaveProperty('serverMetrics');
  });
});
