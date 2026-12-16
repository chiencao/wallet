// nexxo-fp: 304d2951
import { defineConfig, devices } from '@playwright/test'

// The browser must reach the app as http://localhost:8080: the app builds absolute URLs from APP_BASE_URL
// (shop → wallet pay page → shop), and Chrome forces HTTPS for a host named "app" (.app is HSTS-preloaded).
// Inside the e2e container, global-setup.ts starts a TCP proxy localhost:8080 → app:8080 (see README.md).
export const BASE_URL = process.env.BASE_URL ?? 'http://localhost:8080'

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
