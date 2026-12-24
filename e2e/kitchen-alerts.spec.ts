import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";
import { apiUrl, e2eSecret, fixture, signedIn, staffUrl } from "./fixtures";
import type { TenantFixture } from "./fixtures";

/**
 * Kitchen alerts, the printed ticket and station routing. Every scenario needs a real paid order, so each one
 * pays through the fake gateway once, in Chromium: what is under test is the board's own alert state and the
 * printed document, not how a second engine lays either out.
 *
 * `window.print` is replaced in every console context: the board records a print before the dialog opens, so
 * the recording is what this suite asserts, and a real dialog would hold the page open with nothing to answer.
 */

function authHeaders(token: string) {
  return { Authorization: `Bearer ${token}` };
}

async function signIn(page: Page, tenant: TenantFixture) {
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(tenant.slug);
  await page.getByLabel("Email").fill(tenant.email);
  await page.locator('input[name="password"]').fill(tenant.password);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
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

/** Orders one dish through the API, pays it through the fake gateway and answers the diner's order number. */
async function payForOneDish(request: APIRequestContext, scene: string, dish: string): Promise<string> {
  const productId = await plainProduct(request, scene, dish);
  const started = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
    data: { clientRequestId: crypto.randomUUID(), items: [{ productId, quantity: 2 }] },
  });
  expect(started.status(), await started.text()).toBe(201);
  const order = await started.json() as { orderPublicId: string; orderAccessToken: string; checkoutUrl: string };
  const sessionId = /\/test-payments\/(cs_fake_[A-Za-z0-9_]+)/.exec(order.checkoutUrl)?.[1];
  expect(sessionId, `a fake checkout url, got ${order.checkoutUrl}`).toBeDefined();
  const completed = await request.post(`${apiUrl}/api/test/v1/payments/${sessionId}/complete`, {
    headers: { "X-E2E-Secret": e2eSecret },
  });
  expect(completed.status(), await completed.text()).toBe(200);
  const status = await request.get(`${apiUrl}/api/public/v1/orders/${order.orderPublicId}`, {
    headers: { "X-Order-Token": order.orderAccessToken },
  });
  expect(status.status()).toBe(200);
  return ((await status.json()) as { orderNumber: string }).orderNumber;
}

async function noCriticalAxeViolations(page: Page, label: string) {
  const result = await new AxeBuilder({ page }).analyze();
  expect(result.violations.filter((item) => item.impact === "critical").map((item) => `${label}: ${item.id}`)).toEqual([]);
}

const badge = (page: Page) => page.locator("[data-new-badge]");

test.beforeEach(async ({ page, browserName }) => {
  test.skip(browserName === "webkit", "Each scenario pays once, in Chromium; the shared UI suites cover WebKit.");
  await page.addInitScript(() => { window.print = () => {}; });
});

// 1. The device's own alert state: the preference survives a reload, the browser's block is stated honestly,
//    and a badge counts only what arrived after the board was loaded.
test("the sound preference persists, and only an arrival after the first load raises an alert", async ({ page, request }, testInfo) => {
  testInfo.setTimeout(180_000);
  const { tenantA } = fixture();
  await signIn(page, tenantA);
  await page.goto(`${staffUrl}/kitchen`);

  // Sound is off until someone asks for it, and the board says so rather than being silently mute.
  await expect(page.getByText("Alerts muted")).toBeVisible({ timeout: 20_000 });
  await page.getByRole("button", { name: "Sound off" }).click();
  await expect(page.getByRole("button", { name: "Sound on" })).toBeVisible();

  // The preference is this device's, so it is still on after a reload.
  await page.reload();
  await expect(page.getByRole("button", { name: "Sound on" })).toBeVisible({ timeout: 20_000 });

  // Nothing on the board at the first load is news: no badge and no title counter.
  await expect(badge(page)).toHaveCount(0);
  expect(await page.title()).not.toMatch(/^\(\d+\)/);
  await noCriticalAxeViolations(page, "kitchen board");

  const orderNumber = await payForOneDish(request, tenantA.scene, "Garlic Rice");
  await expect(page.getByText(`Order #${orderNumber}`)).toBeVisible({ timeout: 30_000 });
  await expect(badge(page)).toHaveText("1");
  await expect(badge(page)).toHaveAttribute("aria-label", "1 new order");
  await expect.poll(async () => await page.title()).toMatch(/^\(1\) /);

  // The same order changing status is not a second arrival.
  await page.getByRole("button", { name: `Start order ${orderNumber}` }).click();
  await expect(page.getByRole("button", { name: `Complete order ${orderNumber}` })).toBeVisible();
  await expect(badge(page)).toHaveText("1");

  // Looking at the new orders is what clears the count, for the badge and the tab title alike.
  await page.getByRole("button", { name: "Jump to new orders" }).click();
  await expect(badge(page)).toHaveCount(0);
  await expect.poll(async () => await page.title()).not.toMatch(/^\(\d+\)/);
});

// 2. The printed ticket: what it carries, the paper it is sized for, and the copy that says it is a copy.
test("the kitchen prints a ticket from the board, and the next copy is marked a reprint", async ({ page, request }, testInfo) => {
  testInfo.setTimeout(180_000);
  const { tenantA } = fixture();
  const orderNumber = await payForOneDish(request, tenantA.scene, "Garlic Rice");
  await signIn(page, tenantA);
  await page.goto(`${staffUrl}/kitchen`);
  await expect(page.getByText(`Order #${orderNumber}`)).toBeVisible({ timeout: 30_000 });

  const pageCount = page.context().pages().length;
  await page.getByRole("button", { name: `Print ticket for ${orderNumber}` }).click();
  const ticket = page.frameLocator('iframe[title="Kitchen ticket being printed"]');

  await expect(ticket.getByTestId("kitchen-ticket-order")).toHaveText(orderNumber, { timeout: 20_000 });
  expect(page.context().pages()).toHaveLength(pageCount);
  await expect(ticket.getByTestId("kitchen-ticket-banner")).toHaveText("NEW TICKET");
  await expect(ticket.getByText("Garlic Rice")).toBeVisible();
  await expect(ticket.getByText("Table", { exact: true })).toBeVisible();
  await expect(ticket.getByText("Received")).toBeVisible();
  // The paper size is a rule in the document, which is all a test can read about a printer.
  expect(await ticket.locator("style").first().textContent()).toContain("@page");
  // A kitchen ticket carries no money.
  expect(await ticket.locator("[data-testid='kitchen-ticket']").innerText()).not.toMatch(/₱|PHP/);
  await noCriticalAxeViolations(page, "kitchen ticket");

  // The device recorded the print, so another click reloads the hidden frame and labels the copy honestly.
  await page.getByRole("button", { name: `Print ticket for ${orderNumber}` }).click();
  await expect(ticket.getByTestId("kitchen-ticket-banner")).toHaveText("REPRINT", { timeout: 20_000 });
  expect(page.context().pages()).toHaveLength(pageCount);
});

// 3. Station routing: an administrator adds a station, assigns a category to it, and the board filters by it.
test("an administrator routes a category to a station, and the board filters to that station", async ({ page, request }, testInfo) => {
  testInfo.setTimeout(240_000);
  const { tenantA } = fixture();
  const stationName = `E2E Bar ${Date.now()}`;
  let stationId: string | undefined;

  try {
    await signIn(page, tenantA);

    // The station is created where an administrator manages it.
    await page.goto(`${staffUrl}/settings`);
    const card = page.getByTestId("stations-card");
    await expect(card).toBeVisible({ timeout: 20_000 });
    await card.getByLabel("Station name").fill(stationName);
    await card.getByRole("button", { name: "Add station" }).click();
    await expect(page.getByText(`${stationName} is a station now.`)).toBeVisible({ timeout: 20_000 });

    const list = await request.get(`${apiUrl}/api/staff/v1/kitchen/stations`, { headers: authHeaders(tenantA.token) });
    expect(list.status()).toBe(200);
    const stations = await list.json() as { stations: Array<{ id: string; name: string }> };
    stationId = stations.stations.find((station) => station.name === stationName)?.id;
    expect(stationId, "the station the console just created").toBeDefined();

    // A category is assigned to it on the Categories page, which is the only assignment surface.
    await page.goto(`${staffUrl}/categories`);
    await page.getByRole("article", { name: "Drinks" }).getByRole("button", { name: "Edit category" }).click();
    await page.getByLabel("Station").selectOption(stationId!);
    await page.getByRole("button", { name: "Save category" }).click();
    await expect(page.getByText(/Category saved/)).toBeVisible({ timeout: 20_000 });

    // An order of food only belongs to the default station, so the bar board must not show it.
    const orderNumber = await payForOneDish(request, tenantA.scene, "Garlic Rice");
    await page.goto(`${staffUrl}/kitchen`);
    await expect(page.getByText(`Order #${orderNumber}`)).toBeVisible({ timeout: 30_000 });

    // The picker is named "Board" now that a station may keep one of its own; a station that stays on the
    // kitchen board, which is what this one is, filters that board down to its lines exactly as before.
    await page.getByLabel("Board").selectOption(stationId!);
    await expect(page.getByText(`Order #${orderNumber}`)).toHaveCount(0);

    await page.getByLabel("Board").selectOption("all");
    await expect(page.getByText(`Order #${orderNumber}`)).toBeVisible();
  } finally {
    // The specs after this one share this restaurant: the station goes, which returns Drinks to the default.
    if (stationId) {
      await request.delete(`${apiUrl}/api/staff/v1/kitchen/stations/${stationId}`, { headers: authHeaders(tenantA.token) });
    }
  }
});
