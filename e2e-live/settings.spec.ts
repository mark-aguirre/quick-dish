import { expect, test, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

// These tests change real restaurant settings. Each one restores what it changed,
// and afterAll puts the known baseline back if a test aborted midway. Because they write real data,
// the suite only runs when opted in (requireWrites: LIVE_ALLOW_WRITES=1 + LIVE_STAFF_URL).
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

// Set when a test saved something the baseline does not have, so afterAll only undoes this run's own changes.
let logoUploaded = false;
let mondayWindowSaved = false;

const save = (page: Page) => page.getByRole("button", { name: "Save changes" });

// The heading renders before the settings form has loaded, so wait for the form itself.
async function openSettings(page: Page) {
  await openPage(page, "/settings", /restaurant settings/i);
  if (!(await save(page).isVisible({ timeout: 20_000 }).catch(() => false))) {
    await page.reload();
  }
  await expect(save(page)).toBeVisible({ timeout: 30_000 });
}

async function saveAndWait(page: Page) {
  await expect(save(page)).toBeEnabled();
  await save(page).click();
  await expect(save(page)).toBeDisabled();
}

test.describe("restaurant settings", () => {
  test.beforeAll(() => requireWrites());

  test.afterAll(async ({ browser }) => {
    const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL: test.info().project.use.baseURL });
    const page = await ctx.newPage();
    await openSettings(page);
    const message = page.getByRole("textbox", { name: "Message for diners" });
    const charge = page.getByRole("textbox", { name: "Service charge rate" });
    const address = page.getByRole("textbox", { name: "Business address" });
    const resume = page.getByRole("button", { name: /resume ordering/i });
    if (await resume.isVisible().catch(() => false)) await resume.click();
    if ((await message.inputValue()).startsWith("E2E")) await message.fill("");
    if ((await charge.inputValue()) === "7") await charge.fill("");
    if ((await address.inputValue()).startsWith("E2E")) await address.fill("");
    const tin = page.getByRole("textbox", { name: "TIN", exact: true });
    if ((await tin.inputValue()) === "12") await tin.fill("");
    const remove = page.getByRole("button", { name: "Remove logo" });
    if (logoUploaded && (await remove.isVisible().catch(() => false))) await remove.click();
    for (const name of ["Branch code", "BIR permit", "Invoice series"]) {
      const field = page.getByRole("textbox", { name, exact: true });
      if (/^(E2E|987)/.test(await field.inputValue())) await field.fill("");
    }
    const monday = page.getByRole("button", { name: "Remove Monday window 1" });
    if (mondayWindowSaved && (await monday.isVisible().catch(() => false))) await monday.click();
    if (await save(page).isEnabled()) await save(page).click();
    const stations = page.getByRole("list", { name: "Kitchen stations" }).getByRole("listitem").filter({ has: page.locator("input[value^='E2E']") });
    for (let i = 0; i < 5 && (await stations.count()) > 0; i++) {
      await stations.first().getByRole("button", { name: "Delete station" }).click();
      const confirm = page.getByRole("dialog").getByRole("button", { name: /delete/i });
      if (await confirm.isVisible().catch(() => false)) await confirm.last().click();
      await page.waitForTimeout(1500);
    }
    await ctx.close();
  });

  test("shows every settings section", async ({ page }) => {
    await openSettings(page);
    for (const name of ["Ordering", "Restaurant profile", "Ordering mode", "Opening hours", "Payment methods", "Service charge", "Kitchen stations", "Tax and BIR"]) {
      await expect(page.getByRole("region", { name, exact: true })).toBeVisible();
    }
  });

  test("Save changes stays disabled until something is edited", async ({ page }) => {
    await openSettings(page);
    await expect(save(page)).toBeDisabled();
    await page.getByRole("textbox", { name: "Service charge rate" }).fill("3");
    await expect(save(page)).toBeEnabled();
    await page.getByRole("textbox", { name: "Service charge rate" }).fill("");
    await expect(save(page)).toBeDisabled();
  });

  test("ordering mode shows both models and does not switch them", async ({ page }) => {
    await openSettings(page);
    await expect(page.getByRole("radio", { name: /^Pay per order/ })).toBeChecked();
    await expect(page.getByRole("radio", { name: /^Table tab/ })).not.toBeChecked();
  });

  test("pause dialog can be dismissed without pausing", async ({ page }) => {
    await openSettings(page);
    await page.getByRole("button", { name: "Pause ordering" }).click();
    await expect(page.getByRole("dialog", { name: "Pause ordering?" })).toBeVisible();
    await page.getByRole("button", { name: "Keep ordering open" }).click();
    await expect(page.getByText("Ordering: Accepting orders")).toBeVisible();
  });

  test("pausing ordering is reflected after reload, and resuming restores ordering", async ({ page }) => {
    await openSettings(page);
    await page.getByRole("textbox", { name: "Message for diners" }).fill("E2E paused for a test");
    await page.getByRole("button", { name: "Pause ordering" }).click();
    await page.getByRole("dialog", { name: "Pause ordering?" }).getByRole("button", { name: "Pause ordering" }).click();
    await expect(page.getByText("Ordering: Paused")).toBeVisible();
    await page.reload();
    await expect(page.getByText("Ordering: Paused")).toBeVisible();
    await page.getByRole("button", { name: "Resume ordering" }).click();
    await expect(page.getByText("Ordering: Accepting orders")).toBeVisible();
    await page.reload();
    await expect(page.getByText("Ordering: Accepting orders")).toBeVisible();
  });

  test("service charge is saved and persists, then is removed", async ({ page }) => {
    await openSettings(page);
    const rate = page.getByRole("textbox", { name: "Service charge rate" });
    await rate.fill("7");
    await saveAndWait(page);
    await page.reload();
    await expect(rate).toHaveValue("7");
    await rate.fill("");
    await saveAndWait(page);
  });

  test("service charge above 20% cannot be saved", async ({ page }) => {
    await openSettings(page);
    await page.getByRole("textbox", { name: "Service charge rate" }).fill("25");
    await expect(save(page)).toBeDisabled();
    await page.reload();
    await expect(page.getByRole("textbox", { name: "Service charge rate" })).not.toHaveValue("25");
  });

  test("business address in Tax and BIR is saved and persists, then is cleared", async ({ page }) => {
    const text = uniqueName("Address");
    await openSettings(page);
    await page.getByRole("textbox", { name: "Business address" }).fill(text);
    await saveAndWait(page);
    await page.reload();
    await expect(page.getByRole("textbox", { name: "Business address" })).toHaveValue(text);
    await page.getByRole("textbox", { name: "Business address" }).fill("");
    await saveAndWait(page);
  });

  test("an invalid TIN cannot be saved", async ({ page }) => {
    await openSettings(page);
    await page.getByRole("textbox", { name: "TIN", exact: true }).fill("12");
    await save(page).click();
    await expect(page.getByText(/TIN/i).first()).toBeVisible();
    await page.reload();
    await expect(page.getByRole("textbox", { name: "TIN", exact: true })).not.toHaveValue("12");
  });

  test("opening hours: a window can be added to a day and removed again", async ({ page }) => {
    await openSettings(page);
    await page.getByRole("button", { name: "Add window on Monday" }).click();
    await expect(page.getByRole("textbox", { name: "Monday window 1 opens at" })).toBeVisible();
    await expect(page.getByRole("textbox", { name: "Monday window 1 closes at" })).toBeVisible();
    await page.getByRole("button", { name: "Remove Monday window 1" }).click();
    await expect(page.getByRole("textbox", { name: "Monday window 1 opens at" })).toHaveCount(0);
  });

  test("kitchen stations: add, rename and delete", async ({ page }) => {
    const station = uniqueName("Station");
    await openSettings(page);
    await page.getByRole("textbox", { name: "Station name" }).fill(station);
    await page.getByRole("button", { name: "Add station" }).click();
    await expect(page.getByText(`${station} is a station now.`)).toBeVisible();
    const row = page.getByRole("list", { name: "Kitchen stations" }).getByRole("listitem").filter({ has: page.locator(`input[value^="${station}"]`) });
    await row.getByRole("textbox", { name: `Name for ${station}` }).fill(`${station} B`);
    await row.getByRole("button", { name: "Save station" }).click();
    await page.reload();
    const renamed = page.getByRole("list", { name: "Kitchen stations" }).getByRole("listitem").filter({ has: page.locator(`input[value="${station} B"]`) });
    await expect(renamed).toHaveCount(1);
    await renamed.getByRole("button", { name: "Delete station" }).click();
    const confirm = page.getByRole("dialog").getByRole("button", { name: /delete/i });
    if (await confirm.isVisible().catch(() => false)) await confirm.last().click();
    await page.reload();
    await expect(page.locator(`input[value="${station} B"]`)).toHaveCount(0);
  });
  test("logo: uploading a PNG is saved and shown after reload, and removing it restores no logo", async ({ page }) => {
    await openSettings(page);
    const profile = page.getByRole("region", { name: "Restaurant profile", exact: true });
    await expect(profile.getByText("Add logo")).toBeVisible();
    await profile.locator("input[type=file]").setInputFiles("e2e/assets/menu/iced-tea.png");
    await expect(profile.getByRole("img", { name: /logo$/ })).toBeVisible({ timeout: 30_000 });
    await expect(profile.getByText("Replace logo")).toBeVisible();
    logoUploaded = true;
    await saveAndWait(page);
    await page.reload();
    await expect(save(page)).toBeVisible({ timeout: 30_000 });
    await expect(profile.getByRole("img", { name: /logo$/ })).toBeVisible({ timeout: 30_000 });
    await profile.getByRole("button", { name: "Remove logo" }).click();
    await expect(profile.getByText("Add logo")).toBeVisible();
    await saveAndWait(page);
    await page.reload();
    await expect(save(page)).toBeVisible({ timeout: 30_000 });
    await expect(profile.getByText("Add logo")).toBeVisible();
    logoUploaded = false;
  });

  test("Tax and BIR: VAT registration choice changes the hint and can be reverted without saving", async ({ page }) => {
    await openSettings(page);
    const tax = page.getByRole("region", { name: "Tax and BIR", exact: true });
    await expect(tax.getByRole("radio", { name: "VAT-registered" })).toBeChecked();
    await expect(tax.getByText("Your menu prices include 12% VAT.")).toBeVisible();
    await tax.getByRole("radio", { name: "Non-VAT" }).check();
    await expect(save(page)).toBeEnabled();
    await expect(tax.getByText("Your menu prices include 12% VAT.")).toHaveCount(0);
    await tax.getByRole("radio", { name: "VAT-registered" }).check();
    await expect(save(page)).toBeDisabled();
  });

  test("Tax and BIR: branch code, BIR permit and invoice series are saved and persist, then are cleared", async ({ page }) => {
    await openSettings(page);
    const permit = uniqueName("Permit");
    const series = uniqueName("Series");
    const branch = page.getByRole("textbox", { name: "Branch code", exact: true });
    await expect(page.getByRole("textbox", { name: "Registered business name", exact: true })).not.toHaveValue("");
    await branch.fill("987");
    await page.getByRole("textbox", { name: "BIR permit", exact: true }).fill(permit);
    await page.getByRole("textbox", { name: "Invoice series", exact: true }).fill(series);
    await saveAndWait(page);
    await page.reload();
    await expect(save(page)).toBeVisible({ timeout: 30_000 });
    await expect(branch).toHaveValue("987");
    await expect(page.getByRole("textbox", { name: "BIR permit", exact: true })).toHaveValue(permit);
    await expect(page.getByRole("textbox", { name: "Invoice series", exact: true })).toHaveValue(series);
    await branch.fill("");
    await page.getByRole("textbox", { name: "BIR permit", exact: true }).fill("");
    await page.getByRole("textbox", { name: "Invoice series", exact: true }).fill("");
    await saveAndWait(page);
    await page.reload();
    await expect(save(page)).toBeVisible({ timeout: 30_000 });
    await expect(branch).toHaveValue("");
  });

  test("opening hours: a saved Monday window persists after reload, then is removed", async ({ page }) => {
    await openSettings(page);
    await page.getByRole("button", { name: "Add window on Monday" }).click();
    await page.getByRole("textbox", { name: "Monday window 1 opens at" }).fill("09:00");
    await page.getByRole("textbox", { name: "Monday window 1 closes at" }).fill("17:00");
    mondayWindowSaved = true;
    await saveAndWait(page);
    await page.reload();
    await expect(save(page)).toBeVisible({ timeout: 30_000 });
    await expect(page.getByRole("textbox", { name: "Monday window 1 opens at" })).toHaveValue("09:00");
    await expect(page.getByRole("textbox", { name: "Monday window 1 closes at" })).toHaveValue("17:00");
    await page.getByRole("button", { name: "Remove Monday window 1" }).click();
    await saveAndWait(page);
    await page.reload();
    await expect(save(page)).toBeVisible({ timeout: 30_000 });
    await expect(page.getByRole("textbox", { name: "Monday window 1 opens at" })).toHaveCount(0);
    mondayWindowSaved = false;
  });

  test("payment methods section reports the PayMongo setup state", async ({ page }) => {
    await openSettings(page);
    await expect(page.getByRole("region", { name: "Payment methods", exact: true })).toContainText(/PayMongo/);
  });
});