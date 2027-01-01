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
  test(`should have correct sidebar labels for ${report.name}`, async ({ page }) => {
    const fileUrl = `file://${report.path}`;
    await page.goto(fileUrl);
    await page.waitForSelector('#app');
    
    await expect(page.locator('.sidebar-header')).toContainText('All files');
  });

  test(`should toggle theme correctly for ${report.name}`, async ({ page }) => {
    const fileUrl = `file://${report.path}`;
    await page.goto(fileUrl);
    await page.waitForSelector('#app');

    // Default should be dark mode
    await expect(page.locator('body')).not.toHaveClass(/light-mode/);

    // Toggle to Light Mode
    await page.getByTestId('theme-toggle').click();
    await expect(page.locator('body')).toHaveClass(/light-mode/);

    // Verify background color changed (basic check)
    const bgColor = await page.evaluate(() => getComputedStyle(document.body).backgroundColor);
    // expect(bgColor).toBe('rgb(248, 250, 252)'); // #f8fafc

    // Toggle back to Dark Mode
    await page.getByTestId('theme-toggle').click();
    await expect(page.locator('body')).not.toHaveClass(/light-mode/);
  });

  test(`syntax themes are bundled, so highlighting needs no network for ${report.name}`, async ({ page }) => {
    const external: string[] = [];
    page.on('request', request => {
      if (/^https?:/.test(request.url())) external.push(request.url());
    });
    await page.goto(`file://${report.path}`);
    await page.waitForSelector('#app');

    const theme = page.locator('#prism-css');
    await expect.poll(() => theme.textContent()).toContain('.token');
    const dark = await theme.textContent();
    await page.getByTestId('theme-toggle').click();
    await expect.poll(() => theme.textContent()).not.toBe(dark);
    expect(external.filter(url => url.includes('prism'))).toEqual([]);
  });

  test(`should respect persisted light theme for ${report.name}`, async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('theme', 'light');
    });

    const fileUrl = `file://${report.path}`;
    await page.goto(fileUrl);
    await page.waitForSelector('#app');

    await expect(page.locator('body')).toHaveClass(/light-mode/);
  });

  test(`should toggle theme when storage is blocked for ${report.name}`, async ({ page }) => {
    await page.addInitScript(() => {
      Storage.prototype.getItem = () => {
        throw new Error('blocked');
      };
      Storage.prototype.setItem = () => {
        throw new Error('blocked');
      };
    });

    const fileUrl = `file://${report.path}`;
    await page.goto(fileUrl);
    await page.waitForSelector('#app');

    await page.getByTestId('theme-toggle').click();
    await expect(page.locator('body')).toHaveClass(/light-mode/);
  });
}

// The ramp encodes execution frequency and nothing else. Coverage is a bar of its own now, so the
// legend must stop labelling a coverage scale that no longer exists on this gradient - a key that
// describes an encoding the report abandoned is worse than no key.
test('the heatmap legend describes execution frequency only', async ({ page }) => {
  await page.goto(`file://${reports[0].path}`);
  await page.waitForSelector('#app');

  const legend = page.getByTestId('heatmap-legend');
  await expect(legend).toBeVisible();

  await expect(legend).toContainText('hits');
  await expect(page.getByTestId('legend-max-hits')).not.toHaveText('0');
  await expect(page.getByTestId('legend-coverage-high')).toHaveCount(0);
  await expect(page.getByTestId('legend-coverage-low')).toHaveCount(0);
  await expect(legend.locator('.heatmap-bar')).toHaveAttribute('title', /Hottest line:/);
});
