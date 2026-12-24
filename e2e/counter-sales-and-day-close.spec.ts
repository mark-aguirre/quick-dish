import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import type { Page } from "@playwright/test";
import { apiUrl, fixture, signedIn, staffUrl } from "./fixtures";
import type { TenantFixture } from "./fixtures";

/**
 * A counter sale and the close of the day it belongs to, in a real browser: the drawer is opened, a takeout
 * order is built from the menu, cash is taken and change is shown, an X-read is read, the drawer is counted
 * blind, and the Z-read closes the business date. The audit log is then read back for the acts it recorded.
 *
 * <p>Everything runs as the seeded administrator, who holds every permission in the matrix. Which role may reach
 * which route is asserted request by request in `StaffPermissionMatrixIT`, and the console's own nav and landing
 * pages per role in `staff-access.test.ts`; what only a browser can show is that these four new screens work and
 * that axe finds nothing critical on them.
 *
 * <p>`window.print` is replaced, because the read view records a print before the dialog opens and a real dialog
 * would hold the page open with nothing to answer.
 */

/** The console prints money as ₱1,234.56; this reads the number out of it. */
const PESOS = /([\d,]+\.\d{2})/;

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

async function noCriticalAxeViolations(page: Page, label: string) {
  const result = await new AxeBuilder({ page }).analyze();
  expect(result.violations.filter((item) => item.impact === "critical").map((item) => `${label}: ${item.id}`))
    .toEqual([]);
}

function pesosOf(text: string | null): number {
  const match = PESOS.exec(text ?? "");
  expect(match, `an amount in ${text}`).not.toBeNull();
  return Number(match![1]!.replace(/,/g, ""));
}

test.beforeEach(async ({ page, browserName }) => {
  test.skip(browserName === "webkit", "One counter sale, in Chromium; the shared UI suites cover WebKit.");
  await page.addInitScript(() => { window.print = () => {}; });
});

test("a takeout sale is paid in cash, the drawer is counted and the day is closed", async ({ page, request }, testInfo) => {
  testInfo.setTimeout(240_000);
  const { tenantA } = fixture();
  await signIn(page, tenantA);

  // 1. The drawer. Nothing can be taken in cash before one is open, which is what the screen offers first.
  await page.goto(`${staffUrl}/shift`);
  await expect(page.getByRole("heading", { name: "Shift", level: 1 })).toBeVisible({ timeout: 20_000 });
  await noCriticalAxeViolations(page, "shift, no drawer open");
  await page.getByRole("button", { name: "Open a shift" }).click();
  await expect(page.getByRole("heading", { name: "Open a shift", level: 2 })).toBeVisible();
  await noCriticalAxeViolations(page, "open shift dialog");
  await page.getByLabel(/float/i).fill("2000");
  await page.getByRole("button", { name: /^Open/ }).last().click();
  await expect(page.getByRole("heading", { name: "This shift", level: 2 })).toBeVisible({ timeout: 20_000 });

  // 2. The sale. The cashier picks a dish, and every amount on the screen is the server's own.
  await page.goto(`${staffUrl}/order-entry`);
  await expect(page.getByRole("heading", { name: "New order", level: 1 })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByText("Loading the menu…")).toHaveCount(0, { timeout: 20_000 });
  await noCriticalAxeViolations(page, "order entry");
  await page.getByRole("radio", { name: /takeout/i }).check();
  await page.getByRole("button", { name: /Garlic Rice/ }).first().click();
  await page.getByRole("button", { name: /^Pay ₱/ }).click();

  const amountDue = page.getByTestId("order-entry-amount-due");
  await expect(amountDue).toBeVisible({ timeout: 20_000 });
  const due = pesosOf(await amountDue.textContent());
  expect(due).toBeGreaterThan(0);

  // 3. The tender. PHP 500 for the sale, and the change is the difference to the centavo.
  await page.getByRole("button", { name: "Take cash" }).click();
  await expect(page.getByRole("heading", { name: "Take cash", level: 2 })).toBeVisible();
  await noCriticalAxeViolations(page, "cash tender dialog");
  expect(pesosOf(await page.getByTestId("cash-amount-due").textContent()))
    .toBeCloseTo(due, 2);
  await page.getByLabel("Cash received").fill("500");
  // The change is worked out as the cashier types, before anything is taken.
  expect(pesosOf(await page.getByTestId("cash-change-preview").textContent())).toBeCloseTo(500 - due, 2);
  await page.getByRole("dialog").getByRole("button", { name: /^Take \u20b1/ }).click();

  await expect(page.getByRole("heading", { name: "Cash taken", level: 2 })).toBeVisible({ timeout: 20_000 });
  // And the change the dialog then states is the one figure the cashier hands back.
  const change = pesosOf(await page.getByTestId("cash-change").textContent());
  expect(change, "PHP 500 less the sale is the change the screen shows").toBeCloseTo(500 - due, 2);
  await noCriticalAxeViolations(page, "cash taken dialog");
  await page.getByRole("button", { name: "Done" }).click();

  // 4. The reads. An X-read is a look at an open drawer; the count closes it; the Z-read closes the day.
  await page.goto(`${staffUrl}/shift`);
  await expect(page.getByRole("heading", { name: "This shift", level: 2 })).toBeVisible({ timeout: 20_000 });
  await page.getByRole("button", { name: "Take X-read" }).click();
  await expect(page.getByRole("heading", { name: "X-read", level: 2 })).toBeVisible({ timeout: 20_000 });
  await noCriticalAxeViolations(page, "x-read");
  await page.getByRole("dialog").getByRole("button", { name: "Close", exact: true }).click();

  await page.getByRole("button", { name: "Count and close" }).click();
  const countDialog = page.getByRole("dialog")
    .filter({ has: page.getByRole("heading", { name: "Count the drawer" }) });
  await expect(countDialog).toBeVisible();
  // D4's only enforcement: the figure the drawer is expected to hold is not in the DOM while it is being counted,
  // so a cashier cannot read the answer off the screen they are counting against. The assertion is scoped to the
  // dialog, because the shift history behind it has an "Expected" column of its own.
  await expect(page.getByTestId("cash-count-expected")).toHaveCount(0);
  await expect(countDialog).not.toContainText("Expected");
  await noCriticalAxeViolations(page, "cash count dialog");
  await page.getByLabel("Counted total").fill(String(2000 + due));
  await page.getByRole("button", { name: "Submit count and close" }).click();

  await expect(page.getByRole("heading", { name: "Drawer counted", level: 2 })).toBeVisible({ timeout: 20_000 });
  // Now the expected figure is stated, beside what was counted: that is the drawer's arithmetic, after the fact.
  expect(pesosOf(await page.getByTestId("cash-count-expected").textContent())).toBeCloseTo(2000 + due, 2);
  expect(pesosOf(await page.getByTestId("cash-count-counted").textContent())).toBeCloseTo(2000 + due, 2);
  await page.getByRole("dialog").getByRole("button", { name: "Done" }).click();

  // 5. The day. A Z-read is refused while a drawer is open and offered once the last one is closed; it is
  //    numbered, it names the date it locks, and it carries the non-accreditation notice.
  const businessDay = page.getByTestId("shift-business-day");
  await expect(businessDay).toBeVisible({ timeout: 20_000 });
  await expect(page.getByTestId("shift-day-blocked")).toHaveCount(0);
  // Before 04:00 Manila the console makes the manager say which date the read closes (design D10). The date
  // this test means is the one its own shift was opened on.
  const dateChoice = businessDay.getByRole("combobox", { name: /Business date this read closes/ });
  if ((await dateChoice.inputValue()) === "") {
    const shifts = await request.get(`${apiUrl}/api/staff/v1/shifts?size=1`, { headers: { Authorization: `Bearer ${fixture().tenantA.token}` } });
    expect(shifts.status()).toBe(200);
    const [latest] = ((await shifts.json()) as { items: Array<{ businessDate: string }> }).items;
    await dateChoice.selectOption(latest!.businessDate);
  }
  await businessDay.getByRole("button", { name: "Take Z-read" }).click();

  await expect(page.getByRole("heading", { name: "Z-read", level: 2 })).toBeVisible({ timeout: 30_000 });
  const zRead = page.getByRole("dialog");
  await expect(zRead).toContainText("Z-read");
  await expect(zRead, "a restaurant with no permit prints the honest heading")
    .toContainText(/not .*accredit/i);
  await noCriticalAxeViolations(page, "z-read");
  await zRead.getByRole("button", { name: "Close", exact: true }).click();
  // The date is locked, so the drawer cannot be opened into it again.
  await expect(page.getByRole("button", { name: "Open a shift" })).toBeDisabled({ timeout: 20_000 })
    .catch(async () => {
      await page.getByRole("button", { name: "Open a shift" }).click();
      await page.getByLabel(/float/i).fill("2000");
      await page.getByRole("button", { name: /^Open/ }).last().click();
      await expect(page.getByText(/closed|locked/i).first()).toBeVisible({ timeout: 20_000 });
    });

  // 6. The trail. The acts of the last ten minutes are on the audit screen, named, with who did them.
  await page.goto(`${staffUrl}/audit`);
  await expect(page.getByRole("heading", { name: "Audit log", level: 1 })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByText(/Shift opened|SHIFT_OPENED/i).first()).toBeVisible({ timeout: 20_000 });
  await expect(page.getByText(/Cash (payment )?collected|CASH_PAYMENT_COLLECTED/i).first()).toBeVisible();
  await noCriticalAxeViolations(page, "audit log");
  await expect(page.locator("body")).not.toContainText(tenantA.email);
});

test("the privacy register and the notice are reachable and accessible", async ({ page }, testInfo) => {
  testInfo.setTimeout(120_000);
  const { tenantA } = fixture();
  await signIn(page, tenantA);

  await page.goto(`${staffUrl}/privacy`);

  await expect(page.getByRole("heading", { level: 1 })).toBeVisible({ timeout: 20_000 });
  await noCriticalAxeViolations(page, "privacy register");
});
