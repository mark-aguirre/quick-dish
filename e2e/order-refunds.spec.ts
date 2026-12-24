import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import type { APIRequestContext, Browser, BrowserContext, Page } from "@playwright/test";
import { apiUrl, customerUrl, e2eSecret, fixture, secretCanaries, signedIn, staffUrl } from "./fixtures";

/**
 * Refunding, cancelling and what each person then sees. Every refund here goes through the fake gateway, which the
 * e2e stack runs with its default outcome (`succeeded`) and no claim link; the two scenarios that need the waiting
 * state or a claim link are gated on the stack being configured for them, because the outcome is a property of the
 * running API rather than of one request.
 */
const pendingRefunds = process.env.QUICKDISH_PAYMENT_FAKE_REFUND_OUTCOME === "pending";
const claimLinks = process.env.QUICKDISH_PAYMENT_FAKE_REFUND_CLAIM_LINK === "true";

/** Orders a dish, pays it through the fake checkout, and returns the order number the diner can see. */
async function payForAnOrder(page: Page): Promise<string> {
  const { tenantA } = fixture();
  await page.goto(`${customerUrl}/t/${tenantA.scene}`);
  await page.getByRole("button", { name: /^Mains/ }).click();
  await page.getByRole("button", { name: "Choose options for Chicken Adobo" }).click();
  await page.getByLabel("Steamed rice").check();
  await page.getByRole("button", { name: /Add to order/ }).click();
  await page.getByRole("button", { name: "View order" }).click();
  await page.getByRole("link", { name: /Checkout/ }).click();
  await page.getByRole("button", { name: /Pay/ }).click();
  await expect(page).toHaveURL(/\/test-payments\/cs_fake_/);
  await page.getByRole("button", { name: "Complete payment" }).click();
  await expect(page).toHaveURL(/\/order\/[0-9a-f-]+\/return$/);
  const label = await page.locator("p").filter({ hasText: /^Order / }).first().textContent();
  expect(label).toMatch(/^Order \d{8}-\d{4}$/);
  return label!.replace(/^Order /, "");
}

/**
 * One signed-in browser context. Both staff pages share it, because a page opened with `browser.newPage()` gets a
 * context of its own and would arrive at the console unauthenticated - and because axe refuses a page that was not
 * opened from a context.
 */
async function signedInStaff(browser: Browser): Promise<{ context: BrowserContext; staff: Page }> {
  const context = await browser.newContext({ baseURL: staffUrl, ignoreHTTPSErrors: true });
  const staff = await context.newPage();
  await signIn(staff);
  return { context, staff };
}

async function signIn(page: Page): Promise<void> {
  const { tenantA } = fixture();
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(tenantA.slug);
  await page.getByLabel("Email").fill(tenantA.email);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(tenantA.password);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

/** Opens one order's details from the Orders screen. */
async function openOrder(staff: Page, orderNumber: string) {
  await staff.goto(`${staffUrl}/orders`);
  await staff.getByRole("searchbox", { name: "Search orders" }).fill(orderNumber);
  await expect(staff.getByRole("button", { name: `View order ${orderNumber}` })).toBeVisible({ timeout: 15_000 });
  await staff.getByRole("button", { name: `View order ${orderNumber}` }).click();
  const dialog = staff.getByRole("dialog");
  await expect(dialog.getByRole("heading", { name: `Order ${orderNumber}` })).toBeVisible();
  return dialog;
}

/**
 * Axe over one part of the console. The refund dialog is held to critical *and* serious, which is what section
 * 10.4 asks of it; the order dialog around it is held to the critical bar the rest of the suite uses, because its
 * summary labels and timestamps carry the console''s existing grey on white and failing on that here would be a
 * finding about a colour token rather than about refunds.
 */
async function noAxeViolations(page: Page, selector: string, label: string, alsoSerious: boolean): Promise<void> {
  const result = await new AxeBuilder({ page }).include(selector).analyze();
  const failing = result.violations.filter((item) =>
    item.impact === "critical" || (alsoSerious && item.impact === "serious"));
  expect(failing.flatMap((item) => item.nodes.map((node) =>
    `${label}: ${item.id}: ${node.target.join(" ")}`))).toEqual([]);
}

/** One order as the API reports it to an administrator. */
async function staffOrder(request: APIRequestContext, orderNumber: string) {
  const { tenantA } = fixture();
  // The diner's page shows the order number as soon as the payment returns, and the staff list reads its own
  // projection, so the two can be a moment apart. Polling removes that race without weakening the assertion: the
  // order has to appear, and the failure names what the list did hold.
  let summary: { id: string; orderNumber: string; version: number } | undefined;
  await expect.poll(async () => {
    const list = await request.get(`${apiUrl}/api/staff/v1/orders?query=${orderNumber}`, {
      headers: { Authorization: `Bearer ${tenantA.token}` },
    });
    expect(list.status()).toBe(200);
    const page = await list.json() as { items: Array<{ id: string; orderNumber: string; version: number }> };
    summary = page.items.find((item) => item.orderNumber === orderNumber);
    return summary ? orderNumber : page.items.map((item) => item.orderNumber).join(", ");
  }, { message: `order ${orderNumber} in the staff list`, timeout: 15_000 }).toBe(orderNumber);
  const detail = await request.get(`${apiUrl}/api/staff/v1/orders/${summary!.id}`, {
    headers: { Authorization: `Bearer ${tenantA.token}` },
  });
  expect(detail.status()).toBe(200);
  return await detail.json() as {
    id: string;
    version: number;
    status: string;
    refundableCentavos?: number;
    refundedCentavos?: number;
    refunds: Array<{ status: string; amountCentavos: number; claimLink: string | null }>;
    items: Array<{ orderItemId: string; name: string; refundableQuantity: number; cancelledQuantity: number }>;
  };
}

// 1. A diner scans, orders, pays, and the ticket reaches the kitchen board.
test("a paid order reaches the kitchen board", async ({ page, browser }) => {
  const orderNumber = await payForAnOrder(page);

  const { context, staff } = await signedInStaff(browser);
  await staff.goto(`${staffUrl}/kitchen`);

  await expect(staff.getByRole("article", { name: `Order #${orderNumber}` })).toBeVisible({ timeout: 15_000 });
  await context.close();
});

// 2. An administrator refunds one line with a reason; the diner sees it and the ticket shows the cancelled unit.
test("a line refund reaches the diner's page and the kitchen ticket", async ({ page, browser }, testInfo) => {
  // A diner's checkout, a staff sign-in, the kitchen board and the refund dialog, in three pages of two
  // contexts. The default per-test budget is for one screen, and WebKit does not finish this one inside it.
  testInfo.setTimeout(120_000);
  const orderNumber = await payForAnOrder(page);
  const { context, staff } = await signedInStaff(browser);
  const kitchen = await context.newPage();
  await kitchen.goto(`${staffUrl}/kitchen`);
  const ticket = kitchen.getByRole("article", { name: `Order #${orderNumber}` });
  await expect(ticket).toBeVisible({ timeout: 15_000 });

  const details = await openOrder(staff, orderNumber);
  await details.getByRole("button", { name: "Refund…" }).click();
  const refund = staff.getByRole("dialog").filter({ hasText: "Refund this order" });
  await expect(refund.getByRole("heading", { name: "Refund this order" })).toBeVisible();
  await refund.getByRole("radio", { name: "Refund items" }).click();
  await refund.getByRole("button", { name: "One more Chicken Adobo" }).click();
  await refund.getByLabel("Reason").selectOption("ITEM_UNAVAILABLE");
  // The console's own result notice is replaced by the refreshed order a moment later, so what is asserted here
  // is the answer the API gave; what the console shows is asserted in the dialog scenario below.
  const posted = staff.waitForResponse((response) =>
    response.url().includes("/api/orders/") && response.url().endsWith("/refunds"));
  await refund.getByRole("button", { name: /^Refund ₱/ }).click();
  expect((await posted).status()).toBe(201);

  // The diner's own page says what came back.
  await page.reload();
  await expect(page.getByRole("region", { name: /refunded/i })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText("1 cancelled")).toBeVisible();

  // The kitchen ticket shows the cancelled unit after the order-amended refetch, and no money at all.
  await expect(ticket.getByText("(1 cancelled)")).toBeVisible({ timeout: 15_000 });
  await expect(ticket).not.toContainText("₱");
  await expect(ticket).not.toContainText(/refund/i);

  await context.close();
});

// 3. A paid order is cancelled: the board drops the ticket live, the diner sees the full refund and the public
//    reason, and the Payments screen shows the refunded total and net collected.
test("cancelling a paid order drops the ticket, refunds in full and nets the payment", async ({ page, browser }, testInfo) => {
  // The same journey as the line refund, and the Payments screen after it.
  testInfo.setTimeout(120_000);
  const orderNumber = await payForAnOrder(page);
  const { context, staff } = await signedInStaff(browser);
  const kitchen = await context.newPage();
  await kitchen.goto(`${staffUrl}/kitchen`);
  const ticket = kitchen.getByRole("article", { name: `Order #${orderNumber}` });
  await expect(ticket).toBeVisible({ timeout: 15_000 });

  const details = await openOrder(staff, orderNumber);
  await details.getByRole("button", { name: "Cancel order" }).click();
  const cancel = staff.getByRole("dialog").filter({ hasText: "Cancel this order" });
  await cancel.getByLabel("Reason").selectOption("ITEM_UNAVAILABLE");
  await cancel.getByRole("button", { name: /^Cancel order and refund ₱/ }).click();

  await expect(cancel).toContainText("Order cancelled", { timeout: 15_000 });
  // The result is announced, not only drawn.
  await expect(cancel.locator('[role="status"]')).toContainText("Order cancelled");

  // The board drops the ticket live, without a reload.
  await expect(ticket).toHaveCount(0, { timeout: 20_000 });

  // The diner's page says the order was cancelled, what came back, and the restaurant's own public reason.
  await page.reload();
  await expect(page.getByRole("heading", { name: "Order cancelled" })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText("The restaurant cancelled this order. Nothing more will be prepared.")).toBeVisible();
  await expect(page.getByText("An item wasn't available.")).toBeVisible();
  await expect(page.getByRole("region", { name: /Refunded/ })).toBeVisible();

  // The Payments screen nets what was really collected.
  await staff.goto(`${staffUrl}/payments`);
  const cards = staff.getByRole("region", { name: "Payment summary" });
  await expect(cards).toBeVisible({ timeout: 15_000 });
  await expect(cards).toContainText("Net collected");
  await expect(staff.getByRole("list", { name: "Payment transactions" })).toContainText("Refunded");

  await context.close();
});

// 4. An unpaid order is cancelled and a later checkout with the same request key is refused.
test("cancelling an unpaid order closes its checkout and refuses a later replay", async ({ page, browser, request }) => {
  const { tenantA } = fixture();
  await page.goto(`${customerUrl}/t/${tenantA.scene}`);
  await page.getByRole("button", { name: /^Mains/ }).click();
  await page.getByRole("button", { name: "Choose options for Chicken Adobo" }).click();
  await page.getByLabel("Steamed rice").check();
  await page.getByRole("button", { name: /Add to order/ }).click();
  await page.getByRole("button", { name: "View order" }).click();
  await page.getByRole("link", { name: /Checkout/ }).click();
  await page.getByRole("button", { name: /Pay/ }).click();
  await expect(page).toHaveURL(/\/test-payments\/cs_fake_/);

  const { context, staff } = await signedInStaff(browser);
  await staff.goto(`${staffUrl}/orders`);
  const pending = staff.getByRole("row").filter({ hasText: "Awaiting payment" }).first();
  await expect(pending).toBeVisible({ timeout: 15_000 });
  const orderNumber = (await pending.getByRole("cell").first().textContent())?.trim();
  expect(orderNumber).toMatch(/^\d{8}-\d{4}$/);

  const details = await openOrder(staff, orderNumber!);
  await details.getByRole("button", { name: "Cancel order" }).click();
  const cancel = staff.getByRole("dialog").filter({ hasText: "Cancel this order" });
  await cancel.getByLabel("Reason").selectOption("CUSTOMER_CANCELLED");
  const confirmCancel = cancel.getByRole("button", { name: "Cancel order", exact: true });
  await expect(confirmCancel).toBeEnabled();
  await confirmCancel.click();
  await expect(cancel.locator('[role="status"]')).toContainText("Order cancelled", { timeout: 15_000 });
  // The console has done its part, so the context goes before the API assertions: a context still recording a
  // trace while the request fixture is also writing one is what makes Playwright trip over its own artefacts.
  await context.close();

  // The order is cancelled and nothing was refunded: there was nothing to refund.
  const order = await staffOrder(request, orderNumber!);
  expect(order.status).toBe("CANCELLED");
  expect(order.refunds).toEqual([]);
  expect(order.refundableCentavos).toBe(0);

  // Paying the closed session now does nothing to the cancelled order.
  await page.getByRole("button", { name: "Complete payment" }).click();
  const after = await staffOrder(request, orderNumber!);
  expect(after.status).toBe("CANCELLED");
});

// The over-refund rejection, where the rule lives: the API refuses more than what is left.
test("the API refuses more than an order has left to refund", async ({ page, request }) => {
  const { tenantA } = fixture();
  const orderNumber = await payForAnOrder(page);
  const order = await staffOrder(request, orderNumber);
  expect(order.refundableCentavos).toBeGreaterThan(0);

  const tooMuch = await request.post(`${apiUrl}/api/staff/v1/orders/${order.id}/refunds`, {
    headers: { Authorization: `Bearer ${tenantA.token}`, "Content-Type": "application/json" },
    data: {
      clientRequestId: crypto.randomUUID(),
      expectedVersion: order.version,
      reasonCode: "PRICE_DISPUTE",
      mode: "AMOUNT",
      amountCentavos: order.refundableCentavos! + 100,
    },
  });

  expect(tooMuch.status()).toBe(409);
  const problem = await tooMuch.json() as { type: string; detail: string };
  expect(problem.type).toBe("urn:quickdish:problem:refund-exceeds-refundable");
  expect(problem.detail).toContain("You can only refund up to");
  // Nothing was written and nothing was sent.
  expect((await staffOrder(request, orderNumber)).refunds).toEqual([]);
});

// 7. A cook sees the cancelled units and no money anywhere.
test("the kitchen payload carries the cancelled units and no refund money", async ({ page, request }) => {
  const { tenantA } = fixture();
  const orderNumber = await payForAnOrder(page);
  const order = await staffOrder(request, orderNumber);
  const line = order.items[0];

  const refund = await request.post(`${apiUrl}/api/staff/v1/orders/${order.id}/refunds`, {
    headers: { Authorization: `Bearer ${tenantA.token}`, "Content-Type": "application/json" },
    data: {
      clientRequestId: crypto.randomUUID(),
      expectedVersion: order.version,
      reasonCode: "ITEM_UNAVAILABLE",
      mode: "LINES",
      lines: [{ orderItemId: line.orderItemId, quantity: 1 }],
    },
  });
  expect(refund.status()).toBeGreaterThanOrEqual(200);
  expect(refund.status()).toBeLessThan(300);

  const board = await request.get(`${apiUrl}/api/staff/v1/kitchen/orders`, {
    headers: { Authorization: `Bearer ${tenantA.token}` },
  });
  expect(board.status()).toBe(200);
  const body = await board.text();
  const parsed = JSON.parse(body) as {
    orders: Array<{ orderNumber: string; items: Array<{ name: string; cancelledQuantity: number }> }>;
  };
  const ticket = parsed.orders.find((entry) => entry.orderNumber === orderNumber);
  expect(ticket, "the cook still sees the ticket").toBeTruthy();
  expect(ticket!.items.some((item) => item.cancelledQuantity > 0)).toBe(true);

  // A kitchen ticket carries no money of any kind.
  for (const field of ["refundState", "refundedCentavos", "refundableCentavos", "refundPendingCentavos",
    "refunds", "lastAction"]) {
    expect(body, `${field} is absent from the kitchen board`).not.toContain(`"${field}"`);
  }
  for (const secret of secretCanaries()) expect(body).not.toContain(secret);
});

// 8. The refund dialog is accessible and its notices are live regions.
test("the refund dialog passes axe and announces its result", async ({ page, browser }) => {
  const orderNumber = await payForAnOrder(page);
  const { context, staff } = await signedInStaff(browser);

  const details = await openOrder(staff, orderNumber);
  await noAxeViolations(staff, ".qo-detail", "order details", false);
  await details.getByRole("button", { name: "Refund…" }).click();
  const refund = staff.getByRole("dialog").filter({ hasText: "Refund this order" });
  await expect(refund).toBeVisible();
  await noAxeViolations(staff, ".qo-refund", "refund dialog", true);

  // The amount field states its own bounds, and confirm stays disabled until the request can mean something.
  await refund.getByRole("radio", { name: "Refund an amount" }).click();
  await expect(refund.getByText(/You can refund up to ₱/)).toBeVisible();
  await expect(refund.getByRole("button", { name: /^Refund ₱/ })).toBeDisabled();

  await refund.getByRole("radio", { name: "Refund in full" }).click();
  await refund.getByLabel("Reason").selectOption("KITCHEN_ERROR");
  await refund.getByRole("button", { name: /^Refund ₱/ }).click();

  // The result is announced rather than only drawn.
  const result = refund.locator('[role="status"]');
  await expect(result).toContainText(/Refund sent\.|confirming this refund/, { timeout: 15_000 });
  await noAxeViolations(staff, ".qo-refund", "refund result", true);

  await context.close();
});

// 5. The waiting state, which needs the stack's fake gateway configured to answer `pending`.
test("a pending refund is confirmed and then finished", async ({ page, browser, request }) => {
  test.skip(!pendingRefunds, "Set QUICKDISH_PAYMENT_FAKE_REFUND_OUTCOME=pending on the e2e stack to run this.");
  const { tenantA } = fixture();
  const orderNumber = await payForAnOrder(page);
  const { context, staff } = await signedInStaff(browser);

  const details = await openOrder(staff, orderNumber);
  await details.getByRole("button", { name: "Refund…" }).click();
  const refund = staff.getByRole("dialog").filter({ hasText: "Refund this order" });
  await refund.getByRole("radio", { name: "Refund an amount" }).click();
  await refund.getByLabel(/Amount to refund/).fill("1");
  await refund.getByLabel("Reason").selectOption("PRICE_DISPUTE");
  await refund.getByRole("button", { name: /^Refund ₱/ }).click();
  await expect(refund.locator('[role="status"]'))
    .toContainText("confirming this refund", { timeout: 15_000 });

  // Cancelling while it is pending drops the money leg and leaves the rest owed.
  const pending = await staffOrder(request, orderNumber);
  const cancel = await request.post(`${apiUrl}/api/staff/v1/orders/${pending.id}/cancel`, {
    headers: { Authorization: `Bearer ${tenantA.token}`, "Content-Type": "application/json" },
    data: { clientRequestId: crypto.randomUUID(), expectedVersion: pending.version, reasonCode: "KITCHEN_ERROR" },
  });
  expect(cancel.status()).toBe(202);
  const cancelled = await staffOrder(request, orderNumber);
  expect(cancelled.status).toBe("CANCELLED");
  expect(cancelled.refundableCentavos).toBeGreaterThan(0);
  expect(cancelled.refunds).toHaveLength(1);

  // Settling the pending refund through the test endpoint lets a FULL refund finish the money leg.
  const refundId = (await request.get(`${apiUrl}/api/staff/v1/orders/${cancelled.id}`, {
    headers: { Authorization: `Bearer ${tenantA.token}` },
  }).then(async (response) => await response.json() as { refunds: Array<{ id: string }> })).refunds[0].id;
  const settled = await request.post(`${apiUrl}/api/test/v1/refunds/${refundId}/complete`, {
    headers: { "X-E2E-Secret": e2eSecret },
  });
  expect(settled.status()).toBe(200);

  const owed = await staffOrder(request, orderNumber);
  const finish = await request.post(`${apiUrl}/api/staff/v1/orders/${owed.id}/refunds`, {
    headers: { Authorization: `Bearer ${tenantA.token}`, "Content-Type": "application/json" },
    data: {
      clientRequestId: crypto.randomUUID(),
      expectedVersion: owed.version,
      reasonCode: "KITCHEN_ERROR",
      mode: "FULL",
    },
  });
  expect(finish.status()).toBeLessThan(300);
  await context.close();
});

// 6. The claim link, which needs the stack's fake gateway configured to return one.
test("a claim link is shown to the administrator and to the diner", async ({ page, browser }) => {
  test.skip(!claimLinks, "Set QUICKDISH_PAYMENT_FAKE_REFUND_CLAIM_LINK=true on the e2e stack to run this.");
  const orderNumber = await payForAnOrder(page);
  const { context, staff } = await signedInStaff(browser);

  const details = await openOrder(staff, orderNumber);
  await details.getByRole("button", { name: "Refund…" }).click();
  const refund = staff.getByRole("dialog").filter({ hasText: "Refund this order" });
  await refund.getByLabel("Reason").selectOption("KITCHEN_ERROR");
  await refund.getByRole("button", { name: /^Refund ₱/ }).click();

  await expect(refund.getByRole("link", { name: "Open the claim link" })).toBeVisible({ timeout: 15_000 });
  await expect(refund.getByText(/It works for 3 days/)).toBeVisible();

  await page.reload();
  await expect(page.getByRole("link", { name: /Claim your .* refund/ })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText("Open this link and fill in where to send the money. The link works for 3 days."))
    .toBeVisible();

  await context.close();
});
