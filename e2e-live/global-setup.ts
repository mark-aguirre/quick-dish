import { mkdirSync } from "node:fs";
import { chromium, expect, type FullConfig } from "@playwright/test";
import { creds, STATE_FILE } from "./helpers";

const MAX_ATTEMPTS = 3;
const BACKOFF_MS = 5_000;

/** Raised when the form itself rejects the sign-in; retrying would only repeat failed logins. */
class SignInRejected extends Error {}

export default async function globalSetup(config: FullConfig): Promise<void> {
  const baseURL = config.projects[0].use.baseURL as string;
  mkdirSync("e2e-live/.state", { recursive: true });
  const browser = await chromium.launch();
  let firstError: unknown;
  try {
    // The deployed site is occasionally slow or answers 502. Retry only transient failures (navigation
    // errors, 5xx, a sign-in that neither redirects nor reports an error), with a pause between attempts.
    for (let attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
      const context = await browser.newContext({ baseURL });
      try {
        const page = await context.newPage();
        const response = await page.goto("/login", { timeout: 60_000, waitUntil: "domcontentloaded" });
        if (response && response.status() >= 500) throw new Error(`Login page answered ${response.status()}.`);
        // Filling before React hydrates lets hydration reset the inputs, which submits an empty form.
        // Wait for the network to settle, then fill and confirm every value stuck before submitting.
        await page.waitForLoadState("networkidle", { timeout: 15_000 }).catch(() => undefined);
        const { code, email, password } = creds();
        await expect(async () => {
          await page.getByLabel("Restaurant code").fill(code);
          await page.getByLabel("Email").fill(email);
          await page.getByLabel("Password").fill(password);
          await expect(page.getByLabel("Restaurant code")).toHaveValue(code);
          await expect(page.getByLabel("Email")).toHaveValue(email);
          await expect(page.getByLabel("Password")).toHaveValue(password);
        }).toPass({ timeout: 20_000 });
        await page.getByRole("button", { name: "Sign in" }).click();
        try {
          await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 60_000 });
        } catch (error) {
          // Other pages (e.g. order entry) also render role="alert" regions, so only count an alert while
          // the browser is still on the login page.
          const stillOnLogin = new URL(page.url()).pathname.startsWith("/login");
          if (stillOnLogin && (await page.getByRole("alert").first().isVisible().catch(() => false))) {
            const message = (await page.getByRole("alert").allInnerTexts()).join(" | ").trim();
            throw new SignInRejected(`Sign-in was rejected by the login form: "${message}". Check the LIVE_* credentials.`);
          }
          throw error;
        }
        await context.storageState({ path: STATE_FILE });
        return;
      } catch (error) {
        firstError ??= error;
        if (error instanceof SignInRejected) throw error;
        if (attempt < MAX_ATTEMPTS) await new Promise((resolve) => setTimeout(resolve, BACKOFF_MS * attempt));
      } finally {
        await context.close();
      }
    }
    throw firstError;
  } finally {
    await browser.close();
  }
}
