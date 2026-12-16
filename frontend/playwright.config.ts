import { defineConfig, devices } from '@playwright/test';

const port = Number(process.env.DMS_TEST_WEB_PORT ?? 5173);
const baseURL = 'http://127.0.0.1:'+port;

export default defineConfig({
  testDir: './tests',
  workers: 1,
  forbidOnly: Boolean(process.env.CI),
  use: { baseURL, ...devices['Desktop Chrome'] },
  webServer: {
    command: process.env.DMS_TEST_WEB_PORT ? 'npx vite preview --host 127.0.0.1 --port '+port : 'npm run dev',
    url: baseURL,
    reuseExistingServer: !process.env.CI,
  },
});
