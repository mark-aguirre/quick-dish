import { expect, test, type Page } from "@playwright/test";
import { openPage, requireWrites } from "./helpers";

// The cash drawer: open a shift, move money in and out, read the expected cash, count and close. Opening a
// shift changes real cashier state on the account, so the suite first checks whether a shift is already open
// and, if so, skips every test rather than disturb it. A shift the suite opens is always closed again, by
// afterAll if a test failed, with a count equal to what the drawer should hold. Closed shifts stay in the
// shift history (the product has no delete), which is the known accumulation for this suite.
// Never taken here: the Z-read, which locks the business date for the whole restaurant.
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const FLOAT = 100;
let shiftWasOpen = false;
let opened = false;
let closed = false;
/** What the drawer should hold, in pesos, tracked as the suite moves money so afterAll can count it exactly. */
let expectedPesos = FLOAT;

const openShiftPage = (page: Page) => openPage(page, "/shift", /^shift$/i);
const noneOpen = (page: Page) => page.getByTestId("shift-none-open");

/** The shift screen shows either "No shift is open" or the live drawer; wait for whichever it settles on. */
async function settle(page: Page): Promise<"none" | "open"> {
  await openShiftPage(page);
  const live = page.getByTestId("shift-live-drawer");
  await expect(noneOpen(page).or(live)).toBeVisible({ timeout: 30_000 });
  return (await live.isVisible()) ? "open" : "none";
}

async function countAndClose(page: Page, counted: number) {
  await page.getByRole("button", { name: "Count and close" }).click();
  await page.getByLabel("Counted total").fill(String(counted));
  await page.getByRole("button", { name: "Submit count and close" }).click();
  await expect(page.getByRole("heading", { name: "Drawer counted", level: 2 })).toBeVisible({ timeout: 30_000 });
}

async function recordMovement(page: Page, direction: "Money in" | "Money out", amount: number, reason: string) {
  await page.getByRole("button", { name: "Record money in or out" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByRole("heading", { name: "Record a drawer movement" })).toBeVisible();
  await dialog.getByRole("radio", { name: direction }).check();
  await dialog.getByLabel("Amount").fill(String(amount));
  await dialog.getByRole("combobox", { name: "Reason" }).selectOption({ label: reason });
  await dialog.getByRole("button", { name: "Record movement" }).click();
}

test.describe("shift and cash drawer", () => {
  test.beforeAll(() => requireWrites());

  test.afterAll(async ({ browser }) => {
    test.setTimeout(120_000);
    if (!opened || closed) return;
    const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL: test.info().project.use.baseURL });
    const page = await ctx.newPage();
    try {
      if ((await settle(page)) === "open") {
        await countAndClose(page, expectedPesos);
        await page.getByRole("dialog").getByRole("button", { name: "Done" }).click();
        await expect(noneOpen(page)).toBeVisible({ timeout: 30_000 });
      }
    } finally {
      await ctx.close();
    }
  });

  test.beforeEach(() => {
    test.skip(shiftWasOpen, "A shift is already open on this account; the suite leaves it alone.");
  });

  test("the shift screen offers the drawer and the Z-read panel without taking a Z-read", async ({ page }) => {
    shiftWasOpen = (await settle(page)) === "open";
    test.skip(shiftWasOpen, "A shift is already open on this account; the suite leaves it alone.");
    await expect(page.getByRole("heading", { name: "This shift", level: 2 })).toBeVisible();
    await expect(page.getByRole("button", { name: "Open a shift" })).toBeVisible();
    await expect(page.getByRole("button", { name: "Take Z-read" })).toBeVisible();
    await expect(page.getByTestId("shift-business-day")).toBeVisible();
  });

  test("opening a shift with a float shows the live drawer", async ({ page }) => {
    test.setTimeout(120_000);
    // Re-check just before writing: another operator may have opened a shift since the previous test.
    if ((await settle(page)) === "open") {
      shiftWasOpen = true;
      test.skip(true, "A shift was opened on this account while the suite ran; the suite leaves it alone.");
    }
    await page.getByRole("button", { name: "Open a shift" }).click();
    await page.getByLabel("Opening float").fill(String(FLOAT));
    await page.getByRole("button", { name: "Open shift", exact: true }).click();
    opened = true;
    await expect(page.getByRole("heading", { name: "This shift", level: 2 })).toBeVisible({ timeout: 30_000 });
    await expect(page.getByTestId("shift-live-drawer")).toBeVisible();
  });

  test("money in and out is listed and moves the expected cash", async ({ page }) => {
    test.setTimeout(120_000);
    expect(opened, "the shift opened by the previous test").toBe(true);
    await openShiftPage(page);
    await expect(page.getByTestId("shift-live-drawer")).toBeVisible({ timeout: 30_000 });

    await recordMovement(page, "Money in", 30, "Float top-up");
    expectedPesos += 30;
    await expect(page.getByText("The movement is on the record.")).toBeVisible({ timeout: 30_000 });
    await recordMovement(page, "Money out", 10, "Petty cash");
    expectedPesos -= 10;
    await expect(page.getByTestId("shift-movements").locator("li")).toHaveCount(2, { timeout: 30_000 });
    const live = page.getByTestId("shift-live-drawer");
    await expect(live).toContainText(/Money in\s*.*30\.00/);
    await expect(live).toContainText(/Money out\s*-.*10\.00/);
    await expect(page.getByTestId("shift-movements")).toContainText("Float top-up");
    await expect(page.getByTestId("shift-movements")).toContainText("Petty cash");
  });

  test("the X-read states what the drawer should hold", async ({ page }) => {
    expect(opened, "the shift opened by an earlier test").toBe(true);
    await openShiftPage(page);
    await expect(page.getByTestId("shift-live-drawer")).toBeVisible({ timeout: 30_000 });
    await page.getByRole("button", { name: "Take X-read" }).click();
    await expect(page.getByRole("heading", { name: "X-read", level: 2 })).toBeVisible({ timeout: 30_000 });
    // 100 float + 30 in - 10 out.
    await expect(page.getByRole("dialog")).toContainText(/Expected in drawer\s*.*120\.00/);
    await page.getByRole("dialog").getByRole("button", { name: "Close", exact: true }).click();
  });

  test("an exact count closes the shift with nothing left to approve", async ({ page }) => {
    test.setTimeout(120_000);
    expect(opened, "the shift opened by an earlier test").toBe(true);
    await openShiftPage(page);
    await expect(page.getByTestId("shift-live-drawer")).toBeVisible({ timeout: 30_000 });
    await countAndClose(page, expectedPesos);
    closed = true;
    expect(await page.getByTestId("cash-count-expected").textContent()).toMatch(/120\.00/);
    await expect(page.getByTestId("cash-count-approval-needed")).toHaveCount(0);
    await expect(page.getByTestId("cash-count-verdict")).toContainText("Exact");
    await page.getByRole("dialog").getByRole("button", { name: "Done" }).click();
    await expect(noneOpen(page)).toBeVisible({ timeout: 30_000 });
  });
});
