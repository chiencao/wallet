// nexxo-fp: 304d2951
import { defineConfig, devices } from '@playwright/test'

// Three systems, three origins, as the browser sees them in docker compose: wallet :8080, bank :8090, shop :8070.
// The apps build absolute URLs from their public base URLs (shop → wallet pay page → shop), so the browser must use
// exactly these. Inside the e2e container, global-setup.ts proxies each localhost port to its container (README.md).
export const BASE_URL = process.env.BASE_URL ?? 'http://localhost:8080' // the wallet
export const BANK_URL = process.env.BANK_URL ?? 'http://localhost:8090'
export const SHOP_URL = process.env.SHOP_URL ?? 'http://localhost:8070'

export default defineConfig({
  testDir: './tests',
  globalSetup: './global-setup.ts',
  // One worker, files in a fixed order: the app rate-limits sign-in/sign-up per IP and reconciliation runs per day,
  // so tests must not race each other. Each test still creates its own users and is independent of the others.
  workers: 1,
  fullyParallel: false,
  retries: process.env.CI ? 1 : 0,
  timeout: 90_000,
  expect: { timeout: 15_000 },
  reporter: [['list'], ['html', { outputFolder: 'playwright-report', open: 'never' }]],
  outputDir: 'test-results',
  use: {
    baseURL: BASE_URL,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    actionTimeout: 15_000,
    navigationTimeout: 30_000,
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
