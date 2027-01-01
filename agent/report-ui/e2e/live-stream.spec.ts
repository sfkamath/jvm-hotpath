import { test, expect } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { basename, dirname, join } from 'node:path';
import { gunzipSync } from 'node:zlib';
import { isRegenerated, micronautModule, reportFor } from './fixtures';

const reportPath = reportFor(micronautModule);

/** The fixture's embedded snapshot, and one executed line in it. */
const readFixture = () => {
  const html = readFileSync(reportPath, 'utf8');
  const embedded = html.match(/"(H4sI[A-Za-z0-9+/=]+)"/)![1];
  const payload = JSON.parse(gunzipSync(Buffer.from(embedded, 'base64')).toString());
  const [runId, watermark] = Object.entries(payload.deltaWatermarks)[0] as [string, number];
  const file = payload.files.find((f: any) => Object.values(f.counts || {}).some(Number));
  const [line, count] = Object.entries(file.counts).find(([, v]) => Number(v) > 0) as [string, number];
  const delta = (sequence: number) => ({
    kind: 'delta', schemaVersion: 2, runId, sequence, generatedAt: Date.now(),
    reset: false, files: [{ path: file.path, project: file.project, counts: { [line]: 1000 } }]
  });
  const hash = encodeURIComponent(`${file.project || 'unknown'}/${file.path}:${line}`);
  return { html, payload, runId, watermark, file, line, count: Number(count), delta, hash };
};

/**
 * Serves the report with an event stream that stays open, so the page keeps believing it is
 * connected. The sidecars answer 404 until `publish` supplies a snapshot.
 */
const serveReport = async (html: string, event: object) => {
  let snapshot: object | null = null;
  let refused = 0;
  let served = 0;
  const server = createServer((request, response) => {
    const name = basename(new URL(request.url!, 'http://localhost').pathname);
    if (name === 'stream') {
      response.writeHead(200, { 'Content-Type': 'text/event-stream' });
      response.write(`data: ${JSON.stringify(event)}\n\n`);
    } else if (name === basename(reportPath)) {
      response.writeHead(200, { 'Content-Type': 'text/html' }).end(html);
    } else if (name === 'report-app.js') {
      response.writeHead(200, { 'Content-Type': 'text/javascript' })
        .end(readFileSync(join(dirname(reportPath), name)));
    } else if (snapshot && name.endsWith('.json')) {
      served++;
      response.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(snapshot));
    } else if (snapshot && name.endsWith('.js')) {
      served++;
      response.writeHead(200, { 'Content-Type': 'text/javascript' })
        .end(`window.loadExecutionData && window.loadExecutionData(${JSON.stringify(snapshot)});`);
    } else {
      if (name.endsWith('.json')) refused++;
      response.writeHead(404).end();
    }
  });
  await new Promise<void>(resolve => server.listen(0, '127.0.0.1', resolve));
  return {
    url: `http://127.0.0.1:${(server.address() as AddressInfo).port}/${basename(reportPath)}`,
    publish: (next: object) => { snapshot = next; },
    refused: () => refused,
    served: () => served,
    close: () => { server.closeAllConnections(); server.close(); }
  };
};

/** A later snapshot in which one line has `hits`, covering `runId` up to `sequence`. */
const snapshotAt = (payload: any, file: any, line: string, runId: string, sequence: number, hits: number) => ({
  ...payload,
  generatedAt: Date.now() + 10_000,
  deltaWatermarks: { ...payload.deltaWatermarks, [runId]: sequence },
  files: payload.files.map((f: any) => f.path === file.path && f.project === file.project
    ? { ...f, counts: { ...f.counts, [line]: hits } }
    : f)
});

test.describe('event stream', () => {
  test.skip(!isRegenerated(micronautModule), 'report not regenerated');

  test('a streamed delta applies on top of the embedded snapshot', { tag: '@fastLoop' }, async ({ page }) => {
    const { html, watermark, count, delta, hash } = readFixture();
    // No sidecar is ever published, so the count can only move if the delta itself applies.
    const server = await serveReport(html, delta(watermark + 1));
    try {
      await page.goto(`${server.url}#${hash}`);
      await expect(page.locator('body')).toContainText(String(count + 1000));
    } finally {
      server.close();
    }
  });

  test('a viewer that must resynchronise catches up once the snapshot appears', { tag: '@fastLoop' }, async ({ page }) => {
    const { html, payload, runId, watermark, file, line, count, delta, hash } = readFixture();
    // A gap: sequence watermark + 1 never arrived, and the snapshot covering it is not yet written.
    const server = await serveReport(html, delta(watermark + 2));
    try {
      await page.goto(`${server.url}#${hash}`);
      await expect.poll(server.refused).toBeGreaterThan(0);

      server.publish({
        ...payload,
        generatedAt: Date.now() + 10_000,
        deltaWatermarks: { [runId]: watermark + 2 },
        files: payload.files.map((f: any) => f.path === file.path && f.project === file.project
          ? { ...f, counts: { ...f.counts, [line]: count + 2000 } }
          : f)
      });

      await expect(page.locator('body')).toContainText(String(count + 2000), { timeout: 10_000 });
    } finally {
      server.close();
    }
  });

  // Each delta is next in sequence, so nothing but its own field keeps it from being applied.
  for (const [name, unsafe] of [['a reset', { reset: true }], ['an unknown schema', { schemaVersion: 3 }]] as const) {
    test(`${name} reloads the snapshot and its delta is not applied`, { tag: '@fastLoop' }, async ({ page }) => {
      const { html, payload, runId, file, line, count, watermark, delta, hash } = readFixture();
      const server = await serveReport(html, { ...delta(watermark + 1), ...unsafe });
      try {
        await page.goto(`${server.url}#${hash}`);
        await expect.poll(server.refused).toBeGreaterThan(0);
        await expect(page.getByTestId('gutter-count').first()).toBeVisible();
        await expect(page.locator('body')).not.toContainText(String(count + 1000));

        server.publish(snapshotAt(payload, file, line, runId, watermark + 1, count + 2000));
        await expect(page.locator('body')).toContainText(String(count + 2000), { timeout: 10_000 });
      } finally {
        server.close();
      }
    });
  }

  test('a connected viewer picks up changes the stream never announced', { tag: '@fastLoop' }, async ({ page }) => {
    const { html, payload, runId, file, line, count, watermark, delta, hash } = readFixture();
    const server = await serveReport(html, delta(watermark + 1));
    try {
      await page.goto(`${server.url}#${hash}`);
      // The streamed delta showing proves the stream is connected; the server never closes it.
      await expect(page.locator('body')).toContainText(String(count + 1000));

      // Sequence watermark + 2 was journalled, but the stream never delivers it.
      server.publish(snapshotAt(payload, file, line, runId, watermark + 2, count + 3000));

      await expect(page.locator('body')).toContainText(String(count + 3000), { timeout: 10_000 });
    } finally {
      server.close();
    }
  });

  test('a snapshot behind an applied delta does not roll counts back', { tag: '@fastLoop' }, async ({ page }) => {
    const { html, payload, runId, file, line, count, watermark, delta, hash } = readFixture();
    const server = await serveReport(html, delta(watermark + 1));
    try {
      await page.goto(`${server.url}#${hash}`);
      await expect(page.locator('body')).toContainText(String(count + 1000));

      // Stamped later than the delta, yet its watermark shows it does not include it.
      server.publish(snapshotAt(payload, file, line, runId, watermark, count));
      await expect.poll(server.served, { timeout: 10_000 }).toBeGreaterThan(1);

      await expect(page.locator('body')).toContainText(String(count + 1000));
    } finally {
      server.close();
    }
  });

  test('a snapshot missing a run the page holds is ignored', { tag: '@fastLoop' }, async ({ page }) => {
    const { html, payload, runId, file, line, count, watermark, delta, hash } = readFixture();
    const server = await serveReport(html, delta(watermark + 1));
    try {
      await page.goto(`${server.url}#${hash}`);
      await expect(page.locator('body')).toContainText(String(count + 1000));
      const twoRuns = snapshotAt(payload, file, line, runId, watermark + 1, count + 3000);
      server.publish({ ...twoRuns, deltaWatermarks: { ...twoRuns.deltaWatermarks, other: 3 } });
      await expect(page.locator('body')).toContainText(String(count + 3000), { timeout: 10_000 });

      // Ahead on one run and later in time, but without the other run's hits.
      server.publish(snapshotAt(payload, file, line, runId, watermark + 2, count + 500));
      const seen = server.served();
      await expect.poll(server.served, { timeout: 10_000 }).toBeGreaterThan(seen + 1);

      await expect(page.locator('body')).toContainText(String(count + 3000));
    } finally {
      server.close();
    }
  });

  test('a snapshot with later sequences applies whatever its timestamp', { tag: '@fastLoop' }, async ({ page }) => {
    const { html, payload, runId, file, line, count, watermark, delta, hash } = readFixture();
    const server = await serveReport(html, delta(watermark + 1));
    try {
      await page.goto(`${server.url}#${hash}`);
      await expect(page.locator('body')).toContainText(String(count + 1000));

      server.publish({ ...snapshotAt(payload, file, line, runId, watermark + 2, count + 3000), generatedAt: 1 });

      await expect(page.locator('body')).toContainText(String(count + 3000), { timeout: 10_000 });
    } finally {
      server.close();
    }
  });

  test('a new run replaces the report and keeps updating', { tag: '@fastLoop' }, async ({ page }) => {
    const { html, payload, runId, file, line, count, watermark, delta, hash } = readFixture();
    const server = await serveReport(html, delta(watermark + 1));
    try {
      await page.goto(`${server.url}#${hash}`);
      await expect(page.locator('body')).toContainText(String(count + 1000));
      const restarted = (sequence: number, hits: number) => ({
        ...snapshotAt(payload, file, line, runId, sequence, hits),
        deltaWatermarks: { restarted: sequence }
      });

      server.publish(restarted(1, count + 3000));
      await expect(page.locator('body')).toContainText(String(count + 3000), { timeout: 10_000 });
      server.publish(restarted(2, count + 4000));
      await expect(page.locator('body')).toContainText(String(count + 4000), { timeout: 10_000 });
    } finally {
      server.close();
    }
  });
});
