import { test, expect } from '@playwright/test';
import path from 'path';

const projectRoot = path.resolve(process.cwd(), '../../');
const reports = [
  {
    name: 'Spring',
    path: path.join(projectRoot, 'integration-tests-spring/target/site/jvm-hotpath/execution-report.html')
  },
  {
    name: 'Micronaut',
    path: path.join(projectRoot, 'integration-tests-micronaut/target/site/jvm-hotpath/execution-report.html')
  }
];

for (const report of reports) {
  test(`How to read opens as one focused sheet for ${report.name}`, async ({ page }) => {
    await page.goto(`file://${report.path}`);
    await page.waitForSelector('#app');

    await page.getByTestId('how-to-read-toggle').click();
    const sheet = page.getByTestId('how-to-read-sheet');
    await expect(sheet).toBeVisible();
    await expect(sheet.locator('h3')).toHaveCount(1);
    await expect(sheet).toContainText('Never executed is not dead code');

    await page.getByTestId('how-to-read-close').click();
    await expect(sheet).toHaveCount(0);
  });

  test(`How to read preserves the three measurement marks for ${report.name}`, async ({ page }) => {
    await page.goto(`file://${report.path}`);
    await page.waitForSelector('#app');
    await page.getByTestId('how-to-read-toggle').click();

    const marks = page.locator('.marks');
    await expect(marks).toContainText('Line execution count');
    await expect(marks.locator('.mark-chip.zero')).toHaveText('·');
    await expect(marks.locator('.mark-chip.unmeasured')).toHaveText('—');
  });

  // The tour is launched from inside the sheet, not from a rival toolbar button: one affordance
  // answers "how do I read this", in two registers - the reference card and the guided pass.
  test(`the tour launches from the How to read sheet for ${report.name}`, async ({ page }) => {
    await page.goto(`file://${report.path}`);
    await page.waitForSelector('#app');

    await page.getByTestId('how-to-read-toggle').click();
    await page.getByTestId('how-to-read-tour').click();

    // Launching closes the sheet, because its backdrop would cover everything the tour highlights.
    await expect(page.getByTestId('how-to-read-sheet')).toHaveCount(0);

    const popover = page.locator('.driver-popover');
    await expect(popover).toBeVisible();
    await expect(popover.locator('.driver-popover-title')).toHaveText('The Hotpath X-Ray');

    await page.waitForTimeout(300);
    await page.click('.driver-popover-next-btn', { force: true });
    await expect(popover.locator('.driver-popover-title')).toHaveText('Line-Level Intensity');

    await page.keyboard.press('Escape');
    await expect(popover).not.toBeVisible();
  });

  // Steps whose element is absent are dropped rather than driven through, so a report without
  // live updates does not stop the tour on an element that is not there.
  test(`the tour highlights a real element at every step for ${report.name}`, async ({ page }) => {
    await page.goto(`file://${report.path}`);
    await page.waitForSelector('#app');

    await page.getByTestId('how-to-read-toggle').click();
    await page.getByTestId('how-to-read-tour').click();
    const popover = page.locator('.driver-popover');
    await expect(popover).toBeVisible();

    const titles: string[] = [];
    for (let step = 0; step < 12 && (await popover.count()); step++) {
      const title = (await popover.locator('.driver-popover-title').innerText()).trim();
      titles.push(title);
      expect(await page.locator('.driver-active-element').count()).toBeGreaterThan(0);
      // The final step's button closes the tour rather than advancing it, so the loop's exit is
      // the popover going away, not a disabled control.
      await page.click('.driver-popover-next-btn', { force: true });
      // Wait for this step to leave, then for the transition to finish accepting clicks.
      await expect(popover.locator('.driver-popover-title').getByText(title, { exact: true })).toHaveCount(0);
      await page.waitForTimeout(300);
    }

    // The last step hands the reader back to the sheet the tour was launched from.
    expect(titles).toContain('Global Heatmap');
    expect(titles[titles.length - 1]).toBe('How To Read This');
    await expect(popover).toHaveCount(0);
  });
}
