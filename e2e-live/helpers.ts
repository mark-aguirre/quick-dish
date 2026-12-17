import { expect, type Page } from "@playwright/test";

export const STATE_FILE = "e2e-live/.state/staff.json";

export function creds(): { code: string; email: string; password: string } {
  const code = process.env.LIVE_RESTAURANT_CODE;
  const email = process.env.LIVE_EMAIL;
  const password = process.env.LIVE_PASSWORD;
  if (!code || !email || !password) {
    throw new Error("Set LIVE_RESTAURANT_CODE, LIVE_EMAIL and LIVE_PASSWORD before running the live suite.");
  }
  return { code, email, password };
}

export async function login(page: Page, overrides: Partial<{ code: string; email: string; password: string }> = {}) {
  const c = { ...creds(), ...overrides };
  await page.goto("/login");
  await page.getByLabel("Restaurant code").fill(c.code);
  await page.getByLabel("Email").fill(c.email);
  await page.getByLabel("Password").fill(c.password);
  await page.getByRole("button", { name: "Sign in" }).click();
}

/** Unique name so parallel/aborted runs never collide, and leftovers are easy to spot. */
export function uniqueName(prefix: string): string {
  return `E2E ${prefix} ${Date.now().toString(36)}`;
}

export async function gotoReady(page: Page, path: string) {
  await page.goto(path);
  await expect(page.locator("h1, h2").first()).toBeVisible();
}
