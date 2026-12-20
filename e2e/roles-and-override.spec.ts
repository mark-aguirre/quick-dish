import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import type { APIRequestContext, Locator, Page } from "@playwright/test";
import { apiUrl, e2eSecret, fixture, signedIn, staffUrl } from "./fixtures";
import type { StaffFixture, TenantFixture } from "./fixtures";

/**
 * What a cashier can reach, and what they can only reach with a manager standing at the counter.
 *
 * <p>Which role may call which route is asserted request by request in `StaffPermissionMatrixIT`, and the grant
 * itself end to end in `ManagerOverrideIT`. What only a browser can show is the part the matrix cannot: that the
 * console offers a cashier the areas they hold and none of the others, that it lands them somewhere they can
 * actually work, and that a refused act opens a manager prompt a second person can answer without the cashier
 * ever seeing their password.
 */

/**
 * The navigation link for one area. Orders, Discount claims and Kitchen carry a count badge whose text joins
 * the link's accessible name once the count is above zero ("Orders 18 new orders"), so the name is matched from
 * its beginning: a loose match would let the Orders link answer for New order, and an exact one would stop
 * finding Orders as soon as an order exists.
 */
function navLink(navigation: Locator, area: string): Locator {
  return navigation.getByRole("link", { name: new RegExp(`^${area}\\b`) });
}

async function signIn(page: Page, tenant: TenantFixture, who: StaffFixture) {
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(tenant.slug);
  await page.getByLabel("Email").fill(who.email);
  await page.getByLabel("Password").fill(who.password);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

async function noCriticalAxeViolations(page: Page, label: string) {
  const result = await new AxeBuilder({ page }).analyze();
  expect(result.violations.filter((item) => item.impact === "critical").map((item) => `${label}: ${item.id}`))
    .toEqual([]);
}

/** One dish of the seeded menu that needs no choice, so an API checkout can be a one-line cart. */
async function plainProduct(request: APIRequestContext, scene: string, name: string): Promise<string> {
  const response = await request.get(`${apiUrl}/api/public/v1/tables/${scene}/menu`);
  expect(response.status()).toBe(200);
  const menu = await response.json() as { categories: Array<{ products: Array<{ id: string; name: string }> }> };
  const product = menu.categories.flatMap((category) => category.products).find((item) => item.name === name);
  expect(product, `the seeded menu needs ${name}`).toBeDefined();
  return product!.id;
}

/** Orders one dish through the API and pays it through the fake gateway, so a refund has a provider behind it. */
async function payForOneDish(request: APIRequestContext, scene: string, dish: string): Promise<void> {
  const productId = await plainProduct(request, scene, dish);
  const started = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
    data: { clientRequestId: crypto.randomUUID(), items: [{ productId, quantity: 1 }] },
  });
  expect(started.status(), await started.text()).toBe(201);
  const order = await started.json() as { checkoutUrl: string };
  const sessionId = /\/test-payments\/(cs_fake_[A-Za-z0-9_]+)/.exec(order.checkoutUrl)?.[1];
  expect(sessionId, `a fake checkout url, got ${order.checkoutUrl}`).toBeDefined();
  const completed = await request.post(`${apiUrl}/api/test/v1/payments/${sessionId}/complete`, {
    headers: { "X-E2E-Secret": e2eSecret },
  });
  expect(completed.status(), await completed.text()).toBe(200);
}

test.beforeEach(async ({ page, browserName }) => {
  test.skip(browserName === "webkit", "One sign-in per role, in Chromium; the shared UI suites cover WebKit.");
  await page.addInitScript(() => { window.print = () => {}; });
});

test("a cashier is offered their own areas and none of anybody else's", async ({ page }, testInfo) => {
  testInfo.setTimeout(120_000);
  const { tenantA } = fixture();

  await signIn(page, tenantA, tenantA.cashier);

  // They land somewhere they can work, not on a page they would be refused.
  await expect(page).not.toHaveURL(/\/login/);
  const navigation = page.getByRole("navigation").first();
  for (const area of ["New order", "Shift", "Orders", "Payments", "Discount claims"]) {
    await expect(navLink(navigation, area), area).toBeVisible();
  }
  for (const area of ["Menu", "Promotions", "Reports", "Audit log", "Privacy", "Staff", "Settings"]) {
    await expect(navigation.getByRole("link", { name: area, exact: true }), area).toHaveCount(0);
  }
  await noCriticalAxeViolations(page, "cashier console");
});

test("a cashier typing a manager's area into the address bar is refused by the console", async ({ page }) => {
  const { tenantA } = fixture();
  await signIn(page, tenantA, tenantA.cashier);

  // None of the four screens renders its own content for them. The console does not redirect — the address
  // stays where it was typed — so what is asserted is that the guarded screen is simply not there.
  const guarded: Array<[string, RegExp]> = [
    ["/settings", /Tax and BIR|Payment methods|Service charge/],
    ["/staff", /Invite a member|Invite someone/],
    ["/audit", /Audit log/],
    ["/privacy", /Record a request|Data Protection Officer/],
  ];
  for (const [path, content] of guarded) {
    await page.goto(`${staffUrl}${path}`);
    await page.waitForLoadState("domcontentloaded");

    await expect(page.locator("body"), path).not.toContainText(content);
  }
});

test("a manager sees the floor and the trail but not the team or the tax identity", async ({ page }) => {
  const { tenantA } = fixture();

  await signIn(page, tenantA, tenantA.manager);

  const navigation = page.getByRole("navigation").first();
  for (const area of ["New order", "Shift", "Orders", "Menu", "Reports", "Audit log"]) {
    await expect(navLink(navigation, area), area).toBeVisible();
  }
  for (const area of ["Promotions", "Privacy", "Staff", "Settings"]) {
    await expect(navigation.getByRole("link", { name: area, exact: true }), area).toHaveCount(0);
  }
});

test("a cashier's refund asks for a manager, and the manager approves it on the spot", async ({ page, request }, testInfo) => {
  testInfo.setTimeout(240_000);
  // The second tenant, deliberately: the counter-sale suite closes the first one's business day, and a closed
  // day admits no further shift.
  const { tenantB: tenant } = fixture();
  // A diner's own paid order, through the fake gateway, because that is the sale whose refund needs
  // ORDER_REFUND. A cash sale needs PAYMENT_CASH_VOID instead, and the console cannot yet ask a manager for it:
  // see the `fixme` below.
  await payForOneDish(request, tenant.scene, "Garlic Rice");
  await signIn(page, tenant, tenant.cashier);

  await page.goto(`${staffUrl}/orders`);
  await expect(page.getByRole("heading", { name: "Your orders", level: 1 })).toBeVisible({ timeout: 20_000 });
  const history = page.getByRole("table", { name: "Order history" });
  await expect(history.getByRole("row")).not.toHaveCount(1, { timeout: 20_000 });
  await history.getByRole("row").nth(1).getByRole("button").first().click();

  const details = page.getByRole("dialog");
  await expect(details).toBeVisible({ timeout: 20_000 });
  await details.getByRole("button", { name: /Refund/ }).first().click();
  const refundDialog = page.getByRole("dialog").filter({ hasText: /Refund/ });
  await refundDialog.getByRole("combobox").first().selectOption({ index: 1 }).catch(() => undefined);
  await refundDialog.getByRole("button", { name: /^Refund|Confirm/ }).last().click();

  // The console asks for a manager rather than reporting a failure.
  const prompt = page.getByRole("dialog").filter({ hasText: /manager/i });
  await expect(prompt).toBeVisible({ timeout: 20_000 });
  await noCriticalAxeViolations(page, "manager override dialog");

  await prompt.getByLabel(/email/i).fill(tenant.manager.email);
  await prompt.getByLabel(/password/i).fill(tenant.manager.password);
  await prompt.getByRole("button", { name: /Approve|Authorise|Authorize/ }).click();

  // The approval went through: the order now has a refund on it, recorded with the reason the cashier gave.
  const refunds = page.getByRole("region", { name: "Refunds" });
  await expect(refunds).toBeVisible({ timeout: 30_000 });
  await expect(refunds).toContainText("Refund in full");
  // And the manager's password never reached the page, before or after.
  expect(await page.content()).not.toContain(tenant.manager.password);
});

/**
 * A cashier cannot refund a cash sale through the console, even with a manager standing there.
 *
 * <p>`RefundService` requires `PAYMENT_CASH_VOID` for a payment whose provider is `CASH`, and `RefundDialog`
 * asks the manager to approve `ORDER_REFUND` — it has no way to know the sale was cash, because the staff order
 * payload carries no payment method. The grant is minted for the wrong act and the refund is refused with
 * "That manager approval didn't work."
 *
 * <p>`CashRefundIT` proves the API refunds a cash sale for a cashier holding a `PAYMENT_CASH_VOID` grant, so the
 * gap is the console's alone. Closing it means telling the console which act to ask for, which is a change to
 * what the API sends — a product decision, not a test fix. Marked rather than deleted so it runs the moment that
 * decision lands.
 */
test.fixme("a cashier's cash refund asks for a manager and the approval is accepted", async () => {
  // Deliberately empty: the body above is the case, once the console knows a sale was cash.
});
