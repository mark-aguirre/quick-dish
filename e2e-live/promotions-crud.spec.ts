import { expect, test, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";
import { archiveE2EPromotions } from "./promo-cleanup";

test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const name = uniqueName("Promo");
const renamed = `${name} B`;

const openPromotions = (page: Page) => openPage(page, "/promotions", /^promotions$/i);

function startsAt(days = 30): string {
  const d = new Date(Date.now() + days * 24 * 3600 * 1000);
  return `${d.toISOString().slice(0, 10)}T10:00`;
}

async function openBuilder(page: Page) {
  await page.getByRole("button", { name: "Create promotion" }).first().click();
  await expect(page.getByRole("heading", { name: "Create promotion" })).toBeVisible();
}

test.describe("promotions CRUD", () => {
  test.beforeAll(() => requireWrites());
  test.afterAll(({ browser }) => archiveE2EPromotions(browser, test.info().project.use.baseURL));

  test("builder shows every reward type and section", async ({ page }) => {
    await openPromotions(page);
    await openBuilder(page);
    for (const label of [/^Percentage discount/, /^Fixed amount discount/, /^Buy X get Y/, /^Free item/, /^Bundle or meal deal/]) {
      await expect(page.getByRole("radio", { name: label })).toBeVisible();
    }
    for (const section of ["Offer", "Conditions", "Menu & tables", "Schedule", "Limits", "Combination", "Compliance", "Review"]) {
      await expect(page.getByRole("region", { name: section, exact: true })).toBeVisible();
    }
    await page.getByRole("button", { name: "Cancel" }).click();
  });

  test("validation: a draft needs schedule dates", async ({ page }) => {
    await openPromotions(page);
    await openBuilder(page);
    await page.getByLabel("Promotion name").fill(name);
    await page.getByRole("button", { name: "Save draft" }).click();
    await expect(page.locator("p[role=alert]")).toContainText(/date and time is required/i);
  });

  test("validation: a draft needs a name", async ({ page }) => {
    await openPromotions(page);
    await openBuilder(page);
    await page.getByLabel("Starts").fill(startsAt());
    await page.getByRole("button", { name: "Save draft" }).click();
    await expect(page.locator("p[role=alert]")).toBeVisible();
  });

  test("create: a percentage promotion is saved as a draft", async ({ page }) => {
    await openPromotions(page);
    await openBuilder(page);
    await page.getByLabel("Promotion name").fill(name);
    await page.getByRole("textbox", { name: "Percentage off" }).fill("15");
    await page.getByLabel("Starts").fill(startsAt());
    await page.getByLabel("Ends").fill(startsAt(60));
    await expect(page.getByRole("region", { name: "Review" })).toContainText("15% off");
    await page.getByRole("button", { name: "Save draft" }).click();
    await expect(page.getByRole("heading", { name: "Create promotion" })).toHaveCount(0);
    await page.getByRole("group", { name: "Filter promotions" }).getByRole("button", { name: "Draft" }).click();
    await expect(page.getByText(name, { exact: true }).first()).toBeVisible();
  });

  test("read: the draft persists after reload and appears only under Draft", async ({ page }) => {
    await openPromotions(page);
    await page.getByRole("group", { name: "Filter promotions" }).getByRole("button", { name: "Draft" }).click();
    await expect(page.getByText(name, { exact: true }).first()).toBeVisible();
    await page.getByRole("group", { name: "Filter promotions" }).getByRole("button", { name: "Active" }).click();
    await expect(page.getByText(name, { exact: true })).toHaveCount(0);
  });

  test("update: editing the draft name is saved", async ({ page }) => {
    await openPromotions(page);
    await page.getByRole("group", { name: "Filter promotions" }).getByRole("button", { name: "Draft" }).click();
    await page.getByText(name, { exact: true }).first().click();
    const edit = page.getByRole("button", { name: /^edit/i }).first();
    if (await edit.isVisible().catch(() => false)) await edit.click();
    await page.getByLabel("Promotion name").fill(renamed);
    await page.getByRole("button", { name: /save draft|save changes|save/i }).first().click();
    await expect(page.getByText(renamed, { exact: true }).first()).toBeVisible();
  });
});

