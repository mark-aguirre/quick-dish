import { readFileSync } from "node:fs";
import { expect, test } from "@playwright/test";
import { customerUrl, fixture, staffUrl } from "./fixtures";

const forbidden = ["sk_test_", "sk_live_", "whsec_", "QUICKDISH_E2E_SERVER_SECRET"];

test("cross-site mutations fail, Host routing works, and browser storage contains no credentials", async ({ page, request }) => {
  const { tenantA } = fixture();
  const csrf = await request.post(`${customerUrl}/api/checkout/${tenantA.scene}`, {
    ignoreHTTPSErrors: true,
    headers: { "Content-Type": "application/json", "Sec-Fetch-Site": "cross-site" },
    data: { clientRequestId: "00000000-0000-4000-8000-000000000001", items: [] },
  });
  expect(csrf.status()).toBe(403);
  await page.goto(`${staffUrl}/login`);
  await expect(page.getByRole("heading", { name: /Sign in/ })).toBeVisible();
  const storage = await page.evaluate(() => JSON.stringify({ local: localStorage, session: sessionStorage }));
  for (const marker of forbidden) expect(storage).not.toContain(marker);
});

test("built browser assets and public responses do not contain server secrets", async ({ request }) => {
  const { tenantA } = fixture();
  const response = await request.get(`${customerUrl}/t/${tenantA.scene}`, { ignoreHTTPSErrors: true });
  const html = await response.text();
  for (const marker of forbidden) expect(html).not.toContain(marker);
  const manifest = readFileSync("package.json", "utf8");
  expect(manifest).not.toContain("server-secret-at-least");
});
