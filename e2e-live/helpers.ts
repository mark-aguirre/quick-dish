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
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(c.password);
  await page.getByRole("button", { name: "Sign in" }).click();
}

/** Unique name so parallel/aborted runs never collide, and leftovers are easy to spot. */
export function uniqueName(prefix: string): string {
  return `E2E ${prefix} ${Date.now().toString(36)}`;
}

/**
 * Gate for every suite that creates, changes or deletes real records. Writing is off by default so a
 * plain run (whose baseURL falls back to production) can never mutate live data. Two explicit signals
 * are required, checked here so a write suite fails fast in its beforeAll before touching anything:
 *
 *  - LIVE_ALLOW_WRITES=1 — the operator opts in to writing.
 *  - LIVE_STAFF_URL — names the environment to write to, so writes never happen through the default.
 *    Production (https://quickdishhub.app) is accepted when named explicitly: the operator approved writes
 *    to the production test account.
 *
 * Read-only suites must not call this.
 */
export function requireWrites(): void {
  if (process.env.LIVE_ALLOW_WRITES !== "1") {
    throw new Error(
      "This suite creates, changes or deletes real records and is refused by default. "
        + "Set LIVE_ALLOW_WRITES=1 to opt in, and set LIVE_STAFF_URL to the environment you intend to write to.",
    );
  }
  const url = process.env.LIVE_STAFF_URL;
  if (!url) {
    throw new Error(
      "Refusing to write: LIVE_STAFF_URL is not set, so the suite would target the production default "
        + "(https://quickdishhub.app). Set LIVE_STAFF_URL to the environment you intend to write to.",
    );
  }
  try {
    new URL(url);
  } catch {
    throw new Error("Refusing to write: LIVE_STAFF_URL is not a valid URL.");
  }
}
export async function gotoReady(page: Page, path: string) {
  await page.goto(path);
  await expect(page.locator("h1, h2").first()).toBeVisible();
}

/** The deployed site occasionally answers 502 or stalls; reload once before asserting. */
export async function openPage(page: Page, path: string, heading: RegExp) {
  const target = page.getByRole("heading", { name: heading }).first();
  for (let attempt = 0; attempt < 3; attempt++) {
    await page.goto(path).catch(() => undefined);
    if (await target.waitFor({ state: "visible", timeout: 10_000 }).then(() => true, () => false)) return;
  }
  await expect(target).toBeVisible();
}
