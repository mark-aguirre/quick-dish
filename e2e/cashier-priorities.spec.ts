import { expect, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";
import { apiUrl, e2eSecret, signedIn, staffUrl } from "./fixtures";

/**
 * The cashier program as a cashier works it: a cart parked and picked back up, one bill settled across two
 * tenders, and a terminal locked between customers and reopened with a PIN.
 *
 * It runs in a restaurant of its own, provisioned per run, because it opens and closes drawers and settles bills;
 * the shared fixture restaurant is what `receipts.spec.ts` and `reports.spec.ts` reconcile against. Every shift
 * this file opens, it closes.
 */
const operatorKey = process.env.QUICKDISH_OPERATOR_KEY ?? "e2e-operator-key-at-least-32-characters";
const PASSWORD = "E2e-Cashier-Program-123!";
const PIN = "482193";

interface Member { email: string; password: string }
interface Counter { slug: string; admin: Member; cashier: Member; manager: Member; cashierId: string }

let counter: Counter;

test.describe.configure({ mode: "serial" });

async function login(request: APIRequestContext, slug: string, who: Member): Promise<Record<string, string>> {
  const response = await request.post(`${apiUrl}/api/staff/v1/auth/login`, {
    data: { restaurantSlug: slug, email: who.email, password: who.password },
  });
  expect(response.status(), `sign in ${who.email}`).toBe(200);
  return { Authorization: `Bearer ${((await response.json()) as { accessToken: string }).accessToken}` };
}

async function invitationToken(request: APIRequestContext, headers: Record<string, string>, email: string): Promise<string> {
  const deadline = Date.now() + 20_000;
  while (Date.now() < deadline) {
    const response = await request.get(`${apiUrl}/api/test/v1/mail`, {
      params: { to: email },
      headers: { ...headers, "X-E2E-Secret": e2eSecret },
    });
    if (response.ok()) {
      const messages = await response.json() as Array<{ kind: string; link: string | null }>;
      const invite = messages.find((message) => message.kind === "STAFF_INVITE" && message.link);
      const token = invite ? new URL(invite.link!).searchParams.get("token") : null;
      if (token) return token;
    }
    await new Promise((resolve) => setTimeout(resolve, 500));
  }
  throw new Error(`No invitation mail arrived for ${email}`);
}

async function colleague(request: APIRequestContext, headers: Record<string, string>, slug: string, email: string, role: string): Promise<Member & { id: string }> {
  const invited = await request.post(`${apiUrl}/api/staff/v1/staff`, { headers, data: { email, displayName: `E2E ${role}`, roles: [role] } });
  expect(invited.status(), await invited.text()).toBe(201);
  const id = ((await invited.json()) as { id: string }).id;
  const accepted = await request.post(`${apiUrl}/api/staff/v1/auth/invitation/accept`, {
    data: { restaurantSlug: slug, token: await invitationToken(request, headers, email), password: PASSWORD },
  });
  expect(accepted.ok(), await accepted.text()).toBe(true);
  return { email, password: PASSWORD, id };
}

async function signIn(page: Page, slug: string, who: Member) {
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(slug);
  await page.getByLabel("Email").fill(who.email);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(who.password);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

async function openShift(page: Page, float: string) {
  await page.goto(`${staffUrl}/shift`);
  await expect(page.getByRole("heading", { name: "Shift", level: 1 })).toBeVisible({ timeout: 20_000 });
  await page.getByRole("button", { name: "Open a shift" }).click();
  await page.getByLabel("Opening float").fill(float);
  await page.getByRole("button", { name: "Open shift", exact: true }).click();
  await expect(page.getByTestId("shift-live-drawer")).toBeVisible({ timeout: 20_000 });
}

async function closeShift(page: Page, counted: string) {
  await page.goto(`${staffUrl}/shift`);
  await expect(page.getByTestId("shift-live-drawer")).toBeVisible({ timeout: 20_000 });
  await page.getByRole("button", { name: "Count and close" }).click();
  await page.getByLabel("Counted total").fill(counted);
  await page.getByRole("button", { name: "Submit count and close" }).click();
  await expect(page.getByRole("heading", { name: "Drawer counted", level: 2 })).toBeVisible({ timeout: 20_000 });
}

/** Keys one dish onto the counter screen and answers the menu value the screen showed. */
async function keyOneDish(page: Page): Promise<void> {
  await page.goto(`${staffUrl}/order-entry`);
  await expect(page.getByRole("heading", { name: "New order", level: 1 })).toBeVisible({ timeout: 20_000 });
  const menu = page.getByRole("list", { name: "Menu items" });
  await expect(menu).toBeVisible({ timeout: 20_000 });
  await menu.getByRole("button").first().click();
}

test.beforeAll(async ({ playwright }) => {
  const request = await playwright.request.newContext();
  try {
    const suffix = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 5)}`;
    const slug = `e2e-cashier-${suffix}`;
    const admin = { email: `admin-${slug}@quickdish.test`, password: PASSWORD };
    const provisioned = await request.post(`${apiUrl}/api/internal/v1/restaurants`, {
      headers: { "X-Operator-Key": operatorKey, "Idempotency-Key": `quickdish-${slug}-fixture-v1` },
      data: { slug, name: `QuickDish Counter ${suffix}`, admin: { email: admin.email, displayName: "E2E Admin", password: PASSWORD } },
    });
    expect([200, 201], await provisioned.text()).toContain(provisioned.status());
    const headers = await login(request, slug, admin);
    const cashier = await colleague(request, headers, slug, `cashier-${slug}@quickdish.test`, "CASHIER");
    const manager = await colleague(request, headers, slug, `manager-${slug}@quickdish.test`, "MANAGER");
    // One dish to sell, keyed through the API because this file is about the till rather than the menu.
    const category = await request.post(`${apiUrl}/api/staff/v1/categories`, {
      headers,
      data: { name: "Mains", position: 0, available: true },
    });
    expect(category.status(), await category.text()).toBe(201);
    const product = await request.post(`${apiUrl}/api/staff/v1/products`, {
      headers,
      data: {
        categoryId: ((await category.json()) as { id: string }).id,
        name: "Pancit Canton",
        priceCentavos: 34_200,
        position: 0,
        available: true,
        chefRecommended: false,
        taxTreatment: "VATABLE",
        statutoryDiscountEligible: true,
        modifierGroups: [],
      },
    });
    expect(product.status(), await product.text()).toBe(201);
    counter = { slug, admin, cashier, manager, cashierId: cashier.id };
  } finally {
    await request.dispose();
  }
});

test("a cashier parks a cart and picks it back up", async ({ page }) => {
  await signIn(page, counter.slug, counter.cashier);
  await openShift(page, "2000");
  await keyOneDish(page);

  await page.getByRole("button", { name: "Hold order" }).click();
  // Parking the cart clears the counter screen for the next customer; the cart itself is now on the server, which
  // the recall below proves. The screen says nothing, because the queue moving on is the confirmation.
  await expect(page.getByText("Tap an item to start this order.")).toBeVisible({ timeout: 20_000 });

  // The launcher offers the parked carts, which is where a cashier goes when the customer comes back.
  await page.goto(`${staffUrl}/order-entry?held=1`);
  const dialog = page.getByRole("dialog", { name: "Held orders" });
  await expect(dialog).toBeVisible({ timeout: 20_000 });
  await dialog.getByRole("button", { name: "Recall" }).first().click();

  // The lines come back on the counter screen, priced by the server.
  await expect(page.getByTestId("order-entry-bar-total")).toContainText("₱342.00", { timeout: 20_000 });
  await closeShift(page, "2000");
});

test("a cashier settles one bill with two tenders and reads the allocation-aware receipt", async ({ page }) => {
  await signIn(page, counter.slug, counter.cashier);
  await openShift(page, "2000");
  await keyOneDish(page);
  await page.getByRole("button", { name: "Send to kitchen" }).click();
  await expect(page.getByTestId("order-entry-created")).toBeVisible({ timeout: 20_000 });

  // Part of the bill first: the screen shows what the server says is left, never a subtraction of its own.
  await page.getByRole("button", { name: "Split the bill" }).click();
  const split = page.getByRole("dialog");
  await expect(split.getByTestId("allocation-remaining")).toContainText("₱342.00", { timeout: 20_000 });
  await split.getByRole("textbox").first().fill("200");
  await split.getByLabel(/Cash received/).fill("200");
  await split.getByRole("button", { name: /Confirm/ }).click();
  await expect(split.getByTestId("allocation-remaining")).toContainText("₱142.00", { timeout: 20_000 });

  // The rest, which settles it. Only then does the receipt exist.
  await split.getByLabel(/Cash received/).fill("142");
  await split.getByRole("button", { name: /Confirm/ }).click();
  await expect(page.getByRole("status")).toContainText("₱0.00", { timeout: 20_000 });

  await page.goto(`${staffUrl}/orders`);
  await page.getByRole("button", { name: /Pancit Canton|Order/ }).first().click();
  await page.getByRole("button", { name: "Receipt" }).click();
  const receipt = page.getByRole("dialog");
  await expect(receipt).toContainText("₱342.00", { timeout: 20_000 });
  // Both tenders are on the document, and the document still says what it is not.
  await expect(receipt).toContainText("Cash");
  await expect(receipt).toContainText("not a BIR-accredited receipt");
  await closeShift(page, "2342");
});

test("a cashier locks the terminal between customers and comes back with a PIN", async ({ page, playwright }) => {
  const request = await playwright.request.newContext();
  try {
    const headers = await login(request, counter.slug, counter.cashier);
    const set = await request.post(`${apiUrl}/api/staff/v1/staff/${counter.cashierId}/terminal-pin`, {
      headers,
      data: { clientRequestId: crypto.randomUUID(), code: PIN },
    });
    expect([200, 201], await set.text()).toContain(set.status());
  } finally {
    await request.dispose();
  }

  await signIn(page, counter.slug, counter.cashier);
  await page.goto(`${staffUrl}/home`);
  await page.getByRole("button", { name: "Lock screen" }).click();

  const locked = page.getByTestId("terminal-locked");
  await expect(locked.getByRole("heading", { name: "Screen locked" })).toBeVisible({ timeout: 20_000 });
  // A wrong code is refused without ending the shift, so the cashier types it again.
  await locked.getByLabel("Terminal PIN").fill("000000");
  await locked.getByRole("button", { name: "Unlock" }).click();
  await expect(locked.getByRole("alert")).toBeVisible({ timeout: 20_000 });
  await expect(page).toHaveURL(/\/home/);

  await locked.getByLabel("Terminal PIN").fill(PIN);
  await locked.getByRole("button", { name: "Unlock" }).click();

  await expect(page.getByTestId("terminal-locked")).toBeHidden({ timeout: 20_000 });
  await expect(page.getByRole("heading", { name: "Cashier home", level: 1 })).toBeVisible();
});
