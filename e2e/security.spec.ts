import { execFileSync } from "node:child_process";
import { expect, test, type Page } from "@playwright/test";
import { customerUrl, fixture, secretCanaries, staffUrl } from "./fixtures";

async function signIn(page: Page) {
  const { tenantA } = fixture();
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await expect(async () => {
    await page.getByLabel("Restaurant code").fill(tenantA.slug);
    await page.getByLabel("Email").fill(tenantA.email);
    await page.getByLabel("Password").fill(tenantA.password);
    await expect(page.getByLabel("Restaurant code")).toHaveValue(tenantA.slug);
    await expect(page.getByLabel("Email")).toHaveValue(tenantA.email);
  }).toPass({ timeout: 10_000 });
  await Promise.all([
    page.waitForURL(`${staffUrl}/menu`, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

test("cross-site mutations fail, upstream Host is preserved, and post-auth storage has no credentials", async ({ page, request }) => {
  const { tenantA } = fixture();
  const csrf = await request.post(`${customerUrl}/api/checkout/${tenantA.scene}`, {
    ignoreHTTPSErrors: true,
    headers: { "Content-Type": "application/json", "Sec-Fetch-Site": "cross-site" },
    data: { clientRequestId: "00000000-0000-4000-8000-000000000001", items: [] },
  });
  expect(csrf.status()).toBe(403);
  await signIn(page);
  expect(new URL(page.url()).host).toBe(new URL(staffUrl).host);
  const storage = await browserStorage(page);
  assertAbsent(storage, [...secretCanaries(), tenantA.token, tenantA.password]);
});

test("emitted browser chunks and service logs contain no secret canaries or raw tenant identifiers", async ({ request }) => {
  const { tenantA, tenantB } = fixture();
  const response = await request.get(`${customerUrl}/t/${tenantA.scene}`, { ignoreHTTPSErrors: true });
  expect(response.status()).toBe(200);
  const html = await response.text();
  const chunks = [...html.matchAll(/<script[^>]+src="([^"]+)"/g)].map((match) => match[1]!);
  expect(chunks.length).toBeGreaterThan(0);
  const emitted = [html];
  for (const chunk of chunks) {
    const asset = await request.get(new URL(chunk, customerUrl).toString(), { ignoreHTTPSErrors: true });
    expect(asset.status()).toBe(200);
    emitted.push(await asset.text());
  }
  const browserPayload = emitted.join("\n");
  assertAbsent(browserPayload, [...secretCanaries(), tenantA.token, tenantB.token, tenantA.password, tenantB.password]);

  const logs = execFileSync("docker", ["compose", "--profile", "e2e", "logs", "--no-color"], {
    cwd: process.cwd(),
    encoding: "utf8",
  });
  assertAbsent(logs, [
    ...secretCanaries(),
    tenantA.restaurantId,
    tenantB.restaurantId,
    tenantA.token,
    tenantB.token,
    tenantA.scene,
    tenantB.scene,
    tenantA.password,
    tenantB.password,
  ]);
});

test("mobile and tablet menu flows remain keyboard operable", async ({ page }) => {
  const { tenantA } = fixture();
  for (const viewport of [{ width: 390, height: 844 }, { width: 820, height: 1180 }]) {
    await page.setViewportSize(viewport);
    await page.goto(`${customerUrl}/t/${tenantA.scene}`);
    await tabTo(page, "Choose options for Chicken Adobo", true);
    await page.keyboard.press("Enter");
    await expect(page.getByRole("dialog")).toBeVisible();
    await tabTo(page, "Steamed rice");
    await page.keyboard.press("Space");
    await tabTo(page, "Add to order");
    await page.keyboard.press("Enter");
    await expect(page.getByRole("button", { name: "View order" })).toBeVisible();
    await page.evaluate(() => sessionStorage.clear());
  }
});

async function browserStorage(page: Page): Promise<string> {
  return page.evaluate(() => JSON.stringify({
    local: Object.fromEntries(Object.entries(localStorage)),
    session: Object.fromEntries(Object.entries(sessionStorage)),
  }));
}

async function tabTo(page: Page, name: string, resetFocus = false) {
  if (resetFocus) await page.locator("body").click({ position: { x: 1, y: 1 } });
  for (let index = 0; index < 60; index += 1) {
    await page.keyboard.press("Tab");
    const activeName = await page.evaluate(() => {
      const active = document.activeElement as HTMLInputElement | null;
      const labelText = Array.from(active?.labels ?? []).map((label) => label.textContent?.trim()).join(" ");
      return active?.getAttribute("aria-label")
        || labelText
        || active?.textContent?.trim()
        || "";
    });
    if (activeName.includes(name)) return;
  }
  throw new Error(`Could not reach ${name} with the keyboard`);
}

function assertAbsent(text: string, values: string[]) {
  for (const value of values.filter(Boolean)) expect(text).not.toContain(value);
}
