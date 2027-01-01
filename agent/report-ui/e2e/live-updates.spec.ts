import { test, expect, type Page } from '@playwright/test';
import { isRegenerated, micronautModule, reportFor, reportUrl } from './fixtures';

const reports = [
  { name: 'Spring', path: reportFor('integration-tests-spring'), module: 'integration-tests-spring' },
  { name: 'Micronaut', path: reportFor(micronautModule), module: micronautModule }
].filter(report => isRegenerated(report.module));

const openReport = async (page: Page, reportPath: string) => {
  await page.addInitScript(() => localStorage.clear());
  await page.goto(`file://${reportPath}`);
  await page.waitForSelector('#app');
  await page.waitForFunction(() => typeof window.REPORT_DATA !== 'string');
};

const expandAllFolders = async (page: Page) => {
  const chevrons = page.getByTestId('tree-chevron').filter({ hasText: '▸' });
  while (await chevrons.count() > 0) {
    await chevrons.first().click();
  }
};

const pickTarget = async (page: Page) => {
  const target = await page.evaluate(() => {
    const payload = window.REPORT_DATA;
    const normalized = Array.isArray(payload)
      ? { generatedAt: 0, files: payload }
      : payload;
    const files = normalized?.files || [];
    for (const file of files) {
      const lineCount = String(file.content || '').split(/\r?\n/).length;
      const entries = Object.entries(file.counts || {}).filter(
        ([line, v]) => Number(v) > 0 && Number(line) <= lineCount
      );
      if (!entries.length) continue;
      const [line, count] = entries[0];
      return {
        path: file.path,
        name: file.path.split('/').pop() || file.path,
        line: Number(line),
        count: Number(count)
      };
    }
    return null;
  });
  expect(target).not.toBeNull();
  return target as { path: string; name: string; line: number; count: number };
};

const snapshotWithMoreHits = (page: Page, target: { path: string; line: number }, increment: number) =>
  page.evaluate(
    ({ path, line, increment }) => {
      const payload = window.REPORT_DATA;
      const normalized = Array.isArray(payload)
        ? { generatedAt: 0, files: payload }
        : payload;
      const files = normalized?.files || [];
      const updated = files.map((file) => {
        if (file.path !== path) return { ...file, content: null };
        const counts = { ...file.counts };
        const key = String(line);
        counts[key] = (counts[key] || 0) + increment;
        return { ...file, content: null, counts };
      });
      return { generatedAt: Date.now() + 10_000, files: updated };
    },
    { path: target.path, line: target.line, increment }
  );

const bumpCount = async (page: Page, target: { path: string; line: number }, increment: number) => {
  const snapshot = await snapshotWithMoreHits(page, target, increment);
  await page.evaluate(payload => window.loadExecutionData?.(payload), snapshot);
};

for (const report of reports) {
  test.describe(`${report.name} live updates`, () => {
    test('diff mode shows delta after live update', async ({ page }) => {
      await openReport(page, report.path);
      await expandAllFolders(page);

      const target = await pickTarget(page);
      const fileEntry = page.getByTestId('tree-file').filter({ hasText: target.name }).first();
      await fileEntry.click();

      await page.getByTestId('diff-mode-toggle').click();
      await expect(page.locator('[data-testid="diff-mode-group"].active')).toBeVisible();

      await bumpCount(page, target, 777);

      const gutterCount = page.getByTestId('gutter-count').filter({ hasText: '777' }).first();
      await expect(gutterCount).toBeVisible();
    });

    for (const mode of ['absolute', 'diff']) {
      test(`file highlight survives an unchanged snapshot and then fades in ${mode} mode`, { tag: '@fastLoop' }, async ({ page }) => {
        const clockStart = Date.now();
        await page.clock.install({ time: clockStart });
        await page.clock.pauseAt(clockStart + 60_000);
        let response: Awaited<ReturnType<typeof snapshotWithMoreHits>> | undefined;
        await page.route('**/execution-report.js*', route => response ? route.fulfill({
          contentType: 'application/javascript',
          body: `window.loadExecutionData(${JSON.stringify(response)});`
        }) : route.abort());
        await openReport(page, report.path);
        await expandAllFolders(page);

        const target = await pickTarget(page);
        const fileEntry = page.getByTestId('tree-file').filter({ hasText: target.name }).first();
        const count = fileEntry.getByTestId('node-count');
        const before = await count.innerText();
        if (mode === 'diff') {
          await page.getByTestId('diff-mode-toggle').click();
          await expect(fileEntry).toHaveCount(0);
        }

        const snapshot = await snapshotWithMoreHits(page, target, 123_456);
        response = { ...snapshot, generatedAt: snapshot.generatedAt + 1 };

        // Deliver the change halfway to the next poll so the unchanged reply arrives during the highlight.
        await page.clock.runFor(1000);
        await page.evaluate(payload => window.loadExecutionData?.(payload), snapshot);
        if (mode === 'diff') {
          await expect(count).toHaveText('123.5k');
        } else {
          await expect(count).not.toHaveText(before);
        }
        await expect(fileEntry).toHaveClass(/\bflash\b/);
        const updated = await count.innerText();

        const status = page.getByTestId('status-live');
        await expect(status).toHaveAttribute('title', '1 live update(s) received');
        await page.clock.runFor(1500);
        await expect(status).toHaveAttribute('title', '2 live update(s) received');
        await expect(count).toHaveText(updated);
        await expect(fileEntry).toHaveClass(/\bflash\b/);
        await page.clock.runFor(500);
        await expect(fileEntry).not.toHaveClass(/\bflash\b/);
      });
    }

    test('live status starts offline for a finished build and returns to live on a real push', async ({ page }) => {
      await page.route('**/execution-report.js*', (route) => route.abort());
      await openReport(page, report.path);

      // A build artifact's report is snapshotState FINAL from the moment it loads, so it never
      // needs to time out into "Stale" - it starts "Offline" immediately.
      const liveStatus = page.getByTestId('live-status');
      await expect(liveStatus).toContainText('Offline', { timeout: 10000 });
      await expect(liveStatus).toHaveAttribute('title', 'Offline', { timeout: 10000 });

      await page.evaluate(() => {
        const payload = window.REPORT_DATA;
        const normalized = Array.isArray(payload)
          ? { generatedAt: 0, files: payload }
          : payload;
        const files = normalized?.files || [];
        const generatedAt = Date.now();
        window.loadExecutionData?.({ generatedAt, files }, generatedAt);
      });

      await expect(liveStatus).toContainText('Live', { timeout: 4000 });
      const title = await liveStatus.getAttribute('title');
      expect(title === null || title === '').toBe(true);
    });

    test('successful polls keep the report live when the snapshot is unchanged', async ({ page }) => {
      await page.route('**/execution-report.js*', (route) =>
        route.fulfill({
          contentType: 'application/javascript',
          body: 'window.loadExecutionData && window.loadExecutionData({generatedAt:1,files:[]});'
        })
      );
      await openReport(page, report.path);

      const liveStatus = page.getByTestId('live-status');
      await page.waitForTimeout(7000);
      await expect(liveStatus).toContainText('Live');
      await expect(liveStatus).not.toHaveAttribute('title', 'Stale');
    });

    // A build artifact with no agent behind it any more (the common case: an exported report
    // opened after the JVM that produced it exited) must never claim Live, and never flicker -
    // two writers disagreeing every couple of seconds reads as the dot blinking, which is as
    // wrong as a steady false "Live".
    test('a finished build\'s report never claims live and never flickers', { tag: '@fastLoop' }, async ({ page }) => {
      await openReport(page, report.path);

      const liveStatus = page.getByTestId('live-status');
      const samples: string[] = [];
      for (let i = 0; i < 12; i++) {
        samples.push((await liveStatus.textContent()) || '');
        await page.waitForTimeout(500);
      }

      expect(samples.every((text) => text.includes('Offline'))).toBe(true);
      expect(new Set(samples).size).toBe(1);
    });
  });
}

test('sequenced SSE deltas apply once and duplicate sequences are ignored', async ({ page }) => {
  await page.addInitScript(() => {
    class FakeEventSource {
      onopen: (() => void) | null = null;
      onmessage: ((event: MessageEvent) => void) | null = null;
      onerror: (() => void) | null = null;
      constructor() {
        (window as any).__eventSource = this;
        setTimeout(() => this.onopen?.(), 0);
      }
      close() {}
    }
    (window as any).EventSource = FakeEventSource;
  });
  await page.goto(
    reportUrl(`/${micronautModule}/target/site/jvm-hotpath/execution-report.html`)
  );
  await page.waitForSelector('#app');
  await page.waitForFunction(() => typeof window.REPORT_DATA !== 'string');
  await page.waitForFunction(() => typeof (window as any).__eventSource?.onmessage === 'function');
  await expandAllFolders(page);
  const target = await pickTarget(page);
  await page.getByTestId('tree-file').filter({ hasText: target.name }).first().click();

  const identity = await page.evaluate(({ path, line }) => {
    const report = window.REPORT_DATA as any;
    const file = report.files.find((candidate: any) => candidate.path === path);
    window.loadExecutionData?.({
      ...report,
      generatedAt: Date.now() + 1000,
      measurements: {
        schemaVersion: 2, runId: 'sse-test'
      },
      // A snapshot states the sequence it already contains. Without it a viewer cannot tell an
      // increment it has absorbed from one it has not, so deltas are refused rather than guessed.
      deltaWatermarks: { 'sse-test': 0 }
    });
    return { project: file.project || 'unknown', current: Number(file.counts[String(line)]) || 0 };
  }, target);

  const emit = async (sequence: number) => page.evaluate(({ target, identity, sequence }) => {
    const delta = {
      kind: 'delta', schemaVersion: 2, runId: 'sse-test', sequence,
      generatedAt: Date.now() + 2000 + sequence, reset: false,
      files: [{ path: target.path, project: identity.project, counts: { [String(target.line)]: 9 } }]
    };
    (window as any).__eventSource.onmessage?.({ data: JSON.stringify(delta) });
  }, { target, identity, sequence });

  await emit(1);
  await expect(page.getByTestId('gutter-count').filter({ hasText: String(identity.current + 9) }).first()).toBeVisible();
  await emit(1);
  await expect(page.getByTestId('gutter-count').filter({ hasText: String(identity.current + 18) })).toHaveCount(0);

  // A run the snapshot never vouched for is not applied blind: its increments would double any
  // the snapshot already contains.
  await page.evaluate(({ target, identity }) => {
    const delta = {
      kind: 'delta', schemaVersion: 2, runId: 'other-fork', sequence: 1,
      generatedAt: Date.now() + 5000, reset: false,
      files: [{ path: target.path, project: identity.project, counts: { [String(target.line)]: 9 } }]
    };
    (window as any).__eventSource.onmessage?.({ data: JSON.stringify(delta) });
  }, { target, identity });
  await expect(page.getByTestId('gutter-count').filter({ hasText: String(identity.current + 18) })).toHaveCount(0);
});
