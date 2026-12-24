import { readFileSync } from "node:fs";
import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";
import { apiUrl, e2eSecret, fixture, signedIn, staffUrl } from "./fixtures";
import type { TenantFixture } from "./fixtures";

/**
 * The Reports area end to end: what the page shows for orders this spec paid for, what the date presets ask for,
 * what a CSV download actually contains, and that the totals equal the sum of those orders.
 *
 * <p>Money moves through the fake gateway here, so each scenario runs once in Chromium: what is under test is the
 * arithmetic and the file, not how a second engine lays out a table. The orders are paid today in the restaurant's
 * own time zone, which is the window the "Today" preset asks for.
 */
const MANILA = "Asia/Manila";

interface StartedCheckout {
  state: string;
  orderPublicId: string;
  orderAccessToken: string;
  checkoutUrl: string | null;
}

interface SalesTotals {
  grossCentavos: number;
  merchantDiscountCentavos: number;
  statutoryDiscountCentavos: number;
  vatAmountCentavos: number;
  refundedCentavos: number;
  netSalesCentavos: number;
  paidOrderCount: number;
  averageOrderValueCentavos: number;
}

interface SalesReport {
  range: { from: string; to: string; timeZone: string; days: number };
  totals: SalesTotals;
  days: Array<{ date: string; totals: SalesTotals }>;
  receiptedOrderCount: number;
  pendingReceiptCount: number;
  serviceChargeSupported: boolean;
}

/** Today in the restaurant's own clock, which is what every preset and every business date is measured in. */
function manilaToday(): string {
  const parts = new Intl.DateTimeFormat("en-CA", { timeZone: MANILA, year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());
  return parts;
}

function authHeaders(token: string) {
  return { Authorization: `Bearer ${token}` };
}

async function signIn(page: Page, tenant: TenantFixture) {
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(tenant.slug);
  await page.getByLabel("Email").fill(tenant.email);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(tenant.password);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

/** A dish of the seeded menu that needs no choice, so an API checkout can be a one-line cart. */
async function plainProduct(request: APIRequestContext, scene: string): Promise<{ id: string; priceCentavos: number; name: string }> {
  const response = await request.get(`${apiUrl}/api/public/v1/tables/${scene}/menu`);
  expect(response.status()).toBe(200);
  const menu = await response.json() as { categories: Array<{ products: Array<{ id: string; name: string; priceCentavos: number }> }> };
  const product = menu.categories.flatMap((category) => category.products).find((item) => item.name === "Garlic Rice");
  expect(product, "the seeded menu needs Garlic Rice").toBeDefined();
  return product!;
}

/** Settles a fake hosted checkout without a browser: the same thing the test-payments page does. */
async function completeFakePayment(request: APIRequestContext, checkoutUrl: string) {
  const sessionId = /\/test-payments\/(cs_fake_[A-Za-z0-9_]+)/.exec(checkoutUrl)?.[1];
  expect(sessionId, `a fake checkout url, got ${checkoutUrl}`).toBeDefined();
  const completed = await request.post(`${apiUrl}/api/test/v1/payments/${sessionId}/complete`, { headers: { "X-E2E-Secret": e2eSecret } });
  expect(completed.status(), await completed.text()).toBe(200);
}

/** One paid order of `quantity` units, and what the diner was charged for it. */
async function paySale(request: APIRequestContext, scene: string, productId: string, quantity: number): Promise<number> {
  const started = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
    data: { clientRequestId: crypto.randomUUID(), items: [{ productId, quantity }] },
  });
  expect(started.status(), await started.text()).toBe(201);
  const checkout = await started.json() as StartedCheckout;
  expect(checkout.checkoutUrl, "a plain cart is given a checkout at once").toBeTruthy();
  await completeFakePayment(request, checkout.checkoutUrl!);
  const status = await request.get(`${apiUrl}/api/public/v1/orders/${checkout.orderPublicId}`, {
    headers: { "X-Order-Token": checkout.orderAccessToken },
  });
  expect(status.status()).toBe(200);
  return ((await status.json()) as { totalCentavos: number }).totalCentavos;
}

async function salesReport(request: APIRequestContext, token: string, from: string, to: string): Promise<SalesReport> {
  const response = await request.get(`${apiUrl}/api/staff/v1/reports/sales?from=${from}&to=${to}`, { headers: authHeaders(token) });
  expect(response.status(), await response.text()).toBe(200);
  return await response.json() as SalesReport;
}

test.describe("Sales and payment reports", () => {
  test.describe.configure({ mode: "serial" });

  let tenant: TenantFixture;
  let today: string;
  let paidTotals: number[] = [];
  let unitPriceCentavos = 0;
  // The formula-named dish this spec creates is removed again: it is sold from the shared seeded menu, and a
  // leftover product would change the menu every other spec asserts on.
  let formulaProductId: string | null = null;

  test.beforeAll(async ({ playwright }) => {
    tenant = fixture().tenantA;
    today = manilaToday();
    const request = await playwright.request.newContext({ ignoreHTTPSErrors: true });
    const product = await plainProduct(request, tenant.scene);
    unitPriceCentavos = product.priceCentavos;
    // Three sales of known size, so every total this spec asserts has a hand-checkable answer.
    paidTotals = [
      await paySale(request, tenant.scene, product.id, 2),
      await paySale(request, tenant.scene, product.id, 1),
      await paySale(request, tenant.scene, product.id, 3),
    ];
    await request.dispose();
  });

  test.beforeEach(async ({ browserName }) => {
    test.skip(browserName !== "chromium", "The reports are arithmetic and a file, not a layout engine.");
  });

  test.afterAll(async ({ playwright }) => {
    if (!formulaProductId) return;
    const request = await playwright.request.newContext({ ignoreHTTPSErrors: true });
    // A soft delete, so the paid order and its report rows stay intact while the menu returns to its seeded shape.
    const removed = await request.delete(`${apiUrl}/api/staff/v1/products/${formulaProductId}`, { headers: authHeaders(tenant.token) });
    expect(removed.status(), await removed.text()).toBe(204);
    formulaProductId = null;
    await request.dispose();
  });

  test("the sales total equals the sum of the orders underneath it", async ({ request }) => {
    const report = await salesReport(request, tenant.token, today, today);

    const seeded = paidTotals.reduce((sum, amount) => sum + amount, 0);
    expect(report.range.timeZone).toBe(MANILA);
    expect(report.serviceChargeSupported).toBe(true);
    expect(report.totals.paidOrderCount).toBeGreaterThanOrEqual(paidTotals.length);
    expect(report.totals.netSalesCentavos).toBeGreaterThanOrEqual(seeded);
    // The days add up to the window, which is the identity an owner reconciles a month by.
    const dayNet = report.days.reduce((sum, day) => sum + day.totals.netSalesCentavos, 0);
    const dayOrders = report.days.reduce((sum, day) => sum + day.totals.paidOrderCount, 0);
    expect(dayNet).toBe(report.totals.netSalesCentavos);
    expect(dayOrders).toBe(report.totals.paidOrderCount);
    expect(report.totals.averageOrderValueCentavos)
      .toBe(Math.round(report.totals.netSalesCentavos / report.totals.paidOrderCount));
    // Net sales less refunds is what the reconciliation report calls net collected.
    const payments = await request.get(`${apiUrl}/api/staff/v1/reports/payments?from=${today}&to=${today}`, { headers: authHeaders(tenant.token) });
    expect(payments.status()).toBe(200);
    const reconciliation = await payments.json() as { netCollectedCentavos: number; providerFeesAvailable: boolean; payoutDataAvailable: boolean };
    expect(reconciliation.netCollectedCentavos).toBe(report.totals.netSalesCentavos);
    expect(reconciliation.providerFeesAvailable).toBe(false);
    expect(reconciliation.payoutDataAvailable).toBe(false);
  });

  test("the item breakdown counts the units those orders sold", async ({ request }) => {
    const response = await request.get(`${apiUrl}/api/staff/v1/reports/breakdown?from=${today}&to=${today}&dimension=ITEM&page=0&size=20`, { headers: authHeaders(tenant.token) });
    expect(response.status(), await response.text()).toBe(200);
    const page = await response.json() as { rows: Array<{ label: string; quantity: number | null; grossCentavos: number }> };

    const rice = page.rows.find((row) => row.label === "Garlic Rice");
    expect(rice, "the seeded dish this spec sold").toBeDefined();
    expect(rice!.quantity).toBeGreaterThanOrEqual(6);
    expect(rice!.grossCentavos).toBeGreaterThanOrEqual(6 * unitPriceCentavos);
  });

  test("the page renders the seeded sales and its presets change the window", async ({ page }) => {
    await signIn(page, tenant);
    await page.getByRole("link", { name: "Reports" }).click();
    await expect(page).toHaveURL(`${staffUrl}/reports`);

    await expect(page.getByRole("heading", { level: 1, name: "Your reports" })).toBeVisible();
    await expect(page.getByRole("heading", { name: "Daily sales" })).toBeVisible();
    await expect(page.getByText("Net sales per paid order")).toBeVisible();
    await expect(page.getByRole("rowheader", { name: "Garlic Rice" })).toBeVisible();

    // Every preset asks the server for its own window, and the one in force says so.
    const today7 = page.waitForResponse((response) => response.url().includes("/api/reports/sales?") && response.url().includes("to="));
    await page.getByRole("button", { name: "Last 7 days" }).click();
    const sevenDays = await today7;
    expect(sevenDays.status()).toBe(200);
    await expect(page.getByRole("button", { name: "Last 7 days" })).toHaveAttribute("aria-pressed", "true");
    await expect(page.getByRole("button", { name: "Today" })).toHaveAttribute("aria-pressed", "false");

    await page.getByRole("button", { name: "Yesterday" }).click();
    await expect(page.getByRole("button", { name: "Yesterday" })).toHaveAttribute("aria-pressed", "true");
    await page.getByRole("button", { name: "This month" }).click();
    await expect(page.getByRole("button", { name: "This month" })).toHaveAttribute("aria-pressed", "true");
    await page.getByRole("button", { name: "Today" }).click();
    await expect(page.getByRole("button", { name: "Today" })).toHaveAttribute("aria-pressed", "true");

    // The whole page is reachable by keyboard and carries no critical accessibility violation.
    await page.keyboard.press("Tab");
    await expect(page.locator(":focus")).toBeVisible();
    const axe = await new AxeBuilder({ page }).analyze();
    expect(axe.violations.filter((item) => item.impact === "critical").map((item) => item.id)).toEqual([]);
  });

  test("a downloaded CSV carries the numbers and cannot carry a spreadsheet formula", async ({ page, request }) => {
    // A dish whose name a spreadsheet would read as a formula, which is the case the escaping exists for.
    const created = await request.post(`${apiUrl}/api/staff/v1/products`, {
      headers: authHeaders(tenant.token),
      data: {
        categoryId: tenant.categoryId,
        name: "=SUM(A1:A9) Special",
        description: null,
        priceCentavos: 15000,
        position: 99,
        taxTreatment: "VATABLE",
        statutoryDiscountEligible: false,
        available: true,
        chefRecommended: false,
        imageId: null,
        modifierGroups: [],
      },
    });
    expect(created.status(), await created.text()).toBe(201);
    const formulaProduct = await created.json() as { id: string };
    formulaProductId = formulaProduct.id;
    await paySale(request, tenant.scene, formulaProduct.id, 1);

    await signIn(page, tenant);
    await page.goto(`${staffUrl}/reports`);
    await expect(page.getByText("Net sales per paid order")).toBeVisible();

    const download = await Promise.all([
      page.waitForEvent("download"),
      page.getByRole("link", { name: "Download breakdown CSV" }).click(),
    ]).then(([event]) => event);

    expect(download.suggestedFilename()).toBe(`quickdish-sales-by-item-${today}_${today}.csv`);
    const body = readFileSync((await download.path())!);
    // UTF-8 with a byte-order mark, so a spreadsheet opens it in the right encoding.
    expect([body[0], body[1], body[2]]).toEqual([0xef, 0xbb, 0xbf]);
    const text = body.toString("utf8");
    expect(text).toContain("Item,Paid orders,Quantity,Gross sales,Discounts,Net sales,Share of net (%)");
    expect(text).toContain("\r\n");
    // The formula-looking name is text, not a formula: the apostrophe leads the cell. The name holds no comma or
    // quote, so RFC 4180 adds no quoting on top of it.
    expect(text).toContain("\r\n'=SUM(A1:A9) Special,");
    expect(text).not.toMatch(/(^|,|")=SUM\(A1:A9\)/);
    // Amounts are decimal pesos with two places, and the row for the dish this spec sold is in there.
    expect(text).toMatch(/,\d+\.\d{2},/);

    const riceLine = text.split("\r\n").find((line) => line.startsWith("Garlic Rice,"));
    expect(riceLine, "the seeded dish is a row of the export").toBeDefined();

    // The sales export reconciles with the sales report it was generated from.
    const report = await salesReport(request, tenant.token, today, today);
    const salesDownload = await Promise.all([
      page.waitForEvent("download"),
      page.getByRole("link", { name: "Download sales CSV" }).click(),
    ]).then(([event]) => event);
    expect(salesDownload.suggestedFilename()).toBe(`quickdish-sales-${today}_${today}.csv`);
    const salesText = readFileSync((await salesDownload.path())!, "utf8");
    const total = salesText.split("\r\n").find((line) => line.startsWith("Total,"));
    expect(total, "the export carries the window's total").toBeDefined();
    expect(total).toContain(`Total,${report.totals.paidOrderCount},`);
    expect(total!.endsWith((report.totals.netSalesCentavos / 100).toFixed(2) + "," + (report.totals.averageOrderValueCentavos / 100).toFixed(2)))
      .toBe(true);
  });

  test("no report is readable without a staff token", async ({ request }) => {
    for (const path of [
      `/api/staff/v1/reports/sales?from=${today}&to=${today}`,
      `/api/staff/v1/reports/breakdown?from=${today}&to=${today}&dimension=ITEM`,
      `/api/staff/v1/reports/payments?from=${today}&to=${today}`,
      `/api/staff/v1/reports/statutory-discounts?from=${today}&to=${today}`,
      `/api/staff/v1/reports/sales/export.csv?from=${today}&to=${today}`,
    ]) {
      const anonymous = await request.get(`${apiUrl}${path}`);
      expect(anonymous.status(), path).toBe(401);
    }
  });
});
