import AxeBuilder from "@axe-core/playwright";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { expect, request as playwrightRequest, test, type APIRequestContext, type Page } from "@playwright/test";
import { apiUrl, customerUrl, fixture, signedIn, staffUrl } from "./fixtures";

const operatorKey = process.env.QUICKDISH_OPERATOR_KEY ?? "e2e-operator-key-at-least-32-characters";
const PAUSE_NOTE = "We are catching up on orders. Back in 15 minutes.";
const DEFAULT_PAUSED_MESSAGE = "The restaurant has paused new orders. Please ask a staff member for help.";

interface Settings {
  name: string;
  slug: string;
  logoImageId: string | null;
  openingHours: Array<{ dayOfWeek: number; opensAt: string; closesAt: string }>;
  openNow: boolean;
  paymentMethods: { supported: string[]; selected: string[] | null; effective: string[] };
  ordering: { acceptingOrders: boolean; pausedAt: string | null; note: string | null };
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

/**
 * The tax identity as the settings replace takes it back: the GET's own values, minus the derived `official`
 * flag the request does not accept, and with the registered name a restaurant that entered none falls back to.
 */
function taxRequest(settings: Settings) {
  const { vatRegistration, registeredName, tin, businessAddress, branchCode, birPermit, invoiceSeries } = settings.tax;
  return { vatRegistration, registeredName: registeredName ?? settings.name, tin, businessAddress, branchCode, birPermit, invoiceSeries };
}

/** The restaurant this spec reconfigures. Everything it changes is put back in afterAll. */
function tenant() {
  return fixture().tenantB;
}

function staffHeaders() {
  return { Authorization: `Bearer ${tenant().token}` };
}

/** Today's weekday in the one business zone, which is the row of the editor a diner will read. */
function manilaWeekday(): string {
  return new Intl.DateTimeFormat("en-US", { timeZone: "Asia/Manila", weekday: "long" }).format(new Date());
}

/**
 * A dish of the seeded menu that needs no choice, so an API checkout can be a one-line cart. The refusal under
 * test happens before pricing, but an accepted checkout must still be a cart the server would price.
 */
async function plainProduct(request: APIRequestContext, scene: string): Promise<string> {
  const response = await request.get(`${apiUrl}/api/public/v1/tables/${scene}/menu`);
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

async function readSettings(request: APIRequestContext): Promise<Settings> {
  const response = await request.get(`${apiUrl}/api/staff/v1/settings`, { headers: staffHeaders() });
  expect(response.status()).toBe(200);
  return await response.json() as Settings;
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
    // The settings screen can only offer what the restaurant's PayMongo setup supports, so the operator
    // provisioning route stores one. The fake gateway uses no credentials, so nothing else is affected.
    const stored = await request.put(`${apiUrl}/api/internal/v1/restaurants/${tenant().restaurantId}/paymongo-credentials`, {
      headers: { "X-Operator-Key": operatorKey },
      data: {
        environment: "TEST",
        secretKey: "sk_test_E2eSettingsSecretKey0001",
        webhookEndpointId: "hook_e2eSettings",
        webhookSecret: "whsk_E2eSettingsWebhookSecret1",
        enabledMethods: ["card", "gcash", "paymaya", "qrph"],
      },
    });
    expect(stored.status()).toBe(200);
    original = await readSettings(request);
  } finally {
    await request.dispose();
  }
});

test.afterAll(async () => {
  const request = await playwrightRequest.newContext({ ignoreHTTPSErrors: true });
  try {
    // Ordering must be open and the profile back as it was: the specs after this one share this restaurant.
    await request.post(`${apiUrl}/api/staff/v1/settings/ordering/resume`, { headers: staffHeaders() });
    await request.put(`${apiUrl}/api/staff/v1/settings`, {
      headers: staffHeaders(),
      data: {
        name: original.name,
        logoImageId: original.logoImageId,
        openingHours: original.openingHours,
        paymentMethods: original.paymentMethods.selected,
        tax: taxRequest(original),
      },
    });
  } finally {
    await request.dispose();
  }
});

test("a restaurant manages its own profile, hours and payment methods, and its pause switch stops new orders", async ({ page, request }) => {
  const { scene, slug } = tenant();
  const today = manilaWeekday();
  const newName = `${original.name} Kitchen`;

  // ----------------------------------------------------------------- an administrator edits the settings
  await signIn(page);
  await page.getByRole("link", { name: "Settings" }).click();
  await expect(page).toHaveURL(`${staffUrl}/settings`);
  await expect(page.getByRole("heading", { level: 1, name: "Restaurant settings" })).toBeVisible();
  const accessibility = await new AxeBuilder({ page }).analyze();
  expect(accessibility.violations.filter((item) => item.impact === "critical")).toEqual([]);

  await expect(page.getByText(`Your ordering code stays ${slug}, so printed QR codes keep working.`)).toBeVisible();
  await page.getByLabel("Restaurant name").fill(newName);
  await page.locator('input[type="file"]').setInputFiles({
    name: "logo.png",
    mimeType: "image/png",
    buffer: readFileSync(join(process.cwd(), "e2e", "assets", "menu", "chicken-adobo.png")),
  });
  await expect(page.getByAltText(`${newName} logo`)).toBeVisible();

  await page.getByRole("button", { name: new RegExp(`Add window\\s*on ${today}`) }).click();
  await page.getByLabel(`${today} window 1 opens at`).fill("00:00");
  await page.getByLabel(`Midnight closing for ${today} window 1`).check();

  await expect(page.getByText("Your PayMongo setup supports Card, GCash, Maya and QR Ph.")).toBeVisible();
  await page.getByRole("checkbox", { name: "Maya" }).uncheck();
  await page.getByRole("checkbox", { name: "QR Ph" }).uncheck();

  await page.getByRole("button", { name: "Save changes" }).click();
  // The privacy card holds a standing notice of its own, so the saved message is named rather than assumed
  // to be the only live region on the page.
  await expect(page.getByRole("status").filter({ hasText: "Settings saved." })).toBeVisible();

  // The save is what the server now holds, not just what the form shows.
  await page.reload();
  await expect(page.getByLabel("Restaurant name")).toHaveValue(newName);
  await expect(page.getByLabel(`${today} window 1 opens at`)).toHaveValue("00:00");
  await expect(page.getByLabel(`Midnight closing for ${today} window 1`)).toBeChecked();
  await expect(page.getByRole("checkbox", { name: "Card" })).toBeChecked();
  await expect(page.getByRole("checkbox", { name: "GCash" })).toBeChecked();
  await expect(page.getByRole("checkbox", { name: "Maya" })).not.toBeChecked();
  const saved = await readSettings(request);
  expect(saved.name).toBe(newName);
  expect(saved.paymentMethods.selected).toEqual(["card", "gcash"]);
  expect(saved.paymentMethods.effective).toEqual(["card", "gcash"]);
  expect(saved.openingHours).toHaveLength(1);
  expect(saved.openingHours[0]).toMatchObject({ opensAt: "00:00", closesAt: "24:00" });
  expect(saved.openNow).toBe(true);

  // ------------------------------------------------------------------- a diner sees the edited profile
  const diner = await page.context().newPage();
  await diner.goto(`${customerUrl}/t/${scene}`);
  await expect(diner.getByRole("heading", { level: 1, name: newName })).toBeVisible();
  await expect(diner.locator("img.cm-header__logo")).toHaveAttribute(
    "src",
    new RegExp(`^/api/public/v1/tables/${scene}/product-images/[0-9a-f-]+$`),
  );
  await expect(diner.getByText("Dine-in menu · Open until midnight")).toBeVisible();

  // The diner fills a cart while the restaurant is still taking orders.
  await diner.getByRole("button", { name: /^Mains/ }).click();
  await diner.getByRole("button", { name: "Choose options for Chicken Adobo" }).click();
  await diner.getByLabel("Steamed rice").check();
  await diner.getByRole("button", { name: /Add to order/ }).click();
  await expect(diner.getByRole("region", { name: "Your order" })).toContainText("1 item");

  // ------------------------------------------------------------------------- the administrator pauses
  await page.getByLabel("Message for diners").fill(PAUSE_NOTE);
  await page.getByRole("button", { name: "Pause ordering" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toContainText("Diners can still browse your menu");
  await dialog.getByRole("button", { name: "Pause ordering" }).click();
  await expect(page.getByText("Ordering is paused.", { exact: true })).toBeVisible();
  await expect(page.getByText(`Diners see: ${PAUSE_NOTE}`)).toBeVisible();

  // ------------------------------------------------------- the diner can still read, but cannot order
  await diner.reload();
  await expect(diner.getByRole("heading", { level: 1, name: newName })).toBeVisible();
  const notice = diner.getByRole("status").filter({ hasText: "Ordering is paused" });
  await expect(notice).toBeVisible();
  await expect(notice).toContainText(PAUSE_NOTE);
  await diner.getByRole("button", { name: /^Mains/ }).click();
  await expect(diner.getByRole("button", { name: "Chicken Adobo", exact: true })).toBeEnabled();
  await expect(diner.getByRole("button", { name: "Ordering is paused, so Chicken Adobo can't be added" }))
    .toBeDisabled();
  // The cart the diner filled before the pause is still theirs.
  await expect(diner.getByRole("region", { name: "Your order" })).toContainText("1 item");
  await expect(diner.getByRole("button", { name: "Ordering paused" })).toBeDisabled();

  await diner.goto(`${customerUrl}/t/${scene}/checkout`);
  await expect(diner.getByText("Ordering is paused").first()).toBeVisible();
  await expect(diner.getByRole("button", { name: "Ordering paused" })).toBeDisabled();
  await expect(diner.getByText("Ask a staff member when the restaurant will take orders again.")).toBeVisible();

  // The server refuses a new order itself, so nothing reaches the kitchen even without the console.
  const plain = await plainProduct(request, scene);
  const refused = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
    data: { clientRequestId: crypto.randomUUID(), items: [{ productId: plain, quantity: 1 }] },
  });
  expect(refused.status()).toBe(423);
  expect(await refused.json()).toMatchObject({
    type: "urn:quickdish:problem:ordering-paused",
    detail: PAUSE_NOTE,
  });
  const quoteRefused = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/quote`, {
    data: { items: [{ productId: plain, quantity: 1 }] },
  });
  expect(quoteRefused.status()).toBe(423);
  // The menu is never refused: that is the whole point of a pause rather than a closed restaurant.
  const menu = await request.get(`${apiUrl}/api/public/v1/tables/${scene}/menu`);
  expect(menu.status()).toBe(200);
  expect(await menu.json()).toMatchObject({ ordering: { acceptingOrders: false, message: PAUSE_NOTE } });

  // ----------------------------------------------------------------- the administrator resumes ordering
  await page.getByRole("button", { name: "Resume ordering" }).click();
  await expect(page.getByText("You're accepting orders.")).toBeVisible();
  expect((await readSettings(request)).ordering).toMatchObject({ acceptingOrders: true, pausedAt: null, note: null });

  // ------------------------------------------------------------- the diner completes the order they kept
  await diner.goto(`${customerUrl}/t/${scene}/checkout`);
  await expect(diner.getByText("Ordering is paused")).toHaveCount(0);
  await diner.getByRole("button", { name: /^Pay/ }).click();
  await expect(diner).toHaveURL(/\/test-payments\/cs_fake_/);
  await diner.getByRole("button", { name: "Complete payment" }).click();
  await expect(diner).toHaveURL(new RegExp(`^${customerUrl.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}/order/[0-9a-f-]+/return$`));
  await expect(diner.getByText(/paid|kitchen|new/i).first()).toBeVisible();
  await diner.close();
});

test("a pause carries the fixed sentence when the restaurant leaves no message of its own", async ({ request }) => {
  const { scene } = tenant();
  const plain = await plainProduct(request, scene);
  const paused = await request.post(`${apiUrl}/api/staff/v1/settings/ordering/pause`, {
    headers: staffHeaders(),
    data: {},
  });
  expect(paused.status()).toBe(200);
  expect(await paused.json()).toMatchObject({ acceptingOrders: false, note: null });

  const refused = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
    data: { clientRequestId: crypto.randomUUID(), items: [{ productId: plain, quantity: 1 }] },
  });

  expect(refused.status()).toBe(423);
  expect(await refused.json()).toMatchObject({ detail: DEFAULT_PAUSED_MESSAGE });
  const menu = await request.get(`${apiUrl}/api/public/v1/tables/${scene}/menu`);
  expect(await menu.json()).toMatchObject({ ordering: { acceptingOrders: false, message: DEFAULT_PAUSED_MESSAGE } });

  const resumed = await request.post(`${apiUrl}/api/staff/v1/settings/ordering/resume`, { headers: staffHeaders() });
  expect(resumed.status()).toBe(200);
  const accepted = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
    data: { clientRequestId: crypto.randomUUID(), items: [{ productId: plain, quantity: 1 }] },
  });
  expect(accepted.status()).toBe(201);
});

test("the settings and the pause switch are closed without a staff token", async ({ request }) => {
  expect((await request.get(`${apiUrl}/api/staff/v1/settings`)).status()).toBe(401);
  expect((await request.post(`${apiUrl}/api/staff/v1/settings/ordering/pause`, { data: {} })).status()).toBe(401);
  expect((await request.post(`${apiUrl}/api/staff/v1/settings/ordering/resume`)).status()).toBe(401);
});
