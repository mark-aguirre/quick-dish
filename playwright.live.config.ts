import { defineConfig, devices } from "@playwright/test";

// Functional suite for a deployed QuickDish environment (default: production).
// Required env: LIVE_RESTAURANT_CODE, LIVE_EMAIL, LIVE_PASSWORD.
// Optional env: LIVE_STAFF_URL (default https://quickdishhub.app).
export default defineConfig({
  testDir: "./e2e-live",
  globalSetup: "./e2e-live/global-setup.ts",
  timeout: 60_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  workers: 1,
  retries: 1,
  reporter: [["line"], ["html", { outputFolder: "playwright-report-live", open: "never" }]],
  outputDir: "test-results-live",
  use: {
    baseURL: process.env.LIVE_STAFF_URL ?? "https://quickdishhub.app",
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
  },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
});
