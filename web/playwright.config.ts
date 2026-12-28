import { defineConfig, devices } from '@playwright/test'

/**
 * End-to-end tests against the whole stack (docker compose: nginx + Spring + quant engine +
 * worker + Postgres + Redis, seeded). Nothing is mocked. Run locally with:
 *
 *   docker compose up -d --build --wait api quant quant-worker web && docker compose run --rm seed
 *   npm run e2e
 */
export default defineConfig({
  testDir: './e2e',
  timeout: 90_000,
  expect: { timeout: 15_000 },
  fullyParallel: false, // the flows share one seeded database
  workers: 1,
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['list'], ['html', { open: 'never' }]] : 'list',
  use: {
    // The stack only serves HTTPS (quantum-safe key exchange). Locally its certificate is self-signed.
    baseURL: process.env.E2E_BASE_URL ?? 'https://localhost:3443',
    ignoreHTTPSErrors: true,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  projects: [
    {
      name: 'chromium',
      use: {
        ...devices['Desktop Chrome'],
        // Use a browser that is already installed (set in sandboxes); CI installs its own.
        launchOptions: process.env.PW_CHROMIUM_PATH ? { executablePath: process.env.PW_CHROMIUM_PATH } : {},
      },
    },
  ],
})
