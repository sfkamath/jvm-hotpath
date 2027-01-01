import { test, expect } from '@playwright/test';
import path from 'path';

const projectRoot = path.resolve(process.cwd(), '../../');
const reportPath = path.join(
  projectRoot,
  'agent/target/classes/io/github/sfkamath/jvmhotpath/report-template.html'
);

// The bundled fixtures are a handful of files; a real report is hundreds. Interaction cost that
// only appears at that size - a per-node computed that walks the tree, say - is invisible here
// unless the tree is actually big, so these tests build one.
const FILE_COUNT = 500;
const LINES_PER_FILE = 400;

const buildPayload = (fileCount: number, lines: number) => ({
  generatedAt: Date.now(),
  excludedPackages: ['com.example.excluded'],
  files: Array.from({ length: fileCount }, (_, f) => ({
    path: `com/example/pkg${f % 25}/Klass${f}.java`,
    project: 'scale',
    content: Array.from({ length: lines }, (_, l) => `int field${l} = ${l};`).join('\n'),
    counts: Object.fromEntries(
      Array.from({ length: Math.floor(lines / 4) }, (_, l) => [String(l * 4 + 1), (l + 1) * 13])
    ),
    instrumentedLines: lines,
    coveredLines: Math.floor(lines / 4),
    coveragePct: 0.25
  }))
});

test.describe('large report', () => {
  test('selecting a file renders its source', async ({ page }) => {
    const errors: string[] = [];
    page.on('pageerror', (error) => errors.push(error.message));

    await page.goto(`file://${reportPath}`);
    await page.waitForSelector('#app');
    await page.evaluate((payload) => window.loadExecutionData?.(payload), buildPayload(FILE_COUNT, LINES_PER_FILE));

    const files = page.getByTestId('tree-file');
    await expect(files.first()).toBeVisible();
    await files.first().click();

    // The code view must actually paint source, not just the gutter - a report whose files carry
    // no content renders an empty pane, which is the failure this guards.
    const source = page.locator('.code-text').first();
    await expect(source).toBeVisible({ timeout: 5000 });
    expect((await source.innerText()).trim().length).toBeGreaterThan(0);
    await expect(page.locator('.code-line .code-gutter').first()).toBeVisible();
    expect(errors).toEqual([]);
  });

  test('clicking a file stays responsive', async ({ page }) => {
    await page.goto(`file://${reportPath}`);
    await page.waitForSelector('#app');
    await page.evaluate((payload) => window.loadExecutionData?.(payload), buildPayload(FILE_COUNT, LINES_PER_FILE));

    const files = page.getByTestId('tree-file');
    await expect(files.first()).toBeVisible();

    const started = Date.now();
    await files.nth(1).click();
    await page.locator('.tree-item.active').first().waitFor({ state: 'visible' });
    const elapsed = Date.now() - started;

    console.log(`select-file elapsed: ${elapsed}ms`);
    expect(elapsed).toBeLessThan(2000);
  });
});

// Alignment only breaks once the tree is long enough to show a scrollbar, which the small
// fixtures never do - the captions previously sat ~16px right of the numbers because they lived
// outside the scroll container. Pin both column edges against a real row.
test('column captions line up with the cells beneath them', async ({ page }) => {
  await page.goto(`file://${reportPath}`);
  await page.waitForSelector('#app');
  await page.evaluate((payload) => window.loadExecutionData?.(payload), buildPayload(FILE_COUNT, LINES_PER_FILE));

  const file = page.getByTestId('tree-file').first();
  await expect(file).toBeVisible();

  const covHeader = await page.locator('.tree-columns .col-coverage').boundingBox();
  const hitsHeader = await page.locator('.tree-columns .col-count').boundingBox();
  const covCell = await page.getByTestId('node-coverage').first().boundingBox();
  const hitsCell = await page.getByTestId('node-count').first().boundingBox();

  const rightEdge = (box: { x: number; width: number } | null) => box!.x + box!.width;

  expect(Math.abs(rightEdge(covHeader) - rightEdge(covCell))).toBeLessThanOrEqual(2);
  expect(Math.abs(rightEdge(hitsHeader) - rightEdge(hitsCell))).toBeLessThanOrEqual(2);
});

test('file-tree coverage is represented by a proportional bar', async ({ page }) => {
  await page.goto(`file://${reportPath}`);
  await page.waitForSelector('#app');
  await page.evaluate((payload) => window.loadExecutionData?.(payload), buildPayload(1, LINES_PER_FILE));

  const coverage = page.getByTestId('node-coverage').last();
  await expect(coverage).toBeVisible();
  await expect(coverage).toHaveText('');

  const trackWidth = await coverage.evaluate((element) => element.getBoundingClientRect().width);
  const fillWidth = await coverage.locator('.node-coverage-fill')
    .evaluate((element) => element.getBoundingClientRect().width);
  expect(fillWidth / trackWidth).toBeCloseTo(0.25, 2);
});

/**
 * Zebra stripes are one element per line, matching the gutter. The two must agree row for row
 * across the full horizontal scroll width, and no stripe may carry a background image.
 */
test('a row stripes itself across the full scroll width, and carries no background image', async ({ page }) => {
  await page.goto(`file://${reportPath}`);
  await page.waitForSelector('#app');
  await page.evaluate((payload) => window.loadExecutionData?.(payload), buildPayload(FILE_COUNT, LINES_PER_FILE));

  await page.getByTestId('tree-file').first().click();
  await expect(page.locator('.code-text').first()).toBeVisible();

  const measured = await page.evaluate(() => {
    const rows = document.querySelectorAll('.code-line');
    const striped = document.querySelectorAll('.code-line.is-odd');
    const scroller = document.querySelector('.code-scroller') as HTMLElement;
    const count = document.querySelector('[data-testid=gutter-count]') as HTMLElement;
    const widest = Array.from(rows).reduce(
      (width, row) => Math.max(width, row.getBoundingClientRect().width),
      0
    );
    return {
      rowCount: rows.length,
      stripedCount: striped.length,
      rowHeights: Array.from(new Set(Array.from(rows).map(row => row.getBoundingClientRect().height))),
      widest,
      contentWidth: scroller.scrollWidth,
      stripeImages: Array.from(striped).map(row => getComputedStyle(row).backgroundImage),
      countBackground: getComputedStyle(count).backgroundImage,
      countColor: getComputedStyle(count).color
    };
  });

  expect(measured.stripedCount).toBe(Math.floor(measured.rowCount / 2));
  // Uniform rows, which is what keeps the sticky gutter aligned with the code beside it.
  expect(measured.rowHeights).toEqual([20]);
  // A row must reach across everything the pane can scroll to, or its stripe stops mid-code.
  expect(measured.widest).toBeGreaterThanOrEqual(measured.contentWidth - 1);
  measured.stripeImages.forEach(image => expect(image).toBe('none'));
  // And the gutter count is a plain heat-coloured numeral, not a filled chip.
  expect(measured.countBackground).toBe('none');
  expect(measured.countColor).not.toBe('rgba(0, 0, 0, 0)');
});

// The captions are sticky inside the scroll container. Any padding above them becomes a band that
// rows scroll through, which reads as rows leaking over the header.
test('no rows leak above the sticky column captions', async ({ page }) => {
  await page.goto(`file://${reportPath}`);
  await page.waitForSelector('#app');
  await page.evaluate((payload) => window.loadExecutionData?.(payload), buildPayload(FILE_COUNT, LINES_PER_FILE));

  await page.locator('.file-tree').evaluate((el) => el.scrollTo(0, 400));

  const gap = await page.evaluate(() => {
    const tree = document.querySelector('.file-tree') as HTMLElement;
    const header = document.querySelector('.tree-columns') as HTMLElement;
    return header.getBoundingClientRect().top - tree.getBoundingClientRect().top;
  });

  expect(Math.abs(gap)).toBeLessThanOrEqual(1);
});

test.describe('status bar', () => {
  const payload = {
    generatedAt: Date.UTC(2026, 7, 30, 9, 15),
    excludedPackages: ['com.example.excluded'],
    files: [
      // 30 of 40 lines executed across two measured files...
      { path: 'com/example/A.java', project: 'p', content: 'a\nb', counts: { '1': 4 },
        instrumentedLines: 20, coveredLines: 15, coveragePct: 0.75 },
      { path: 'com/example/B.java', project: 'p', content: 'a\nb', counts: { '1': 2 },
        instrumentedLines: 20, coveredLines: 15, coveragePct: 0.75 },
      // ...and one file with no inventory at all, which must sit outside the percentage.
      { path: 'com/example/C.java', project: 'p', content: 'a\nb', counts: { '1': 1 } }
    ]
  };

  test('reports the run headline, and what it could not measure', async ({ page }) => {
    await page.goto(`file://${reportPath}`);
    await page.waitForSelector('#app');
    await page.evaluate((data) => window.loadExecutionData?.(data), payload);

    await expect(page.getByTestId('status-coverage')).toContainText('75%');
    await expect(page.getByTestId('status-coverage')).toContainText('30 / 40 lines');
    // The unmeasured file counts in the denominator of files, never in the percentage.
    await expect(page.getByTestId('status-measured')).toHaveText('2 of 3 files measured');
    await expect(page.getByTestId('status-excluded')).toContainText('com.example.excluded');
  });

  test('headline ignores the All files toggle', async ({ page }) => {
    await page.goto(`file://${reportPath}`);
    await page.waitForSelector('#app');
    await page.evaluate((data) => window.loadExecutionData?.(data), payload);

    const before = await page.getByTestId('status-coverage').innerText();
    await page.getByTestId('all-files-toggle').click();
    await page.waitForTimeout(150);

    // Filtering the view must not move a figure that describes the run.
    expect(await page.getByTestId('status-coverage').innerText()).toBe(before);
  });

  test('names the baseline moment in diff mode', async ({ page }) => {
    await page.goto(`file://${reportPath}`);
    await page.waitForSelector('#app');
    await page.evaluate((data) => window.loadExecutionData?.(data), payload);

    await expect(page.getByTestId('status-baseline')).toHaveCount(0);
    await page.getByTestId('diff-mode-toggle').click();
    await expect(page.getByTestId('status-baseline')).toContainText('Baseline');
  });
});
