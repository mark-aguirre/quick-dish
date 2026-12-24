import AxeBuilder from "@axe-core/playwright";
import { expect, request as playwrightRequest, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";
import { apiUrl, fixture, signedIn, staffUrl } from "./fixtures";

/**
 * The counter serving a table that will not scan: a cashier opens a shift, starts the table's tab, keys a round
 * on it through the POS, prepares the bill, takes cash for a share and reads the canonical receipt.
 *
 * <p>Which role may call which of the three new routes is asserted request by request in
 * `StaffPermissionMatrixIT`, and the money, the kitchen ticket, the claim and the trail rows in
 * `StaffTabRoundIT`. What only a browser can show is the part neither of those can: that the console actually
 * offers the cashier this path from one screen to the next, that the POS is in round mode with no cash or
 * discount control on it, and that the share's receipt is the same document every other paid sale opens.
 *
 * <p>The restaurant is switched into tab mode here and put back afterwards, because the specs that follow share
 * it. Playwright runs this suite with one worker, so the switch is never live for another spec.
 */
interface Settings {
  name: string;
  logoImageId: string | null;
  orderingMode: "PAY_PER_ORDER" | "TABLE_TAB";
  openingHours: Array<{ dayOfWeek: number; opensAt: string; closesAt: string }>;
  paymentMethods: { selected: string[] | null };
  serviceChargeRateBasisPoints: number;
  tax: {
    vatRegistration: "VAT_REGISTERED" | "NON_VAT";
    registeredName: string | null;
    tin: string | null;
    businessAddress: string | null;
    branchCode: string | null;
    birPermit: string | null;
    invoiceSeries: string | null;
  };
}

function tenant() {
  return fixture().tenantB;
}

function staffHeaders() {
  return { Authorization: `Bearer ${tenant().token}` };
}

async function readSettings(request: APIRequestContext): Promise<Settings> {
  const response = await request.get(`${apiUrl}/api/staff/v1/settings`, { headers: staffHeaders() });
  expect(response.status()).toBe(200);
  return (await response.json()) as Settings;
}

/** The settings replace, as the API takes it back: the document it answered with, minus what it does not accept. */
function settingsRequest(settings: Settings, orderingMode: Settings["orderingMode"]) {
  const { vatRegistration, registeredName, tin, businessAddress, branchCode, birPermit, invoiceSeries } = settings.tax;
  return {
    name: settings.name,
    logoImageId: settings.logoImageId,
    orderingMode,
    openingHours: settings.openingHours,
    paymentMethods: settings.paymentMethods.selected,
    serviceChargeRateBasisPoints: settings.serviceChargeRateBasisPoints,
    tax: { vatRegistration, registeredName: registeredName ?? settings.name, tin, businessAddress, branchCode, birPermit, invoiceSeries },
  };
}

async function setOrderingMode(request: APIRequestContext, orderingMode: Settings["orderingMode"]): Promise<number> {
  const current = await readSettings(request);
  const response = await request.put(`${apiUrl}/api/staff/v1/settings`, {
    headers: staffHeaders(),
    data: settingsRequest(current, orderingMode),
  });
  return response.status();
}

/** Closes every open or settling tab, which is what the mode switch requires before it will run. */
async function closeEveryLiveTab(request: APIRequestContext): Promise<void> {
  const response = await request.get(`${apiUrl}/api/staff/v1/tabs?size=50`, { headers: staffHeaders() });
  expect(response.status(), await response.text()).toBe(200);
  const page = (await response.json()) as { items: Array<{ id: string; status: string }> };
  for (const tab of page.items.filter((item) => item.status !== "CLOSED")) {
    const closed = await request.post(`${apiUrl}/api/staff/v1/tabs/${tab.id}/close`, {
      headers: staffHeaders(),
      data: { clientRequestId: crypto.randomUUID(), reason: "STAFF_CLOSED", note: "Closed by the cashier tab e2e suite." },
    });
    expect(closed.status(), await closed.text()).toBe(200);
  }
}

async function signInAsCashier(page: Page) {
  const { slug, cashier } = tenant();
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(slug);
  await page.getByLabel("Email").fill(cashier.email);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(cashier.password);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

/**
 * The drawer this cashier takes money into. The restaurant has one, and another spec may have left it open, so
 * this opens one only when there is none: a second open shift is refused by the API by design.
 */
async function ensureAnOpenShift(page: Page) {
  await page.goto(`${staffUrl}/shift`);
  const openIt = page.getByRole("button", { name: "Open a shift" });
  await expect(openIt.or(page.getByTestId("shift-live-drawer"))).toBeVisible({ timeout: 20_000 });
  if (await openIt.isVisible()) {
    await openIt.click();
    await page.getByLabel("Opening float").fill("2000");
    await page.getByRole("button", { name: "Open shift", exact: true }).click();
  }
  await expect(page.getByTestId("shift-live-drawer")).toBeVisible({ timeout: 20_000 });
}

async function noCriticalAxeViolations(page: Page, label: string) {
  const result = await new AxeBuilder({ page }).analyze();
  expect(result.violations.filter((item) => item.impact === "critical").map((item) => `${label}: ${item.id}`))
    .toEqual([]);
}

let original: Settings;

test.beforeAll(async () => {
  const request = await playwrightRequest.newContext({ ignoreHTTPSErrors: true });
  try {
    original = await readSettings(request);
    await closeEveryLiveTab(request);
    expect(await setOrderingMode(request, "TABLE_TAB")).toBe(200);
  } finally {
    await request.dispose();
  }
});

test.afterAll(async () => {
  const request = await playwrightRequest.newContext({ ignoreHTTPSErrors: true });
  try {
    await closeEveryLiveTab(request);
    const current = await readSettings(request);
    const response = await request.put(`${apiUrl}/api/staff/v1/settings`, {
      headers: staffHeaders(),
      data: settingsRequest(current, original.orderingMode),
    });
    expect([200, 409]).toContain(response.status());
  } finally {
    await request.dispose();
  }
});

test.describe("a cashier serving a table from the counter", () => {
  test.skip(({ browserName }) => browserName === "webkit", "Money moves through the drawer once; the journey is engine-independent.");

  test.beforeEach(async ({ page }) => {
    await page.addInitScript(() => { window.print = () => {}; });
  });

  test("opens a shift, starts a tab, sends a round, splits the bill, takes cash and reads the receipt", async ({ page }, testInfo) => {
    testInfo.setTimeout(180_000);
    const { tableId } = tenant();
    await signInAsCashier(page);
    await ensureAnOpenShift(page);

    // ---------------------------------------------------------------- start the table's tab from Open tabs
    await page.goto(`${staffUrl}/tabs`);
    await expect(page.getByRole("heading", { name: "Tabs", level: 1 })).toBeVisible();
    await page.getByTestId("start-tab").click();

    const startDialog = page.getByRole("dialog", { name: "Start a tab" });
    await expect(startDialog).toBeVisible();
    await noCriticalAxeViolations(page, "start a tab");
    await startDialog.getByLabel("Which table?").selectOption(tableId);
    await startDialog.getByRole("button", { name: "Start tab" }).click();

    const tabPanel = page.getByRole("dialog", { name: /^Tab \d+$/ });
    await expect(tabPanel).toBeVisible({ timeout: 20_000 });
    await expect(tabPanel).toContainText("This table has not asked for the bill yet.");

    // ------------------------------------------------------------------- key a round through the same POS
    await tabPanel.getByTestId("tab-add-items").click();
    await expect(page).toHaveURL(/\/order-entry\?tab=/);
    await expect(page.getByTestId("order-entry-tab")).toContainText("Tab ");
    // The tab fixes the bill and the table, so there is nothing on this screen to choose or to settle.
    await expect(page.getByRole("radio", { name: "Dine-in" })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "Choose table" })).toHaveCount(0);
    await expect(page.getByRole("button", { name: /discount/i })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "Take cash" })).toHaveCount(0);

    const tiles = page.getByRole("list", { name: "Menu items" });
    await expect(tiles).toBeVisible({ timeout: 20_000 });
    await tiles.getByRole("button", { name: /Chicken Adobo/ }).first().click();
    const send = page.getByRole("button", { name: /^Send round to kitchen/ });
    await expect(send).toBeEnabled();
    await send.click();

    const sent = page.getByTestId("order-entry-sent");
    await expect(sent).toBeVisible({ timeout: 20_000 });
    await expect(sent).toContainText("is with the kitchen");
    await expect(sent).toContainText("Nothing is paid yet. The table pays when the bill is split.");

    // ------------------------------------------------------------------------- prepare the bill at the counter
    await page.getByRole("link", { name: "Back to tab" }).click();
    await expect(page).toHaveURL(/\/tabs\?tab=/);
    const bill = page.getByRole("dialog", { name: /^Tab \d+$/ });
    await expect(bill).toBeVisible({ timeout: 20_000 });
    await bill.getByTestId("tab-prepare-bill").click();

    const splitDialog = page.getByRole("dialog", { name: "Prepare the bill" });
    await expect(splitDialog).toBeVisible();
    await noCriticalAxeViolations(page, "prepare the bill");
    await expect(splitDialog.getByRole("radio", { name: "Whole bill" })).toBeChecked();
    await splitDialog.getByRole("button", { name: "Prepare bill" }).click();

    await expect(bill).toContainText("Whole bill", { timeout: 20_000 });
    const takeCash = bill.getByTestId("share-take-cash");
    await expect(takeCash).toBeVisible();

    // ------------------------------------------------------------------------------- take the cash for a share
    await takeCash.click();
    const tender = page.getByRole("dialog", { name: "Take cash" });
    await expect(tender).toBeVisible();
    const amountDue = await tender.getByTestId("cash-amount-due").innerText();
    await tender.getByRole("button", { name: "Exact" }).click();
    await tender.getByRole("button", { name: "Confirm cash payment" }).click();

    const taken = page.getByRole("dialog", { name: "Cash taken" });
    await expect(taken).toBeVisible({ timeout: 20_000 });
    await expect(taken.getByTestId("cash-change")).toContainText("₱0.00");
    await expect(taken).toContainText(amountDue);
    await taken.getByRole("button", { name: "Done" }).click();

    // ------------------------------------------------------------------------ the canonical share receipt
    const paid = page.getByRole("dialog", { name: /^Tab \d+$/ });
    await expect(paid).toContainText("Paid", { timeout: 20_000 });
    await paid.getByRole("button", { name: "View receipt" }).click();

    const receipt = page.getByRole("dialog", { name: /Receipt|Invoice/ });
    await expect(receipt).toBeVisible({ timeout: 20_000 });
    await expect(receipt.getByTestId("staff-receipt-number")).not.toBeEmpty();
    await expect(receipt.getByTestId("staff-receipt-notice"))
      .toContainText("not a BIR-accredited receipt or invoice");
  });

  test("still refuses a dine-in counter sale and says where the round goes instead", async ({ page }) => {
    await signInAsCashier(page);
    await page.goto(`${staffUrl}/order-entry`);

    // Without a tab the screen is the ordinary counter one, and table-tab mode is no longer a dead end: the
    // refusal names the way through it rather than only the rule.
    await expect(page.getByRole("radio", { name: "Takeout" })).toBeVisible({ timeout: 20_000 });
    await page.getByRole("radio", { name: "Dine-in" }).click();
    const tiles = page.getByRole("list", { name: "Menu items" });
    await tiles.getByRole("button", { name: /Chicken Adobo/ }).first().click();
    await page.getByRole("button", { name: "Choose table" }).click();
    const tablePicker = page.getByRole("dialog", { name: "Choose a table" });
    await tablePicker.getByRole("radio").first().click();
    await page.getByRole("button", { name: /^Pay ₱/ }).click();

    await expect(page.getByRole("alert"))
      .toContainText("Open the table's tab from Tabs and add a round to it", { timeout: 20_000 });
  });
});
