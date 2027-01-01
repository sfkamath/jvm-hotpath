import { defineConfig, devices } from '@playwright/test';

export default defineConfig({
  testDir: './e2e',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 2 : 0,
  workers: process.env.CI ? 1 : undefined,
  reporter: [['html', { open: 'never' }], ['list']],
  webServer: {
    command: 'python3 -u -m http.server 0 --bind 127.0.0.1 --directory ../..',
    wait: { stdout: /Serving HTTP on 127\.0\.0\.1 port (?<hotpath_e2e_port>\d+)/ },
    reuseExistingServer: false,
  },
  use: {
    trace: 'on-first-retry',
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'] },
    },
  ],
});
