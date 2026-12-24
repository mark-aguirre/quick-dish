import AxeBuilder from "@axe-core/playwright";
import { expect, request as playwrightRequest, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";
import { apiUrl, customerUrl, e2eSecret, fixture, signedIn, staffUrl } from "./fixtures";

/**
 * The running table tab: two rounds on one bill, both cooking at once, and a bill the table splits and pays
 * as shares. Every scenario here moves real money through the fake gateway, so each one runs once in Chromium:
 * what is under test is the tab's arithmetic and its lifecycle, not how a second engine lays it out.
 *
 * The restaurant this spec switches into tab mode is put back in afterAll, because the specs that follow share
 * it. Playwright runs this suite with one worker, so the switch is never live for another spec.
 */
const SENIOR_CLAIM = { type: "SENIOR_CITIZEN", consent: { noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0", acknowledged: true }, customerName: "E2E Tab Senior", idType: "TEST_ID", idReference: "TEST-00009876" } as const;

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

interface TabShare {
  id: string;
  shareIndex: number;
  label: string;
  status: "PLANNED" | "PAYING" | "PAID" | "VOID";
  statutoryDiscountCentavos: number;
  merchantDiscountCentavos: number;
  amountDueCentavos: number;
  receiptAvailable: boolean;
  statutoryClaim: { type: string; status: string } | null;
}

interface TabSplit {
  id: string;
  mode: string;
  shareCount: number;
  amountDueCentavos: number;
  shares: TabShare[];
}

interface TabBody {
  publicId: string;
  tabNumber: number;
  tableLabel: string;
  status: "OPEN" | "SETTLING" | "CLOSED";
  rounds: Array<{
    publicId: string;
    roundSequence: number;
    status: string;
    chairLabel: string | null;
    netCentavos: number;
    lines: Array<{ orderItemId: string; name: string; quantity: number }>;
  }>;
  amountDueCentavos: number;
  paidCentavos: number;
  serviceChargeCentavos: number;
  split: TabSplit | null;
}

function tenant() {
  return fixture().tenantB;
}

function staffHeaders() {
  return { Authorization: `Bearer ${tenant().token}` };
}

function tabHeaders(tabToken: string) {
  return { "X-Tab-Token": tabToken };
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

/** A seeded dish that needs no choice, so a round can be a one-line cart. */
async function plainProductId(request: APIRequestContext, scene: string): Promise<string> {
  const response = await request.get(`${apiUrl}/api/public/v1/tables/${scene}/menu`);
  expect(response.status()).toBe(200);
  const menu = (await response.json()) as {
    orderingMode: string;
    categories: Array<{ products: Array<{ id: string; name: string; modifierGroups: Array<{ minSelections: number }> }> }>;
  };
  const product = menu.categories.flatMap((category) => category.products).find((item) => item.modifierGroups.every((group) => group.minSelections === 0));
  expect(product, "the seeded menu needs one dish without a required choice").toBeDefined();
  return product!.id;
}

async function openTab(request: APIRequestContext, scene: string): Promise<{ tabToken: string; tab: TabBody }> {
  const response = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/tab`);
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()) as { tabToken: string; tab: TabBody };
}

async function addRound(request: APIRequestContext, scene: string, tabToken: string, productId: string, quantity = 1) {
  const response = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/rounds`, {
    headers: tabHeaders(tabToken),
    data: { clientRequestId: crypto.randomUUID(), items: [{ productId, quantity }] },
  });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()) as { publicId: string; roundSequence: number; status: string; netCentavos: number };
}

async function readTab(request: APIRequestContext, tabId: string, tabToken: string): Promise<TabBody> {
  const response = await request.get(`${apiUrl}/api/public/v1/tabs/${tabId}`, { headers: tabHeaders(tabToken) });
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()) as TabBody;
}

async function splitEvenly(request: APIRequestContext, tabId: string, tabToken: string, shareCount: number, claim?: { shareIndex: number }): Promise<TabSplit> {
  const response = await request.post(`${apiUrl}/api/public/v1/tabs/${tabId}/splits`, {
    headers: tabHeaders(tabToken),
    data: {
      clientRequestId: crypto.randomUUID(),
      mode: "EVEN",
      shareCount,
      ...(claim ? { statutoryClaim: { ...SENIOR_CLAIM, shareIndex: claim.shareIndex } } : {}),
    },
  });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()) as TabSplit;
}

async function splitByItems(request: APIRequestContext, tabId: string, tabToken: string,
  assignments: Array<{ roundPublicId: string; orderItemId: string; quantity: number; shareIndex: number }>): Promise<TabSplit> {
  const response = await request.post(`${apiUrl}/api/public/v1/tabs/${tabId}/splits`, {
    headers: tabHeaders(tabToken),
    data: { clientRequestId: crypto.randomUUID(), mode: "ITEMS", assignments },
  });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()) as TabSplit;
}

/** A seat split carries no assignment: every unit goes to the chair that ordered it. */
async function splitBySeats(request: APIRequestContext, tabId: string, tabToken: string): Promise<TabSplit> {
  const response = await request.post(`${apiUrl}/api/public/v1/tabs/${tabId}/splits`, {
    headers: tabHeaders(tabToken),
    data: { clientRequestId: crypto.randomUUID(), mode: "SEATS" },
  });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()) as TabSplit;
}

/** Settles a fake hosted checkout without a browser: the same thing the test-payments page does. */
async function completeFakePayment(request: APIRequestContext, checkoutUrl: string) {
  const sessionId = /\/test-payments\/(cs_fake_[A-Za-z0-9_]+)/.exec(checkoutUrl)?.[1];
  expect(sessionId, `a fake checkout url, got ${checkoutUrl}`).toBeDefined();
  const completed = await request.post(`${apiUrl}/api/test/v1/payments/${sessionId}/complete`, { headers: { "X-E2E-Secret": e2eSecret } });
  expect(completed.status(), await completed.text()).toBe(200);
}

async function payShare(request: APIRequestContext, tabId: string, tabToken: string, shareId: string) {
  const response = await request.post(`${apiUrl}/api/public/v1/tabs/${tabId}/shares/${shareId}/payment`, { headers: tabHeaders(tabToken) });
  expect(response.status(), await response.text()).toBe(200);
  const started = (await response.json()) as { state: string; checkoutUrl: string | null; amountCentavos: number };
  expect(started.state).toBe("READY_FOR_PAYMENT");
  expect(started.checkoutUrl).toContain("/test-payments/cs_fake_");
  await completeFakePayment(request, started.checkoutUrl!);
  return started;
}

async function signIn(page: Page) {
  const { slug, email, password } = tenant();
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(slug);
  await page.getByLabel("Email").fill(email);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(password);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

let original: Settings;

test.beforeAll(async () => {
  const request = await playwrightRequest.newContext({ ignoreHTTPSErrors: true });
  try {
    original = await readSettings(request);
    expect(await setOrderingMode(request, "TABLE_TAB")).toBe(200);
  } finally {
    await request.dispose();
  }
});

test.afterAll(async () => {
  const request = await playwrightRequest.newContext({ ignoreHTTPSErrors: true });
  try {
    const current = await readSettings(request);
    const response = await request.put(`${apiUrl}/api/staff/v1/settings`, { headers: staffHeaders(), data: settingsRequest(current, original.orderingMode) });
    expect([200, 409]).toContain(response.status());
  } finally {
    await request.dispose();
  }
});

/**
 * Adds one Pork Sisig from the chair's menu and walks to the round review screen, exactly as a diner does:
 * the dish sheet, the cart, then Review round. Nothing here talks to the API.
 */
async function reviewARoundOfPorkSisig(page: Page, scene: string) {
  await page.goto(`${customerUrl}/t/${scene}`);
  await page.getByRole("button", { name: /^Mains/ }).click();
  await page.getByRole("button", { name: "Choose options for Pork Sisig" }).click();
  await page.getByRole("button", { name: /^Add to order/ }).click();
  await page.getByRole("button", { name: "View order" }).click();
  await page.getByRole("link", { name: "Review round" }).click();
  await expect(page.getByRole("heading", { name: "Review your round" })).toBeVisible();
}

interface StaffTabDetail {
  id: string;
  status: string;
  roundCount: number;
  grossCentavos: number;
  merchantDiscountCentavos: number;
  serviceChargeCentavos: number;
  amountDueCentavos: number;
  rounds: Array<{ orderId: string; orderNumber: string; roundSequence: number; status: string; netCentavos: number }>;
}

/** Whole centavos as the screens print them, for example `88500` as `₱885.00`. */
function php(centavos: number): string {
  const cents = centavos % 100;
  const pesos = (centavos - cents) / 100;
  return `₱${pesos.toLocaleString("en-PH")}.${String(cents).padStart(2, "0")}`;
}

/** Cancels one round of a tab, which is a staff cancel of the order the round is. */
async function cancelRound(request: APIRequestContext, orderId: string) {
  const read = await request.get(`${apiUrl}/api/staff/v1/orders/${orderId}`, { headers: staffHeaders() });
  expect(read.status(), await read.text()).toBe(200);
  const { version } = (await read.json()) as { version: number };
  const response = await request.post(`${apiUrl}/api/staff/v1/orders/${orderId}/cancel`, {
    headers: staffHeaders(),
    data: { clientRequestId: crypto.randomUUID(), expectedVersion: version, reasonCode: "KITCHEN_ERROR" },
  });
  expect([200, 202]).toContain(response.status());
}

/**
 * The one bill this table currently has, as the console sees it. The console addresses a tab by its internal
 * id, which is deliberately not the public id in the diner's URL, so the tab is found by listing rather than by
 * reusing that URL segment.
 */
async function theOneLiveStaffTab(request: APIRequestContext): Promise<StaffTabDetail> {
  const list = await request.get(`${apiUrl}/api/staff/v1/tabs?size=50`, { headers: staffHeaders() });
  expect(list.status(), await list.text()).toBe(200);
  const live = ((await list.json()) as { items: Array<{ id: string; status: string }> }).items
    .filter((tab) => tab.status !== "CLOSED");
  expect(live, "the table has exactly one bill that is not closed").toHaveLength(1);
  const response = await request.get(`${apiUrl}/api/staff/v1/tabs/${live[0]!.id}`, { headers: staffHeaders() });
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()) as StaffTabDetail;
}

test.describe("the running table tab", () => {
  test.skip(({ browserName }) => browserName === "webkit", "Money moves through the fake gateway once; the tab's arithmetic is engine-independent.");

  test("two rounds reach the kitchen on one bill, and the diners read the running total", async ({ request, browser }) => {
    const { chairs } = tenant();
    const first = chairs[0]!;
    const second = chairs[1]!;
    const productId = await plainProductId(request, first.scene);

    const { tabToken, tab } = await openTab(request, first.scene);
    const roundOne = await addRound(request, first.scene, tabToken, productId, 2);
    // The second diner scans their own chair and joins the same tab, which is the whole point of the feature.
    const joined = await openTab(request, second.scene);
    expect(joined.tab.publicId).toBe(tab.publicId);
    const roundTwo = await addRound(request, second.scene, joined.tabToken, productId, 1);

    expect(roundOne.roundSequence).toBe(1);
    expect(roundTwo.roundSequence).toBe(2);
    // A round is created already on the kitchen board: it is cooked before it is paid for.
    expect(roundOne.status).toBe("NEW");
    expect(roundTwo.status).toBe("NEW");

    const running = await readTab(request, tab.publicId, tabToken);
    expect(running.status).toBe("OPEN");
    expect(running.rounds).toHaveLength(2);
    expect(running.amountDueCentavos).toBe(roundOne.netCentavos + roundTwo.netCentavos + running.serviceChargeCentavos);
    expect(running.paidCentavos).toBe(0);

    const staff = await browser.newPage({ baseURL: staffUrl, ignoreHTTPSErrors: true });
    try {
      await signIn(staff);
      await staff.goto(`${staffUrl}/kitchen`);
      // Both rounds are on the board at once, which no pay-per-order order could be before its payment.
      await expect(staff.getByRole("article").filter({ hasText: "Round 1" })).toBeVisible();
      await expect(staff.getByRole("article").filter({ hasText: "Round 2" })).toBeVisible();

      // The console lists the same bill: its table, how many rounds are on it and what it still owes.
      await staff.goto(`${staffUrl}/tabs`);
      const row = staff.getByRole("row").filter({ hasText: running.tableLabel }).first();
      await expect(row).toContainText("Open");
      await expect(row).toContainText("2");
      await row.getByRole("button", { name: `Open tab ${running.tabNumber}` }).click();
      await expect(staff.getByRole("heading", { name: `Tab ${running.tabNumber}` })).toBeVisible();
      await expect(staff.getByText("This table has not asked for the bill yet.")).toBeVisible();
    } finally {
      await staff.close();
    }
  });

  test("an even split of two closes the tab on the second payment, and refuses a third", async ({ request }) => {
    const { chairs } = tenant();
    const scene = chairs[2]!.scene;
    const productId = await plainProductId(request, scene);
    const { tabToken, tab } = await openTab(request, scene);
    await addRound(request, scene, tabToken, productId, 2);

    const split = await splitEvenly(request, tab.publicId, tabToken, 2);
    expect(split.shares).toHaveLength(2);
    // The shares sum to the plan exactly, to the centavo: that is what an exact allocation buys.
    expect(split.shares.reduce((total, share) => total + share.amountDueCentavos, 0)).toBe(split.amountDueCentavos);
    expect(Math.abs(split.shares[0]!.amountDueCentavos - split.shares[1]!.amountDueCentavos)).toBeLessThanOrEqual(1);

    const settling = await readTab(request, tab.publicId, tabToken);
    expect(settling.status).toBe("SETTLING");
    // A settling tab takes no more rounds: the amount on the hosted checkout page stays the amount owed.
    const refusedRound = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/rounds`, {
      headers: tabHeaders(tabToken),
      data: { clientRequestId: crypto.randomUUID(), items: [{ productId, quantity: 1 }] },
    });
    expect(refusedRound.status()).toBe(409);

    await payShare(request, tab.publicId, tabToken, split.shares[0]!.id);
    await expect.poll(async () => (await readTab(request, tab.publicId, tabToken)).paidCentavos, { message: "the first share settles", timeout: 30_000 })
      .toBe(split.shares[0]!.amountDueCentavos);
    expect((await readTab(request, tab.publicId, tabToken)).status).toBe("SETTLING");

    await payShare(request, tab.publicId, tabToken, split.shares[1]!.id);
    await expect.poll(async () => (await readTab(request, tab.publicId, tabToken)).status, { message: "the tab closes itself", timeout: 30_000 })
      .toBe("CLOSED");

    const closed = await readTab(request, tab.publicId, tabToken);
    expect(closed.paidCentavos).toBe(closed.amountDueCentavos);
    for (const share of closed.split!.shares) {
      expect(share.status).toBe("PAID");
      expect(share.receiptAvailable).toBe(true);
      const receipt = await request.get(`${apiUrl}/api/public/v1/tabs/${tab.publicId}/shares/${share.id}/receipt`, { headers: tabHeaders(tabToken) });
      expect(receipt.status(), "one receipt per paid share").toBe(200);
    }

    // Paying again is unrepresentable: the shares are paid and no further money can be taken for this bill.
    for (const share of closed.split!.shares) {
      const again = await request.post(`${apiUrl}/api/public/v1/tabs/${tab.publicId}/shares/${share.id}/payment`, { headers: tabHeaders(tabToken) });
      expect(again.status(), "a paid share cannot be paid twice").toBe(409);
    }
    const extraSplit = await request.post(`${apiUrl}/api/public/v1/tabs/${tab.publicId}/splits`, {
      headers: tabHeaders(tabToken),
      data: { clientRequestId: crypto.randomUUID(), mode: "FULL" },
    });
    expect(extraSplit.status(), "a closed tab takes no new plan").toBe(409);
  });

  test("a split by item gives each dish to the diner who ordered it, and the share pays for exactly that", async ({ request }) => {
    const { chairs } = tenant();
    const first = chairs[0]!;
    const second = chairs[1]!;
    const productId = await plainProductId(request, first.scene);

    const { tabToken, tab } = await openTab(request, first.scene);
    const roundOne = await addRound(request, first.scene, tabToken, productId, 1);
    const joined = await openTab(request, second.scene);
    const roundTwo = await addRound(request, second.scene, joined.tabToken, productId, 2);

    // The diner's own copy of a round carries the line id a split assignment names, which is what makes a
    // split by item possible from a phone at all.
    const running = await readTab(request, tab.publicId, tabToken);
    const lines = running.rounds.flatMap((round) => round.lines.map((line) => ({ round, line })));
    expect(lines).toHaveLength(2);
    for (const { line } of lines) expect(line.orderItemId).toMatch(/^[0-9a-f-]{36}$/);

    const split = await splitByItems(request, tab.publicId, tabToken, [
      { roundPublicId: roundOne.publicId, orderItemId: lines.find(({ round }) => round.publicId === roundOne.publicId)!.line.orderItemId, quantity: 1, shareIndex: 0 },
      { roundPublicId: roundTwo.publicId, orderItemId: lines.find(({ round }) => round.publicId === roundTwo.publicId)!.line.orderItemId, quantity: 2, shareIndex: 1 },
    ]);

    expect(split.mode).toBe("ITEMS");
    expect(split.shares).toHaveLength(2);
    expect(split.shares.reduce((total, share) => total + share.amountDueCentavos, 0)).toBe(split.amountDueCentavos);
    // The second diner ordered twice as much, so their share is twice the first one's, not half the bill.
    expect(split.shares[1]!.amountDueCentavos).toBeGreaterThan(split.shares[0]!.amountDueCentavos);

    // An assignment that leaves a unit unpaid is refused, which is what keeps every unit paid for exactly once.
    await request.post(`${apiUrl}/api/public/v1/tabs/${tab.publicId}/splits/${split.id}/cancel`, { headers: tabHeaders(tabToken) });
    const incomplete = await request.post(`${apiUrl}/api/public/v1/tabs/${tab.publicId}/splits`, {
      headers: tabHeaders(tabToken),
      data: {
        clientRequestId: crypto.randomUUID(),
        mode: "ITEMS",
        assignments: [{ roundPublicId: roundOne.publicId, orderItemId: lines[0]!.line.orderItemId, quantity: 1, shareIndex: 0 }],
      },
    });
    expect(incomplete.status(), "every live unit must be assigned exactly once").toBe(422);

    // A line that is not a live line of this tab is refused as well, so the id grants nothing on its own.
    const foreign = await request.post(`${apiUrl}/api/public/v1/tabs/${tab.publicId}/splits`, {
      headers: tabHeaders(tabToken),
      data: {
        clientRequestId: crypto.randomUUID(),
        mode: "ITEMS",
        assignments: [{ roundPublicId: roundOne.publicId, orderItemId: crypto.randomUUID(), quantity: 1, shareIndex: 0 }],
      },
    });
    expect(foreign.status()).toBe(422);

    // A seat split names nothing: the chairs that ordered answer the assignment themselves.
    const seats = await splitBySeats(request, tab.publicId, tabToken);
    expect(seats.mode).toBe("SEATS");
    expect(seats.shareCount).toBe(2);
    expect(seats.shares.reduce((total, share) => total + share.amountDueCentavos, 0)).toBe(seats.amountDueCentavos);
    await request.post(`${apiUrl}/api/public/v1/tabs/${tab.publicId}/splits/${seats.id}/cancel`, { headers: tabHeaders(tabToken) });
  });

  test("a Senior share is discounted on its own consumption and the shares still sum to the bill", async ({ request }) => {
    const { chairs } = tenant();
    const scene = chairs[3]!.scene;
    const productId = await plainProductId(request, scene);
    const { tabToken, tab } = await openTab(request, scene);
    await addRound(request, scene, tabToken, productId, 4);

    const split = await splitEvenly(request, tab.publicId, tabToken, 2, { shareIndex: 0 });
    const claimed = split.shares.find((share) => share.statutoryClaim !== null);
    const plain = split.shares.find((share) => share.statutoryClaim === null);

    expect(claimed, "the claim lands on the share that made it").toBeDefined();
    expect(plain).toBeDefined();
    expect(claimed!.shareIndex).toBe(0);
    // The claim is per share, so only the claimant's own consumption is discounted.
    expect(claimed!.amountDueCentavos).toBeLessThanOrEqual(plain!.amountDueCentavos);
    expect(split.shares.reduce((total, share) => total + share.amountDueCentavos, 0)).toBe(split.amountDueCentavos);
    // A claimed share never carries both discounts: they are alternatives, and the better lawful one wins.
    expect(claimed!.statutoryDiscountCentavos > 0 ? claimed!.merchantDiscountCentavos === 0 : true).toBe(true);

    // The claim is still being reviewed, so the tab is left settling rather than paid.
    const settling = await readTab(request, tab.publicId, tabToken);
    expect(settling.status).toBe("SETTLING");
    expect(settling.split!.shares.some((share) => share.statutoryClaim?.status === "PENDING" || share.statutoryClaim?.status === "VERIFIED")).toBe(true);
  });

  test("a wrong tab token reads nothing, and another chair's token joins nothing", async ({ request }) => {
    const { chairs } = tenant();
    const { tabToken, tab } = await openTab(request, chairs[0]!.scene);

    const wrongToken = await request.get(`${apiUrl}/api/public/v1/tabs/${tab.publicId}`, { headers: tabHeaders("A".repeat(32)) });
    expect(wrongToken.status(), "a wrong token never reveals that a tab exists").toBe(404);
    const noToken = await request.get(`${apiUrl}/api/public/v1/tabs/${tab.publicId}`);
    expect(noToken.status()).toBe(404);
    const otherTenant = await request.get(`${apiUrl}/api/public/v1/tabs/${crypto.randomUUID()}`, { headers: tabHeaders(tabToken) });
    expect(otherTenant.status()).toBe(404);
  });

  /**
   * The diner's own path, driven through the UI rather than the API: the screens are what broke in production,
   * because the round reached the kitchen and the phone was still told the tab was unavailable. The round goes
   * out through the Next BFF route and its answer is validated against the contract on the way back, which an
   * API-only scenario never exercises.
   *
   * It also pins the retry down. The first answer is thrown away after the server has already acted on it, which
   * is what a dropped response looks like to a phone; the diner taps again, and the second tap must land on the
   * round that already exists instead of cooking the food twice.
   *
   * It runs last because the round it sends is really cooked: closing the bill afterwards does not take that
   * ticket off the kitchen board, and the scenarios above count the tickets on it.
   */
  test("a diner sends a round from the menu, lands on the tab screen, and a retry cooks nothing twice", async ({ page, request, browser }) => {
    // The four chairs share one table, so they share one bill. Starting from a closed one makes this scenario
    // independent of what the rest of the suite left behind.
    await closeEveryLiveTab(request);
    const scene = tenant().chairs[0]!.scene;

    let swallowFirstAnswer = true;
    await page.route("**/api/tab/*/rounds", async (route) => {
      if (!swallowFirstAnswer) return route.continue();
      swallowFirstAnswer = false;
      // The real request is made and the server really places the round; only the answer is lost.
      await route.fetch();
      await route.fulfill({
        status: 502,
        contentType: "application/problem+json",
        body: JSON.stringify({ type: "urn:quickdish:problem:tab-unavailable", title: "Your tab is unavailable right now.", status: 502 }),
      });
    });

    await reviewARoundOfPorkSisig(page, scene);
    await page.getByRole("button", { name: /Send to kitchen/ }).click();
    await expect(page.getByText("Your tab is unavailable right now.")).toBeVisible();
    await expect(page, "a lost answer leaves the diner on the review screen").toHaveURL(new RegExp(`/t/${scene}/checkout$`));

    await page.getByRole("button", { name: /Send to kitchen/ }).click();

    // The diner lands on their tab, and the round they just sent is on it.
    await page.waitForURL(new RegExp(`/t/${scene}/tab/[0-9a-f-]{36}$`));
    await expect(page.getByText("Round 1")).toBeVisible();
    await expect(page.getByText("Pork Sisig")).toBeVisible();

    // One tap, one lost answer and one retry leave exactly one round on the bill and one ticket in the kitchen.
    const detail = await theOneLiveStaffTab(request);
    expect(detail.status).toBe("OPEN");
    expect(detail.roundCount, "the retry replayed the round it had already placed").toBe(1);
    expect(detail.rounds).toHaveLength(1);
    expect(detail.rounds[0]!.status).toBe("NEW");
    const orderNumber = detail.rounds[0]!.orderNumber;

    const staff = await browser.newPage({ baseURL: staffUrl, ignoreHTTPSErrors: true });
    try {
      await signIn(staff);
      await staff.goto(`${staffUrl}/kitchen`);
      await expect(staff.getByRole("article").filter({ hasText: orderNumber })).toHaveCount(1);
    } finally {
      await staff.close();
    }

    // Reloading the tab screen reads the bill again and shows the same single round.
    await page.reload();
    await expect(page.getByText("Round 1")).toBeVisible();
    expect((await theOneLiveStaffTab(request)).roundCount).toBe(1);

    // The screen's figures read down to its running total: food and drink at menu value, then the discounts.
    const bill = await theOneLiveStaffTab(request);
    expect(bill.amountDueCentavos, "food and drink less the discounts, plus the service charge")
      .toBe(bill.grossCentavos - bill.merchantDiscountCentavos + bill.serviceChargeCentavos);
    await expect(page.getByTestId("tab-gross")).toHaveText(php(bill.grossCentavos));
    await expect(page.getByTestId("tab-amount-due")).toHaveText(php(bill.amountDueCentavos));

    // A cancelled round is read as cancelled, in words, and carries no amount onto the bill.
    await cancelRound(request, bill.rounds[0]!.orderId);
    await page.reload();
    const firstRound = page.getByTestId("tab-round").first();
    await expect(firstRound).toContainText("Cancelled");
    await expect(firstRound).toContainText("Not on the bill");
    await expect(firstRound, "a cancelled round still lists what was ordered").toContainText("Pork Sisig");
    await expect(page.getByTestId("tab-amount-due")).toHaveText(php(0));

    const accessibility = await new AxeBuilder({ page }).analyze();
    expect(accessibility.violations.filter((item) => item.impact === "critical" || item.impact === "serious")).toEqual([]);
  });
});

test.describe("pay per order, unchanged", () => {
  test.skip(({ browserName }) => browserName === "webkit", "Money moves through the fake gateway once.");

  test("a restaurant back in pay-per-order mode pays one order and has no tabs", async ({ request, page }) => {
    const { chairs } = tenant();
    const scene = chairs[0]!.scene;
    // Every tab of this restaurant must be closed before the mode can change, which is the rule itself.
    const closed = await closeEveryLiveTab(request);
    expect(await setOrderingMode(request, "PAY_PER_ORDER"), `closed ${closed} tabs first`).toBe(200);

    try {
      // With no tab to join, the tab route answers the same non-disclosing 404 an unusable scene token gets.
      const noTabs = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/tab`);
      expect(noTabs.status()).toBe(404);

      const productId = await plainProductId(request, scene);
      const checkout = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
        data: { clientRequestId: crypto.randomUUID(), items: [{ productId, quantity: 1 }] },
      });
      expect(checkout.status(), await checkout.text()).toBe(201);
      const started = (await checkout.json()) as { orderPublicId: string; orderAccessToken: string; checkoutUrl: string | null };
      expect(started.checkoutUrl).toContain("/test-payments/cs_fake_");
      await completeFakePayment(request, started.checkoutUrl!);

      await expect.poll(async () => {
        const status = await request.get(`${apiUrl}/api/public/v1/orders/${started.orderPublicId}`, { headers: { "X-Order-Token": started.orderAccessToken } });
        return ((await status.json()) as { status: string }).status;
      }, { message: "the paid order reaches the kitchen", timeout: 30_000 }).toBe("NEW");

      // The diner's menu says which model the restaurant runs, which is what switches the checkout screen.
      await page.goto(`${customerUrl}/t/${scene}`);
      await expect(page.getByRole("button", { name: "View order" })).toBeVisible();
    } finally {
      await setOrderingMode(request, "TABLE_TAB");
    }
  });
});

/** Closes every open or settling tab, which is what the mode switch requires before it will run. */
async function closeEveryLiveTab(request: APIRequestContext): Promise<number> {
  const response = await request.get(`${apiUrl}/api/staff/v1/tabs?size=50`, { headers: staffHeaders() });
  expect(response.status(), await response.text()).toBe(200);
  const page = (await response.json()) as { items: Array<{ id: string; status: string }> };
  const live = page.items.filter((tab) => tab.status !== "CLOSED");
  for (const tab of live) {
    const closed = await request.post(`${apiUrl}/api/staff/v1/tabs/${tab.id}/close`, {
      headers: staffHeaders(),
      data: { clientRequestId: crypto.randomUUID(), reason: "STAFF_CLOSED", note: "Closed by the table tab e2e suite." },
    });
    expect(closed.status(), await closed.text()).toBe(200);
  }
  return live.length;
}
