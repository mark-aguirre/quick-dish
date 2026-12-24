import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";
import { apiUrl, e2eSecret, signedIn, staffUrl } from "./fixtures";

/**
 * The drawer in depth: money moved in and out, a count that is off, who may approve it, one open drawer at a
 * time, and the Z-read being a manager's act. `counter-sales-and-day-close.spec.ts` covers the happy path.
 *
 * A Z-read locks the business date for the whole restaurant, and that spec takes one against the shared
 * fixture restaurant, so these tests run in a restaurant of their own, provisioned per run. Every shift a
 * test opens, the test closes.
 */
const operatorKey = process.env.QUICKDISH_OPERATOR_KEY ?? "e2e-operator-key-at-least-32-characters";
const PASSWORD = "E2e-Drawer-Only-123!";

interface Member { email: string; password: string }
interface Drawer { slug: string; admin: Member; cashier: Member; manager: Member }

let drawer: Drawer;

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

async function colleague(request: APIRequestContext, headers: Record<string, string>, slug: string, email: string, role: string): Promise<Member> {
  const invited = await request.post(`${apiUrl}/api/staff/v1/staff`, { headers, data: { email, displayName: `E2E ${role}`, roles: [role] } });
  expect(invited.status(), await invited.text()).toBe(201);
  const accepted = await request.post(`${apiUrl}/api/staff/v1/auth/invitation/accept`, {
    data: { restaurantSlug: slug, token: await invitationToken(request, headers, email), password: PASSWORD },
  });
  expect(accepted.ok(), await accepted.text()).toBe(true);
  return { email, password: PASSWORD };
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

async function noCriticalAxeViolations(page: Page, label: string) {
  const result = await new AxeBuilder({ page }).analyze();
  expect(result.violations.filter((item) => item.impact === "critical").map((item) => `${label}: ${item.id}`)).toEqual([]);
}

async function openShift(page: Page, float: string) {
  await page.goto(`${staffUrl}/shift`);
  await expect(page.getByRole("heading", { name: "Shift", level: 1 })).toBeVisible({ timeout: 20_000 });
  await page.getByRole("button", { name: "Open a shift" }).click();
  await page.getByLabel("Opening float").fill(float);
  await page.getByRole("button", { name: "Open shift", exact: true }).click();
  await expect(page.getByRole("heading", { name: "This shift", level: 2 })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByTestId("shift-live-drawer")).toBeVisible();
}

async function countAndClose(page: Page, counted: string) {
  await page.getByRole("button", { name: "Count and close" }).click();
  await page.getByLabel("Counted total").fill(counted);
  await page.getByRole("button", { name: "Submit count and close" }).click();
  await expect(page.getByRole("heading", { name: "Drawer counted", level: 2 })).toBeVisible({ timeout: 20_000 });
}

async function recordMovement(page: Page, direction: "Money in" | "Money out", amount: string, reason: string) {
  await page.getByRole("button", { name: "Record money in or out" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByRole("heading", { name: "Record a drawer movement" })).toBeVisible();
  await dialog.getByRole("radio", { name: direction }).check();
  await dialog.getByLabel("Amount").fill(amount);
  await dialog.getByRole("combobox", { name: "Reason" }).selectOption({ label: reason });
  await dialog.getByRole("button", { name: "Record movement" }).click();
}

test.beforeAll(async ({ playwright }) => {
  const request = await playwright.request.newContext();
  try {
    const suffix = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 5)}`;
    const slug = `e2e-drawer-${suffix}`;
    const admin = { email: `admin-${slug}@quickdish.test`, password: PASSWORD };
    const provisioned = await request.post(`${apiUrl}/api/internal/v1/restaurants`, {
      headers: { "X-Operator-Key": operatorKey, "Idempotency-Key": `quickdish-${slug}-fixture-v1` },
      data: { slug, name: `QuickDish Drawer ${suffix}`, admin: { email: admin.email, displayName: "E2E Admin", password: PASSWORD } },
    });
    expect([200, 201], await provisioned.text()).toContain(provisioned.status());
    const headers = await login(request, slug, admin);
    const cashier = await colleague(request, headers, slug, `cashier-${slug}@quickdish.test`, "CASHIER");
    const manager = await colleague(request, headers, slug, `manager-${slug}@quickdish.test`, "MANAGER");
    drawer = { slug, admin, cashier, manager };
  } finally {
    await request.dispose();
  }
});

test.beforeEach(async ({ page, browserName }) => {
  test.skip(browserName === "webkit", "Drawer depth, in Chromium; the shared UI suites cover WebKit.");
  await page.addInitScript(() => { window.print = () => {}; });
});

test("money in and out moves the expected cash, and a second drawer is refused while one is open", async ({ page, request }, testInfo) => {
  testInfo.setTimeout(180_000);
  await signIn(page, drawer.slug, drawer.admin);
  await openShift(page, "1000");

  await recordMovement(page, "Money in", "300", "Float top-up");
  await expect(page.getByText("The movement is on the record.")).toBeVisible({ timeout: 20_000 });
  await recordMovement(page, "Money out", "100", "Petty cash");
  await expect(page.getByTestId("shift-movements").locator("li")).toHaveCount(2, { timeout: 20_000 });
  const live = page.getByTestId("shift-live-drawer");
  await expect(live).toContainText(/Money in\s*.*300\.00/);
  await expect(live).toContainText(/Money out\s*-.*100\.00/);
  await expect(page.getByTestId("shift-movements")).toContainText("Float top-up");
  await expect(page.getByTestId("shift-movements")).toContainText("Petty cash");

  // The X-read states what the drawer should hold: 1,000 + 300 - 100.
  await page.getByRole("button", { name: "Take X-read" }).click();
  await expect(page.getByRole("heading", { name: "X-read", level: 2 })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("dialog")).toContainText(/Expected in drawer\s*.*1,200\.00/);
  await noCriticalAxeViolations(page, "x-read with movements");
  await page.getByRole("dialog").getByRole("button", { name: "Close", exact: true }).click();

  // A second open shift on the same drawer is refused by the API, with the contract's own problem type.
  const headers = await login(request, drawer.slug, drawer.admin);
  const second = await request.post(`${apiUrl}/api/staff/v1/shifts`, {
    headers,
    data: { clientRequestId: crypto.randomUUID(), openingFloatCentavos: 5000 },
  });
  expect(second.status()).toBe(409);
  expect(await second.text()).toContain("shift-already-open");
  const current = await request.get(`${apiUrl}/api/staff/v1/shifts/current`, { headers });
  const body = await current.json() as { drawer: { paidInCentavos: number; paidOutCentavos: number } };
  expect(body.drawer).toMatchObject({ paidInCentavos: 30000, paidOutCentavos: 10000 });

  // An exact count closes it with nothing left to approve.
  await countAndClose(page, "1200");
  expect(await page.getByTestId("cash-count-expected").textContent()).toMatch(/1,200\.00/);
  await expect(page.getByTestId("cash-count-approval-needed")).toHaveCount(0);
  await expect(page.getByTestId("cash-count-verdict")).toContainText("Exact");
  await page.getByRole("dialog").getByRole("button", { name: "Done" }).click();
  await expect(page.getByTestId("shift-none-open")).toBeVisible({ timeout: 20_000 });
});

test("a cashier's short count needs a manager, who alone can approve it", async ({ page, browser, request }, testInfo) => {
  testInfo.setTimeout(240_000);
  await signIn(page, drawer.slug, drawer.cashier);
  await openShift(page, "500");

  // A cashier holds a drawer adjustment only through a manager standing there; their own sign-in does not count.
  await recordMovement(page, "Money out", "50", "Supplier payment");
  const override = page.getByRole("dialog").filter({ has: page.getByRole("heading", { name: "Ask a manager to approve" }) });
  await expect(override).toBeVisible({ timeout: 20_000 });
  await noCriticalAxeViolations(page, "manager override prompt");
  await override.getByLabel("Manager email").fill(drawer.cashier.email);
  await override.getByLabel("Manager password").fill(drawer.cashier.password);
  await override.getByRole("button", { name: "Approve", exact: true }).click();
  await expect(override.getByRole("alert")).toBeVisible({ timeout: 20_000 });
  await override.getByLabel("Manager email").fill(drawer.manager.email);
  await override.getByLabel("Manager password").fill(drawer.manager.password);
  await override.getByRole("button", { name: "Approve", exact: true }).click();
  await expect(page.getByText("The movement is on the record.")).toBeVisible({ timeout: 20_000 });
  // The movement is the cashier's own act; the manager who approved it is named in the audit trail (checked below).
  await expect(page.getByTestId("shift-movements")).toContainText("E2E CASHIER");

  // Expected is 500 - 50 = 450; counting 400 is short by 50, beyond the 20 tolerance.
  await countAndClose(page, "400");
  await expect(page.getByTestId("cash-count-verdict")).toContainText("Short");
  await expect(page.getByTestId("cash-count-approval-needed")).toBeVisible();
  expect(await page.getByTestId("cash-count-expected").textContent()).toMatch(/450\.00/);
  await page.getByRole("dialog").getByRole("button", { name: "Done" }).click();

  const cashierHeaders = await login(request, drawer.slug, drawer.cashier);
  const shifts = await request.get(`${apiUrl}/api/staff/v1/shifts?size=5`, { headers: cashierHeaders });
  const unapproved = ((await shifts.json()) as { items: Array<{ id: string; varianceCentavos: number | null; varianceApproved: boolean }> })
    .items.find((item) => item.varianceCentavos === -5000);
  expect(unapproved, "the short shift is in the history").toBeDefined();
  expect(unapproved!.varianceApproved).toBe(false);

  // The cashier sees it waiting and has no way to approve it, in the browser or at the API.
  const history = page.getByTestId("shift-history");
  await expect(history).toContainText("Waiting for a manager");
  await expect(history.getByRole("button", { name: "Approve" })).toHaveCount(0);
  const refused = await request.post(`${apiUrl}/api/staff/v1/shifts/${unapproved!.id}/variance-approval`, {
    headers: cashierHeaders,
    data: { clientRequestId: crypto.randomUUID() },
  });
  expect(refused.status()).toBe(403);

  // A manager approves it from the same history.
  const managerPage = await browser.newPage({ baseURL: staffUrl, ignoreHTTPSErrors: true });
  try {
    await signIn(managerPage, drawer.slug, drawer.manager);
    await managerPage.goto(`${staffUrl}/shift`);
    const managerHistory = managerPage.getByTestId("shift-history");
    await expect(managerHistory.getByRole("button", { name: "Approve" })).toHaveCount(1, { timeout: 20_000 });
    await managerHistory.getByRole("button", { name: "Approve" }).click();
    await expect(managerPage.getByText("The variance is approved and on the record.")).toBeVisible({ timeout: 20_000 });
    await expect(managerHistory.getByRole("button", { name: "Approve" })).toHaveCount(0, { timeout: 20_000 });
    await managerPage.goto(`${staffUrl}/audit`);
    await expect(managerPage.getByRole("heading", { name: "Audit log", level: 1 })).toBeVisible({ timeout: 20_000 });
    await expect(managerPage.getByText("Approved by E2E MANAGER").first()).toBeVisible({ timeout: 20_000 });
  } finally {
    await managerPage.close();
  }
  const after = await request.get(`${apiUrl}/api/staff/v1/shifts/${unapproved!.id}`, { headers: cashierHeaders });
  expect(await after.json()).toMatchObject({ varianceApproved: true });
});

test("a cashier cannot take a Z-read, and the console does not offer it", async ({ page, request }) => {
  const headers = await login(request, drawer.slug, drawer.cashier);
  const today = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Manila" }).format(new Date());
  const refused = await request.post(`${apiUrl}/api/staff/v1/z-reads`, {
    headers,
    data: { clientRequestId: crypto.randomUUID(), businessDate: today },
  });
  expect(refused.status()).toBe(403);
  expect((await request.get(`${apiUrl}/api/staff/v1/z-reads`, { headers })).status()).toBe(403);

  await signIn(page, drawer.slug, drawer.cashier);
  await page.goto(`${staffUrl}/shift`);
  await expect(page.getByRole("heading", { name: "Shift", level: 1 })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("heading", { name: "This shift", level: 2 })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("button", { name: "Take Z-read" })).toHaveCount(0);
  await expect(page.getByTestId("shift-business-day")).toHaveCount(0);
  await noCriticalAxeViolations(page, "cashier shift screen");
});
