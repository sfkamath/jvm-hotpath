import { test, expect } from '@playwright/test';
import path from 'path';

const projectRoot = path.resolve(process.cwd(), '../../');

const reports = [
  {
    name: 'Spring',
    path: path.join(projectRoot, 'integration-tests-spring/target/site/jvm-hotpath/execution-report.html')
  }
];

for (const report of reports) {
  test(`should handle Diff Mode 'Reset' functionality for ${report.name}`, async ({ page }) => {
    const fileUrl = `file://${report.path}`;
    await page.goto(fileUrl);
    await page.waitForSelector('#app');
    await page.getByTestId('all-files-toggle').click();

    const countBadge = page.getByTestId('node-count').first();
    await expect(countBadge).toBeVisible();
    const initialText = await countBadge.innerText();

    // Click Diff Mode button (Activation)
    await page.getByTestId('diff-mode-toggle').click({ timeout: 10000 });
    
    // Check for active state on the group
    await expect(page.locator('[data-testid="diff-mode-group"].active')).toBeVisible({ timeout: 10000 });
    
    // In our static test report, hits - baseline hits = 0
    await expect(countBadge).toHaveText('0', { timeout: 10000 });

    // Wait a moment and click again (Reset/Re-zero)
    await page.waitForTimeout(500);
    console.log("Triggering Reset (Lap)...");
    await page.getByTestId('diff-mode-toggle').click({ timeout: 10000 });
    
    // Should still be active and still 0 (since it just re-zeroed)
    await expect(page.locator('[data-testid="diff-mode-group"].active')).toBeVisible();
    await expect(countBadge).toHaveText('0');

    // Exit Diff Mode using the 'X' button
    await page.getByTestId('diff-mode-clear').click();
    
    // Counts should be back to absolute
    await expect(page.locator('[data-testid="diff-mode-group"].active')).not.toBeVisible();
    await expect(countBadge).toHaveText(initialText);
  });

  test(`should have the 'All files' label in sidebar for ${report.name}`, async ({ page }) => {
    const fileUrl = `file://${report.path}`;
    await page.goto(fileUrl);
    await page.waitForSelector('#app');
    
    await expect(page.locator('.sidebar-header')).toContainText('All files');
  });
}

test('filters files by hits since the baseline and restores them on live updates', { tag: '@fastLoop' }, async ({ page }) => {
  const template = path.join(projectRoot, 'agent/target/classes/io/github/sfkamath/jvmhotpath/report-template.html');
  await page.goto(`file://${template}`);

  const publish = (activeHits: number, idleHits: number, coldHits: number) => page.evaluate(
    ({ activeHits, idleHits, coldHits }) => {
      const files = [
        { path: 'Active.java', counts: { 1: activeHits }, content: 'class Active {}' },
        { path: 'Idle.java', counts: { 1: idleHits }, content: 'class Idle {}' },
        { path: 'Cold.java', counts: { 1: coldHits }, content: 'class Cold {}' },
      ].map(file => ({ ...file, project: 'app' }));
      window.loadExecutionData?.({ generatedAt: 0, files });
    },
    { activeHits, idleHits, coldHits }
  );

  const files = page.getByTestId('tree-file').getByTestId('node-name');
  const allFiles = page.getByTestId('all-files-toggle');
  const reset = page.getByTestId('diff-mode-toggle');
  await publish(12, 40, 0);
  await expect(files).toHaveText(['Active.java', 'Idle.java']);

  await reset.click();
  await expect(files).toHaveCount(0);
  await publish(15, 40, 2);
  await expect(files).toHaveText(['Active.java', 'Cold.java']);
  const fileRows = page.getByTestId('tree-file');
  await expect(fileRows.filter({ hasText: 'Active.java' })).toHaveClass(/\bflash\b/);
  await expect(fileRows.filter({ hasText: 'Cold.java' })).toHaveClass(/\bflash\b/);
  await expect(page.getByTestId('node-count').first()).toHaveText('5');
  await expect(page.getByTestId('status-total')).toHaveText('Session 5');

  await allFiles.click();
  await expect(files).toHaveText(['Active.java', 'Cold.java', 'Idle.java']);
  await expect(page.getByTestId('node-count').first()).toHaveText('5');
  await allFiles.click();

  await reset.click();
  await expect(files).toHaveCount(0);
  await publish(15, 41, 2);
  await expect(files).toHaveText(['Idle.java']);
  await expect(page.getByTestId('node-count').first()).toHaveText('1');

  await page.getByTestId('diff-mode-clear').click();
  await expect(files).toHaveText(['Active.java', 'Cold.java', 'Idle.java']);
});
