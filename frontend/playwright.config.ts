import { defineConfig, devices } from '@playwright/test';

const baseURL = process.env['MANGA_TEST_URL'] ?? 'http://localhost:4200';
export default defineConfig({
  testDir: './e2e',
  workers: 1,
  timeout: 60_000,
  use: { baseURL, trace: 'retain-on-failure' },
  projects: [
    { name: 'desktop', use: { ...devices['Desktop Chrome'] } },
    { name: 'celular', use: { ...devices['Pixel 7'], defaultBrowserType: 'chromium' } },
  ],
});
