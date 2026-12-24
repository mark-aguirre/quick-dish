import AxeBuilder from "@axe-core/playwright";
import { expect, request as playwrightRequest, test } from "@playwright/test";
import type { APIRequestContext, Browser, BrowserContext, Page } from "@playwright/test";
import { apiUrl, customerUrl, e2eSecret, fixture, signedIn, staffUrl } from "./fixtures";
import type { TenantFixture } from "./fixtures";

/**
 * Receipts and the tax identity they print. Every scenario here moves real money through the fake gateway, so
 * each one runs once in Chromium: what is under test is the frozen document, not how a second engine lays it
 * out. The restaurant the Non-VAT scenario reconfigures is put back in afterAll, because the specs after this
 * one share it.
 */

const SENIOR_NAME = "E2E Receipt Senior";
const SENIOR_CLAIM = { type: "SENIOR_CITIZEN", consent: { noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0", acknowledged: true }, customerName: SENIOR_NAME, idType: "TEST_ID", idReference: "TEST-00004321" } as const;

/** The BIR identity the Non-VAT scenario types into the settings screen. */
const BIR = {
  registeredName: "QuickDish E2E Non-VAT Eatery Inc.",
  typedTin: "123-456-78",
  validTin: "123-456-789",
  printedTin: "123-456-789",
  businessAddress: "12 Mabini Street, Barangay Poblacion, Makati City",
  branchCode: "001",
  permit: "Permit to Use CAS No. E2E-000-0000-0000, issued 01 Jan 2026",
  invoiceSeries: "OR 000001 to 100000",
} as const;

interface ReceiptAmounts {
  grossCentavos: number;
  merchantDiscountCentavos: number;
  vatableSalesCentavos: number;
  vatAmountCentavos: number;
  vatExemptSalesCentavos: number;
  zeroRatedSalesCentavos: number;
  nonVatSalesCentavos: number;
  statutoryDiscountCentavos: number;
  totalDueCentavos: number;
  refundedCentavos: number;
  netOfRefundsCentavos: number;
}

interface ReceiptBody {
  receiptNumber: string;
  official: boolean;
  notice: string;
  restaurant: { registeredName: string; tin: string | null; birPermit: string | null; vatRegistration: "VAT_REGISTERED" | "NON_VAT" };
  payment: { method: string | null };
  amounts: ReceiptAmounts;
  statutoryDiscount: { type: string; status: string; maskedIdReference: string } | null;
  creditNotes: Array<{ creditNoteNumber: string; status: string; amountCentavos: number }>;
}

interface StartedCheckout {
  state: string;
  orderPublicId: string;
  orderAccessToken: string;
  checkoutUrl: string | null;
}

interface StaffOrderDetail {
  id: string;
  version: number;
  status: string;
  receiptNumber: string | null;
  refundableCentavos?: number;
  items: Array<{ orderItemId: string; name: string; refundableQuantity: number }>;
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

/**
 * One signed-in console context whose `window.print` does nothing. The console records a print before it
 * prints, so the recording is what this suite asserts; the browser's own print dialog would otherwise hold
 * the page open with nothing for the test to answer.
 */
async function signedInStaff(browser: Browser, tenant: TenantFixture): Promise<{ context: BrowserContext; staff: Page }> {
  const context = await browser.newContext({ baseURL: staffUrl, ignoreHTTPSErrors: true });
  await context.addInitScript(() => { window.print = () => {}; });
  const staff = await context.newPage();
  await signIn(staff, tenant);
  return { context, staff };
}

/** Orders Chicken Adobo with steamed rice in the diner's own browser and pays it through the fake checkout. */
async function payInTheBrowser(page: Page, scene: string): Promise<{ orderNumber: string; orderId: string }> {
  await page.goto(`${customerUrl}/t/${scene}`);
  await page.getByRole("button", { name: /^Mains/ }).click();
  await page.getByRole("button", { name: "Choose options for Chicken Adobo" }).click();
  await page.getByLabel("Steamed rice").check();
  await page.getByRole("button", { name: /Add to order/ }).click();
  await page.getByRole("button", { name: "View order" }).click();
  await page.getByRole("link", { name: /Checkout/ }).click();
  await page.getByRole("button", { name: /^Pay/ }).click();
  await expect(page).toHaveURL(/\/test-payments\/cs_fake_/);
  await page.getByRole("button", { name: "Complete payment" }).click();
  await expect(page).toHaveURL(/\/order\/[0-9a-f-]+\/return$/);
  const orderId = /\/order\/([0-9a-f-]+)\/return$/.exec(page.url())![1]!;
  const label = await page.locator("p").filter({ hasText: /^Order / }).first().textContent();
  expect(label).toMatch(/^Order \d{8}-\d{4}$/);
  return { orderNumber: label!.replace(/^Order /, ""), orderId };
}

/** A dish of the seeded menu that needs no choice, so an API checkout can be a one-line cart. */
async function plainProductId(request: APIRequestContext, scene: string): Promise<string> {
  const response = await request.get(`${apiUrl}/api/public/v1/tables/${scene}/menu`);
  expect(response.status()).toBe(200);
  const menu = await response.json() as { categories: Array<{ products: Array<{ id: string; name: string }> }> };
  const product = menu.categories.flatMap((category) => category.products).find((item) => item.name === "Garlic Rice");
  expect(product, "the seeded menu needs Garlic Rice").toBeDefined();
  return product!.id;
}

async function startCheckout(request: APIRequestContext, scene: string, productId: string, claim?: typeof SENIOR_CLAIM): Promise<StartedCheckout> {
  const response = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
    data: {
      clientRequestId: crypto.randomUUID(),
      items: [{ productId, quantity: 2 }],
      ...(claim ? { statutoryClaim: claim } : {}),
    },
  });
  expect(response.status(), await response.text()).toBe(201);
  return await response.json() as StartedCheckout;
}

/** Settles a fake hosted checkout without a browser: the same thing the test-payments page does. */
async function completeFakePayment(request: APIRequestContext, checkoutUrl: string) {
  const sessionId = /\/test-payments\/(cs_fake_[A-Za-z0-9_]+)/.exec(checkoutUrl)?.[1];
  expect(sessionId, `a fake checkout url, got ${checkoutUrl}`).toBeDefined();
  const completed = await request.post(`${apiUrl}/api/test/v1/payments/${sessionId}/complete`, {
    headers: { "X-E2E-Secret": e2eSecret },
  });
  expect(completed.status(), await completed.text()).toBe(200);
}

/**
 * Orders through the API and pays whatever checkout it was given, and hands back what the diner needs to read
 * the receipt. A claimed order is given no checkout until staff decide the claim, so it comes back unpaid.
 */
async function payThroughTheApi(request: APIRequestContext, scene: string, claim?: typeof SENIOR_CLAIM): Promise<StartedCheckout> {
  const productId = await plainProductId(request, scene);
  const started = await startCheckout(request, scene, productId, claim);
  if (started.checkoutUrl) await completeFakePayment(request, started.checkoutUrl);
  return started;
}

/** The order number the diner holds, which is how the console finds the order. */
async function orderNumberOf(request: APIRequestContext, started: StartedCheckout): Promise<string> {
  const status = await request.get(`${apiUrl}/api/public/v1/orders/${started.orderPublicId}`, {
    headers: { "X-Order-Token": started.orderAccessToken },
  });
  expect(status.status()).toBe(200);
  return ((await status.json()) as { orderNumber: string }).orderNumber;
}

async function dinerReceipt(request: APIRequestContext, started: StartedCheckout): Promise<ReceiptBody> {
  const response = await request.get(`${apiUrl}/api/public/v1/orders/${started.orderPublicId}/receipt`, {
    headers: { "X-Order-Token": started.orderAccessToken },
  });
  expect(response.status(), await response.text()).toBe(200);
  return await response.json() as ReceiptBody;
}

/** One order as an administrator reads it, polled because the staff list reads its own projection. */
async function staffOrder(request: APIRequestContext, token: string, orderNumber: string): Promise<StaffOrderDetail> {
  let summary: { id: string } | undefined;
  await expect.poll(async () => {
    const list = await request.get(`${apiUrl}/api/staff/v1/orders?query=${orderNumber}`, { headers: authHeaders(token) });
    expect(list.status()).toBe(200);
    const page = await list.json() as { items: Array<{ id: string; orderNumber: string }> };
    summary = page.items.find((item) => item.orderNumber === orderNumber);
    return summary ? orderNumber : page.items.map((item) => item.orderNumber).join(", ");
  }, { message: `order ${orderNumber} in the staff list`, timeout: 15_000 }).toBe(orderNumber);
  const detail = await request.get(`${apiUrl}/api/staff/v1/orders/${summary!.id}`, { headers: authHeaders(token) });
  expect(detail.status()).toBe(200);
  return await detail.json() as StaffOrderDetail;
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

/** Opens the restaurant's own copy of one order's receipt. */
async function openStaffReceipt(staff: Page, orderNumber: string) {
  const details = await openOrder(staff, orderNumber);
  await details.getByTestId("staff-receipt-open").click();
  const receipt = staff.getByTestId("staff-receipt-document");
  await expect(receipt).toBeVisible({ timeout: 15_000 });
  return receipt;
}

async function noCriticalAxeViolations(page: Page, label: string) {
  const result = await new AxeBuilder({ page }).analyze();
  expect(result.violations.filter((item) => item.impact === "critical").map((item) => `${label}: ${item.id}`)).toEqual([]);
}

/** The amount block has to add up on its own terms, whatever the menu cost that day. */
function amountsAddUp(amounts: ReceiptAmounts) {
  expect(amounts.vatableSalesCentavos + amounts.vatAmountCentavos + amounts.vatExemptSalesCentavos
    + amounts.zeroRatedSalesCentavos + amounts.nonVatSalesCentavos - amounts.statutoryDiscountCentavos)
    .toBe(amounts.totalDueCentavos);
  expect(amounts.totalDueCentavos - amounts.refundedCentavos).toBe(amounts.netOfRefundsCentavos);
}

test.beforeEach(({ browserName }) => {
  test.skip(browserName === "webkit", "Each receipt journey moves money once, in Chromium; shared UI suites cover WebKit.");
});

test.afterAll(async () => {
  // The Non-VAT scenario rewrites tenant B's whole settings document. Everything it changed goes back, because
  // the restaurant-settings spec and the suites after it share this restaurant.
  const request = await playwrightRequest.newContext({ ignoreHTTPSErrors: true });
  try {
    const { tenantB } = fixture();
    const current = await request.get(`${apiUrl}/api/staff/v1/settings`, { headers: authHeaders(tenantB.token) });
    if (!current.ok()) return;
    const settings = await current.json() as { name: string; logoImageId: string | null; openingHours: unknown[]; paymentMethods: { selected: string[] | null } };
    await request.put(`${apiUrl}/api/staff/v1/settings`, {
      headers: authHeaders(tenantB.token),
      data: {
        name: settings.name,
        logoImageId: settings.logoImageId,
        openingHours: settings.openingHours,
        paymentMethods: settings.paymentMethods.selected,
        tax: {
          vatRegistration: "VAT_REGISTERED",
          registeredName: settings.name,
          tin: null,
          businessAddress: null,
          branchCode: null,
          birPermit: null,
          invoiceSeries: null,
        },
      },
    });
  } finally {
    await request.dispose();
  }
});

// 1. The document itself: issued once on the first read, headed as unaccredited, and marked a reprint on the
//    copy after the restaurant printed it.
test("a paid order gets one receipt, which the restaurant prints and the next copy marks a reprint", async ({ page, browser, request }, testInfo) => {
  testInfo.setTimeout(180_000);
  const { tenantA } = fixture();
  await page.addInitScript(() => { window.print = () => {}; });
  const { orderNumber, orderId } = await payInTheBrowser(page, tenantA.scene);

  // The status page offers the receipt only once the payment is confirmed.
  await expect(page.getByTestId("order-receipt-link")).toBeVisible({ timeout: 20_000 });
  await page.getByTestId("order-receipt-link").click();
  await expect(page).toHaveURL(`${customerUrl}/order/${orderId}/receipt`);

  const document = page.getByTestId("receipt-document");
  await expect(document).toBeVisible({ timeout: 15_000 });
  // The restaurant entered no permit information, so the document claims nothing.
  await expect(page.getByTestId("receipt-heading")).toHaveText("System-generated receipt");
  await expect(page.getByTestId("receipt-permit")).toHaveCount(0);
  await expect(page.getByTestId("receipt-notice")).not.toBeEmpty();
  const receiptNumber = (await page.getByTestId("receipt-number").textContent())!.trim();
  expect(receiptNumber).toMatch(/^[0-9]{10}$/);

  // A VAT-registered sale is broken into its sale classes and its VAT, and says nothing about non-VAT sales.
  await expect(page.getByTestId("receipt-amount-grossSales")).toBeVisible();
  await expect(page.getByTestId("receipt-amount-vatableSales")).toBeVisible();
  await expect(page.getByTestId("receipt-amount-vatAmount")).toBeVisible();
  await expect(page.getByTestId("receipt-amount-totalDue")).toBeVisible();
  await expect(page.getByTestId("receipt-amount-nonVatSales")).toHaveCount(0);
  await expect(page.getByTestId("receipt-non-vat")).toHaveCount(0);
  // The fake gateway's paid event names no method, which the document states rather than guessing one.
  await expect(page.getByTestId("receipt-payment-method")).toHaveText(/^(Card|GCash|Maya|QR Ph|Not recorded)$/);
  await expect(page.getByTestId("receipt-print")).toBeEnabled();
  await noCriticalAxeViolations(page, "diner receipt");

  // The number is allocated once: reading the receipt again reads the same document.
  await page.reload();
  await expect(page.getByTestId("receipt-number")).toHaveText(receiptNumber);

  // The restaurant's own copy is the same receipt, and the amounts it prints add up.
  const order = await staffOrder(request, tenantA.token, orderNumber);
  expect(order.receiptNumber).toBe(receiptNumber);
  amountsAddUp((await request.get(`${apiUrl}/api/staff/v1/orders/${order.id}/receipt`, { headers: authHeaders(tenantA.token) })
    .then(async (response) => await response.json() as { receipt: ReceiptBody })).receipt.amounts);

  const { context, staff } = await signedInStaff(browser, tenantA);
  try {
    const receipt = await openStaffReceipt(staff, orderNumber);
    await expect(staff.getByTestId("staff-receipt-number")).toHaveText(receiptNumber);
    // Nothing has been printed yet, so this copy is the original.
    await expect(staff.getByTestId("staff-receipt-reprint")).toHaveCount(0);
    await expect(staff.getByTestId("staff-receipt-prints")).toHaveCount(0);

    await staff.getByTestId("staff-receipt-print").click();
    // The print was recorded before anything printed, so the document now says it is a copy.
    const badge = staff.getByTestId("staff-receipt-reprint");
    await expect(badge).toHaveText("Reprint", { timeout: 15_000 });
    await expect(badge).toHaveAttribute("title", new RegExp(`^A copy of receipt ${receiptNumber}, first printed .+\\.$`));
    await expect(staff.getByTestId("staff-receipt-print-failed")).toHaveCount(0);
    // The trail names the staff member who printed it.
    await expect(staff.getByTestId("staff-receipt-prints")).toContainText("E2E Admin");
    await expect(receipt).toContainText("Original");

    // The reprint survives the dialog: it is a fact about the receipt, not about this copy on screen.
    await staff.getByRole("button", { name: "Close receipt" }).click();
    await openStaffReceipt(staff, orderNumber);
    await expect(staff.getByTestId("staff-receipt-reprint")).toBeVisible();
  } finally {
    await context.close();
  }
});

// 2. A verified Senior Citizen claim, and the one line the diner's copy must never carry.
test("a verified Senior Citizen claim prints on the receipt, and only the restaurant's copy names the holder", async ({ browser, request }, testInfo) => {
  testInfo.setTimeout(180_000);
  const { tenantA } = fixture();
  const started = await payThroughTheApi(request, tenantA.scene, SENIOR_CLAIM);
  expect(started.state).toBe("AWAITING_VERIFICATION");
  expect(started.checkoutUrl).toBeNull();

  // Staff verify the identification, which is what makes the benefit final.
  const queue = await request.get(`${apiUrl}/api/staff/v1/discount-claims?status=PENDING&page=0&size=100`, { headers: authHeaders(tenantA.token) });
  const claims = await queue.json() as { items: Array<{ id: string; type: string; version: number; customerName?: string }> };
  const claim = claims.items.find((candidate) => candidate.customerName === SENIOR_NAME);
  expect(claim, "the claim this test filed is in the pending queue").toBeDefined();
  const verified = await request.post(`${apiUrl}/api/staff/v1/discount-claims/${claim!.id}/verify`, {
    headers: authHeaders(tenantA.token), data: { expectedVersion: claim!.version },
  });
  expect(verified.status(), await verified.text()).toBe(200);

  const payment = await request.post(`${apiUrl}/api/public/v1/orders/${started.orderPublicId}/payment`, {
    headers: { "X-Order-Token": started.orderAccessToken },
  });
  expect(payment.status()).toBe(200);
  await completeFakePayment(request, ((await payment.json()) as { checkoutUrl: string }).checkoutUrl);

  const receipt = await dinerReceipt(request, started);
  expect(receipt.statutoryDiscount).toMatchObject({ type: "SENIOR_CITIZEN", status: "VERIFIED" });
  expect(receipt.amounts.statutoryDiscountCentavos).toBeGreaterThan(0);
  expect(receipt.amounts.vatExemptSalesCentavos).toBeGreaterThan(0);
  // The benefit is the statutory 20% of the VAT-exclusive base, so the sale carries no VAT at all.
  expect(receipt.amounts.vatAmountCentavos).toBe(0);
  amountsAddUp(receipt.amounts);
  // The order token is a bearer capability, so the holder's name is not in the diner's copy anywhere.
  expect(JSON.stringify(receipt)).not.toContain(SENIOR_NAME);
  expect(receipt.statutoryDiscount!.maskedIdReference).not.toContain("00004321");

  const orderNumber = await orderNumberOf(request, started);
  expect((await staffOrder(request, tenantA.token, orderNumber)).receiptNumber).toBe(receipt.receiptNumber);

  const { context, staff } = await signedInStaff(browser, tenantA);
  try {
    const document = await openStaffReceipt(staff, orderNumber);
    await expect(staff.getByTestId("staff-receipt-statutory")).toContainText("Senior citizen discount");
    await expect(staff.getByTestId("staff-receipt-customer-name")).toHaveText(SENIOR_NAME);
    await expect(staff.getByTestId("staff-receipt-amount-statutoryDiscount")).toBeVisible();
    await expect(document).toContainText("Identification reference");
  } finally {
    await context.close();
  }
});

// 3. A refund of a receipted order is a credit note against it, never an edit of it.
test("a refunded order's receipt carries a credit note and nets the refund", async ({ page, request }, testInfo) => {
  testInfo.setTimeout(180_000);
  const { tenantA } = fixture();
  await page.addInitScript(() => { window.print = () => {}; });
  const { orderNumber, orderId } = await payInTheBrowser(page, tenantA.scene);

  // The receipt is issued before the refund, so the credit note has to reference a number that already exists.
  await expect(page.getByTestId("order-receipt-link")).toBeVisible({ timeout: 20_000 });
  await page.goto(`${customerUrl}/order/${orderId}/receipt`);
  await expect(page.getByTestId("receipt-document")).toBeVisible({ timeout: 15_000 });
  const receiptNumber = (await page.getByTestId("receipt-number").textContent())!.trim();
  await expect(page.getByTestId("receipt-credit-notes")).toHaveCount(0);
  await expect(page.getByTestId("receipt-amount-refunded")).toHaveCount(0);

  const order = await staffOrder(request, tenantA.token, orderNumber);
  expect(order.receiptNumber).toBe(receiptNumber);
  const line = order.items.find((item) => item.refundableQuantity > 0);
  expect(line, "the paid order has a refundable line").toBeDefined();
  const refunded = await request.post(`${apiUrl}/api/staff/v1/orders/${order.id}/refunds`, {
    headers: { ...authHeaders(tenantA.token), "Content-Type": "application/json" },
    data: {
      clientRequestId: crypto.randomUUID(),
      expectedVersion: order.version,
      reasonCode: "ITEM_UNAVAILABLE",
      mode: "LINES",
      lines: [{ orderItemId: line!.orderItemId, quantity: 1 }],
    },
  });
  expect(refunded.ok(), await refunded.text()).toBe(true);

  // The credit note is numbered after the receipt and the refund's own ordinal, and the money is netted only
  // once the provider has really sent it back.
  await expect.poll(async () => {
    const detail = await request.get(`${apiUrl}/api/staff/v1/orders/${order.id}/receipt`, { headers: authHeaders(tenantA.token) });
    expect(detail.status()).toBe(200);
    const { receipt } = await detail.json() as { receipt: ReceiptBody };
    return receipt.creditNotes.map((note) => `${note.creditNoteNumber}:${note.status}`).join(", ");
  }, { message: "the credit note settles", timeout: 30_000 }).toBe(`${receiptNumber}-CN1:SUCCEEDED`);

  const settled = await request.get(`${apiUrl}/api/staff/v1/orders/${order.id}/receipt`, { headers: authHeaders(tenantA.token) })
    .then(async (response) => await response.json() as { receipt: ReceiptBody });
  expect(settled.receipt.receiptNumber).toBe(receiptNumber);
  expect(settled.receipt.amounts.refundedCentavos).toBe(settled.receipt.creditNotes[0]!.amountCentavos);
  expect(settled.receipt.amounts.refundedCentavos).toBeGreaterThan(0);
  amountsAddUp(settled.receipt.amounts);

  // The diner's own copy says the same, from the same frozen document.
  await page.reload();
  const notes = page.getByTestId("receipt-credit-notes");
  await expect(notes).toBeVisible({ timeout: 15_000 });
  await expect(page.getByTestId("receipt-credit-note")).toHaveCount(1);
  await expect(notes).toContainText(`${receiptNumber}-CN1`);
  await expect(notes).toContainText("An item wasn't available");
  await expect(notes).toContainText("Sent");
  await expect(page.getByTestId("receipt-amount-refunded")).toBeVisible();
  await expect(page.getByTestId("receipt-amount-netOfRefunds")).toBeVisible();
  // The total charged is still on the document: a refund never rewrites what was sold.
  await expect(page.getByTestId("receipt-amount-totalDue")).toBeVisible();
});

// 4. The tax identity, typed by an administrator, and the Non-VAT sale it then prints.
test("an administrator enters the BIR identity, and a Non-VAT restaurant charges no VAT", async ({ browser, request }, testInfo) => {
  testInfo.setTimeout(240_000);
  const { tenantB } = fixture();
  const { context, staff } = await signedInStaff(browser, tenantB);
  try {
    await staff.getByRole("link", { name: "Settings" }).click();
    await expect(staff).toHaveURL(`${staffUrl}/settings`);
    const card = staff.getByTestId("tax-settings-card");
    await expect(card).toBeVisible({ timeout: 15_000 });
    await expect(card.getByRole("heading", { level: 2, name: "Tax and BIR" })).toBeVisible();
    // Until a permit is entered, the screen says so in the restaurant's own words.
    await expect(staff.getByTestId("tax-official-state")).toContainText("System-generated receipt");
    await noCriticalAxeViolations(staff, "tax settings");

    // A mistyped TIN is refused in the browser, named, and never saved.
    await staff.getByTestId("tax-registered-name").fill(BIR.registeredName);
    await staff.getByTestId("tax-tin").fill(BIR.typedTin);
    await expect(staff.getByTestId("tax-error")).toHaveText("Enter a 9-digit TIN, or 12 with the branch suffix.");
    await staff.getByRole("button", { name: "Save changes" }).click();
    // The card and the workspace both refuse it; this is the workspace's own notice, beside Save changes.
    await expect(staff.locator(".qst-notice--alert[role='alert']")).toHaveText("Enter a 9-digit TIN, or 12 with the branch suffix.");
    const untouched = await request.get(`${apiUrl}/api/staff/v1/settings`, { headers: authHeaders(tenantB.token) });
    expect(((await untouched.json()) as { tax: { tin: string | null } }).tax.tin).toBeNull();

    // The whole identity, as Form 2303 states it, with the registration the prices really carry.
    await staff.getByTestId("tax-tin").fill(BIR.validTin);
    await staff.getByTestId("tax-business-address").fill(BIR.businessAddress);
    await staff.getByTestId("tax-branch-code").fill(BIR.branchCode);
    await staff.getByTestId("tax-bir-permit").fill(BIR.permit);
    await staff.getByTestId("tax-invoice-series").fill(BIR.invoiceSeries);
    await staff.getByTestId("tax-non-vat").check();
    await expect(staff.getByTestId("tax-error")).toHaveCount(0);
    await expect(card).toContainText("Your menu prices carry no VAT");
    await staff.getByRole("button", { name: "Save changes" }).click();
    await expect(staff.getByRole("status").filter({ hasText: "Settings saved." })).toBeVisible();

    // The save is what the server holds, and the screen now says what heads a receipt.
    await staff.reload();
    await expect(staff.getByTestId("tax-registered-name")).toHaveValue(BIR.registeredName);
    await expect(staff.getByTestId("tax-tin")).toHaveValue(BIR.printedTin);
    await expect(staff.getByTestId("tax-branch-code")).toHaveValue(BIR.branchCode);
    await expect(staff.getByTestId("tax-non-vat")).toBeChecked();
    await expect(staff.getByTestId("tax-official-state")).toContainText("Official receipt");
    const saved = await request.get(`${apiUrl}/api/staff/v1/settings`, { headers: authHeaders(tenantB.token) });
    expect(await saved.json()).toMatchObject({
      tax: {
        vatRegistration: "NON_VAT",
        registeredName: BIR.registeredName,
        tin: BIR.printedTin,
        businessAddress: BIR.businessAddress,
        branchCode: BIR.branchCode,
        birPermit: BIR.permit,
        invoiceSeries: BIR.invoiceSeries,
        official: true,
      },
    });
    // The menu now tells diners the truth about its prices.
    const menu = await request.get(`${apiUrl}/api/public/v1/tables/${tenantB.scene}/menu`);
    expect(await menu.json()).toMatchObject({ tax: { vatRegistered: false } });

    // A sale made while the restaurant is Non-VAT strips no VAT and is reported wholly as non-VAT sales.
    const started = await payThroughTheApi(request, tenantB.scene);
    const receipt = await dinerReceipt(request, started);
    expect(receipt.official).toBe(true);
    expect(receipt.restaurant).toMatchObject({ vatRegistration: "NON_VAT", registeredName: BIR.registeredName, tin: BIR.printedTin, birPermit: BIR.permit });
    expect(receipt.amounts.vatAmountCentavos).toBe(0);
    expect(receipt.amounts.vatableSalesCentavos).toBe(0);
    expect(receipt.amounts.nonVatSalesCentavos).toBe(receipt.amounts.totalDueCentavos);
    expect(receipt.amounts.nonVatSalesCentavos).toBe(receipt.amounts.grossCentavos);
    amountsAddUp(receipt.amounts);

    // And the restaurant's own copy prints the permit and the sentence, with no VAT line at all.
    await openStaffReceipt(staff, await orderNumberOf(request, started));
    await expect(staff.getByTestId("staff-receipt-non-vat")).toHaveText("This restaurant is not VAT-registered.");
    await expect(staff.getByTestId("staff-receipt-permit")).toHaveText(BIR.permit);
    await expect(staff.getByTestId("staff-receipt-amount-nonVatSales")).toBeVisible();
    await expect(staff.getByTestId("staff-receipt-amount-vatAmount")).toHaveCount(0);
    await expect(staff.getByRole("heading", { level: 2, name: "Official receipt" })).toBeVisible();
  } finally {
    await context.close();
  }
});
