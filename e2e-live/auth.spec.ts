import { expect, test } from "@playwright/test";
import { creds, login } from "./helpers";

test.describe("authentication", () => {
  test("signs in with valid credentials and shows the console navigation", async ({ page }) => {
    await login(page);
    await page.waitForURL((u) => !u.pathname.startsWith("/login"));
    await expect(page.getByRole("link", { name: "Menu", exact: true })).toBeVisible();
    await expect(page.getByRole("link", { name: "Settings" })).toBeVisible();
  });

  test("rejects a wrong password and stays on the login page", async ({ page }) => {
    await login(page, { password: "WrongPassword123#" });
    await expect(page).toHaveURL(/\/login/);
    await expect(page.getByRole("alert").first()).toBeVisible();
  });

  test("rejects an unknown restaurant code", async ({ page }) => {
    await login(page, { code: "no-such-restaurant-e2e" });
    await expect(page).toHaveURL(/\/login/);
    await expect(page.getByRole("alert").first()).toBeVisible();
  });

  test("requires every field before submitting", async ({ page }) => {
    await page.goto("/login");
    await page.getByRole("button", { name: "Sign in" }).click();
    await expect(page).toHaveURL(/\/login/);
  });

  test("redirects anonymous visitors from protected pages to login", async ({ page }) => {
    for (const path of ["/menu", "/orders", "/settings", "/staff"]) {
      await page.goto(path);
      await expect(page).toHaveURL(/\/login/);
    }
  });

  test("login form accepts the configured restaurant code", async ({ page }) => {
    await page.goto("/login");
    await page.getByLabel("Restaurant code").fill(creds().code);
    await expect(page.getByLabel("Restaurant code")).toHaveValue(creds().code);
  });
});

test.describe("session", () => {
  test.use({ storageState: "e2e-live/.state/staff.json" });

  test("keeps the session across reloads", async ({ page }) => {
    await page.goto("/menu");
    await page.reload();
    await expect(page).toHaveURL(/\/menu/);
  });

  test("signing out ends the session", async ({ page }) => {
    // Use an isolated session so the shared saved state stays valid.
    const fresh = await page.context().browser()!.newContext({ baseURL: test.info().project.use.baseURL, storageState: { cookies: [], origins: [] } });
    const p = await fresh.newPage();
    await login(p);
    await p.waitForURL((u) => !u.pathname.startsWith("/login"));
    await p.getByRole("button", { name: /Open settings for/ }).click();
    const out = p.getByRole("button", { name: /sign out/i });
    await out.click();
    await p.waitForURL(/\/login/);
    await p.goto("/menu");
    await expect(p).toHaveURL(/\/login/);
    await fresh.close();
  });
});

