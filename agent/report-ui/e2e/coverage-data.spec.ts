import { test, expect } from '@playwright/test';
import path from 'path';

const projectRoot = path.resolve(process.cwd(), '../../');
const reportPath = path.resolve(
  process.env.HOTPATH_REPORT_PATH ||
    path.join(projectRoot, 'integration-tests-micronaut/target/site/jvm-hotpath/execution-report.html')
);

test('a generated report carries coverage data into a rendered bar', async ({ page }) => {
  await page.goto(`file://${reportPath}`);
  await page.waitForSelector('#app');
  await expect(page.getByTestId('status-measured')).toHaveText(/\d+ of \d+ files measured/, {
    timeout: 10000
  });
  await expect(page.getByTestId('tree-file').first()).toBeVisible({ timeout: 5000 });
  await page.getByTestId('all-files-toggle').click();
  await page.waitForFunction(() =>
    [...document.querySelectorAll<HTMLElement>('[data-testid="tree-file"] [data-testid="node-coverage"]')].some(
      (bar) => /^\d+\/\d+ lines executed(?: since reset)?$/.test(bar.getAttribute('aria-label') || '')
    )
  );

  const rendered = await page.evaluate(() => {
    const bars = [
      ...document.querySelectorAll<HTMLElement>('[data-testid="tree-file"] [data-testid="node-coverage"]')
    ];
    const measured = bars.find((bar) =>
      /^\d+\/\d+ lines executed(?: since reset)?$/.test(bar.getAttribute('aria-label') || '')
    );
    if (!measured) return null;
    const fill = measured.querySelector<HTMLElement>('.node-coverage-fill');
    return {
      ariaLabel: measured.getAttribute('aria-label'),
      hasFill: fill !== null,
      trackWidth: measured.getBoundingClientRect().width,
      trackHeight: measured.getBoundingClientRect().height,
      fillWidth: fill?.getBoundingClientRect().width ?? 0
    };
  });

  expect(rendered).not.toBeNull();
  expect(rendered!.hasFill).toBe(true);
  expect(rendered!.trackWidth).toBeGreaterThan(0);
  expect(rendered!.trackHeight).toBeGreaterThan(0);
  expect(rendered!.fillWidth).toBeGreaterThanOrEqual(0);
  expect(rendered!.fillWidth).toBeLessThanOrEqual(rendered!.trackWidth);
});

test('clicking a file opens its source view', async ({ page }) => {
  await page.goto(`file://${reportPath}`);
  await page.waitForSelector('#app');

  const file = page.getByTestId('tree-file').first();
  await expect(file).toBeVisible({ timeout: 5000 });
  const fileName = (await file.getByTestId('node-name').innerText()).trim();

  await file.click();

  await expect(page.locator('.file-path')).toContainText(fileName);
  await expect(page.locator('.empty-state')).toHaveCount(0);
  await expect(page.locator('.code-text').first()).not.toBeEmpty();
});

test('a file without instrumented-line inventory does not render a zero-width coverage bar', async ({ page }) => {
  await page.goto(`file://${reportPath}`);
  await page.waitForSelector('#app');
  await page.evaluate(() => {
    window.loadExecutionData?.({
      // Keep the fixture newer than the report's live sidecar so polling cannot replace it
      // while this test is asserting the null-inventory rendering rule.
      generatedAt: Date.now() + 60_000,
      excludedPackages: [],
      files: [
        {
          path: 'com/example/Measured.java',
          project: 'coverage-test',
          content: 'class Measured {}',
          counts: { '1': 1 },
          instrumentedLines: 4,
          coveredLines: 1,
          coveragePct: 0.25
        },
        {
          path: 'com/example/Unmeasured.java',
          project: 'coverage-test',
          content: 'class Unmeasured {}',
          counts: {},
          instrumentedLines: null,
          coveredLines: null,
          coveragePct: null,
          instrumentedLineNumbers: []
        }
      ]
    });
  });

  await page.getByTestId('all-files-toggle').click();
  const unmeasured = page.getByTestId('tree-file').filter({ hasText: 'Unmeasured.java' });
  await expect(unmeasured).toHaveCount(1);
  await expect(unmeasured.locator('[data-testid="node-coverage"]')).toHaveCount(0);
});

test('a counts-only live update refreshes coverage without discarding source', async ({ page }) => {
  await page.route('**/execution-report.js*', (route) => route.abort());
  await page.goto(`file://${reportPath}`);
  await page.waitForSelector('#app');

  await page.evaluate(() => {
    window.loadExecutionData?.({
      generatedAt: Date.now() + 60_000,
      files: [{
        path: 'com/example/Live.java',
        project: 'coverage-test',
        content: 'class Live {}',
        counts: { '1': 1 },
        instrumentedLines: 4,
        coveredLines: 1,
        coveragePct: 0.25,
        instrumentedLineNumbers: [1, 2, 3, 4]
      }]
    });
  });

  const file = page.getByTestId('tree-file').filter({ hasText: 'Live.java' });
  await expect(file.getByTestId('node-coverage')).toHaveAttribute('aria-label', '1/4 lines executed');
  await file.click();
  await expect(page.locator('.code-lines')).toContainText('class Live');

  await page.evaluate(() => {
    window.loadExecutionData?.({
      generatedAt: Date.now() + 61_000,
      files: [{
        path: 'com/example/Live.java',
        project: 'coverage-test',
        content: null,
        counts: { '1': 1, '2': 1 },
        instrumentedLines: 4,
        coveredLines: 2,
        coveragePct: 0.5,
        instrumentedLineNumbers: [1, 2, 3, 4]
      }]
    });
  });

  await expect(file.getByTestId('node-coverage')).toHaveAttribute('aria-label', '2/4 lines executed');
  await expect(page.locator('.code-lines')).toContainText('class Live');
});
