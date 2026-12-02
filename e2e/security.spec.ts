import { execFileSync } from "node:child_process";
import { expect, test, type APIRequestContext, type Page } from "@playwright/test";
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

test("promotions never cross a tenant, never take a client amount, and never expose permit metadata", async ({ page, request }) => {
  const { tenantA, tenantB } = fixture();
  const adminA = { Authorization: `Bearer ${tenantA.token}` };
  const adminB = { Authorization: `Bearer ${tenantB.token}` };
  const api = process.env.E2E_API_URL ?? "http://127.0.0.1:18080";
  const now = Date.now();
  const code = `sec-${now.toString(36)}`.slice(0, 20);

  const created = await request.post(`${api}/api/staff/v1/promotions`, {
    headers: adminA,
    data: {
      name: "Security voucher", type: "FIXED_AMOUNT", activation: "PROMO_CODE", code,
      stacking: "EXCLUSIVE", priority: 100,
      startsAt: new Date(now - 3_600_000).toISOString(), endsAt: new Date(now + 86_400_000).toISOString(),
      minimumSpendCentavos: 0,
      reward: { percentageBasisPoints: null, fixedDiscountCentavos: 1_000, maximumDiscountCentavos: null },
      includeAddOns: false, targets: [], schedules: [],
      usageLimits: { maximumRedemptions: 5, maximumBudgetCentavos: 100_000 },
      compliance: { permitRequirement: "YES", agency: "DTI", permitNumber: "DTI-E2E-00099", validFrom: "2026-11-01", validUntil: "2026-12-31" },
    },
  });
  expect(created.status(), await created.text()).toBe(201);
  const promotion = await created.json() as { id: string; version: number };
  expect((await request.post(`${api}/api/staff/v1/promotions/${promotion.id}/publish`, { headers: adminA, data: { expectedVersion: promotion.version } })).status()).toBe(200);

  // Another restaurant's ADMIN sees exactly what it would see for a campaign that does not exist.
  const unknownId = crypto.randomUUID();
  const foreign = await request.get(`${api}/api/staff/v1/promotions/${promotion.id}`, { headers: adminB });
  const missing = await request.get(`${api}/api/staff/v1/promotions/${unknownId}`, { headers: adminB });
  expect(foreign.status()).toBe(404);
  expect(missing.status()).toBe(404);
  // Identical answers once the echoed path and the correlation id are taken out: nothing says the campaign exists.
  expect(sameProblem(await foreign.text(), promotion.id)).toEqual(sameProblem(await missing.text(), unknownId));
  expect((await request.get(`${api}/api/staff/v1/promotions/${promotion.id}/analytics`, { headers: adminB })).status()).toBe(404);
  expect((await request.get(`${api}/api/staff/v1/promotions`)).status()).toBe(401);

  // The public menu and quote carry no permit metadata, no usage budget and no identifier.
  const promotionLeaks = ["DTI-E2E-00099", promotion.id, code, "maximumBudgetCentavos", "permitNumber"];
  const menu = await request.get(`${api}/api/public/v1/tables/${tenantA.scene}/menu`);
  assertAbsent(await menu.text(), promotionLeaks);

  // A client-named price, discount or total is refused outright, and a foreign code is simply unavailable.
  // Both carts name a dish with no required choice, so a refusal can only be about what the body named.
  const plainA = await plainProduct(request, api, tenantA.scene);
  const plainB = await plainProduct(request, api, tenantB.scene);
  const accepted = await request.post(`${api}/api/public/v1/tables/${tenantA.scene}/quote`, {
    data: { items: [{ productId: plainA, quantity: 1 }] },
  });
  expect(accepted.status(), await accepted.text()).toBe(200);
  // The quote answers with prices only: no campaign identity, no permit metadata and no budget.
  assertAbsent(await accepted.text(), promotionLeaks);
  for (const body of [
    { items: [{ productId: plainA, quantity: 1 }], grossCentavos: 1 },
    { items: [{ productId: plainA, quantity: 1, unitPriceCentavos: 1 }] },
    { items: [{ productId: plainA, quantity: 1 }], merchantDiscountCentavos: 1 },
  ]) {
    const refused = await request.post(`${api}/api/public/v1/tables/${tenantA.scene}/quote`, { data: body });
    expect(refused.status(), JSON.stringify(body)).toBe(400);
  }
  const foreignCode = await request.post(`${api}/api/public/v1/tables/${tenantB.scene}/quote`, {
    data: { items: [{ productId: plainB, quantity: 1 }], promoCode: code },
  });
  expect(foreignCode.status()).toBe(200);
  expect(((await foreignCode.json()) as { promoCode: { outcome: string }; merchantDiscountCentavos: number }).promoCode.outcome).toBe("UNAVAILABLE");
  expect(((await foreignCode.json()) as { merchantDiscountCentavos: number }).merchantDiscountCentavos).toBe(0);
  // A refused code is not echoed back, so the body cannot confirm the code exists somewhere else.
  assertAbsent(await foreignCode.text(), promotionLeaks);

  // The diner's browser keeps no deal secret and no order token in storage after a quote.
  await page.goto(`${customerUrl}/t/${tenantA.scene}`);
  await page.waitForLoadState("networkidle");
  const storage = await browserStorage(page);
  assertAbsent(storage, [...secretCanaries(), code, "DTI-E2E-00099", tenantA.token, tenantB.token]);
  const cookies = await page.context().cookies();
  expect(cookies.filter((cookie) => !cookie.httpOnly).map((cookie) => cookie.name)).not.toContain("qd_order");
});

test("mobile and tablet menu flows remain keyboard operable", async ({ page }) => {
  const { tenantA } = fixture();
  for (const viewport of [{ width: 390, height: 844 }, { width: 820, height: 1180 }]) {
    await page.setViewportSize(viewport);
    await page.goto(`${customerUrl}/t/${tenantA.scene}`);
    // Chicken Adobo belongs to Mains; which dishes lead Most ordered depends on what diners ordered before.
    await page.getByRole("button", { name: /^Mains/ }).click();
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

/** A dish of one scene's menu that carries no required choice, so a cart may name it on its own. */
async function plainProduct(request: APIRequestContext, api: string, scene: string): Promise<string> {
  const response = await request.get(`${api}/api/public/v1/tables/${scene}/menu`);
  expect(response.status()).toBe(200);
  const menu = await response.json() as {
    categories: Array<{ products: Array<{ id: string; modifierGroups: Array<{ minSelections: number }> }> }>;
  };
  const product = menu.categories
    .flatMap((category) => category.products)
    .find((candidate) => candidate.modifierGroups.every((group) => group.minSelections === 0));
  expect(product, "the seeded menu needs one dish without a required choice").toBeDefined();
  return product!.id;
}

/** One problem document with the identifier it echoes and its per-request correlation id removed. */
function sameProblem(body: string, id: string): Record<string, unknown> {
  const problem = JSON.parse(body.replaceAll(id, "{id}")) as Record<string, unknown>;
  delete problem.requestId;
  return problem;
}

function assertAbsent(text: string, values: string[]) {
  for (const value of values.filter(Boolean)) expect(text).not.toContain(value);
}
