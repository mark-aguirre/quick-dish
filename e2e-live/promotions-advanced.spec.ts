import { expect, test, type Browser, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";
import { archiveE2EPromotions, filterButton, revealPromotion } from "./promo-cleanup";

// Saves one draft per reward type, then walks a promotion through publish, pause, resume and archive.
// Every promotion is named by uniqueName() and archived in afterAll (an archived draft stays listed under Draft, labelled "Archived"; there is no hard delete).
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const category = uniqueName("PromoCat");
const dish = uniqueName("PromoDish");
let categoryCreated = false;
let productCreated = false;

/** Deletes the product, then the category, that this suite created (only those names). */
async function removeMenuFixtures(browser: Browser, baseURL: string | undefined) {
  const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL });
  const page = await ctx.newPage();
  try {
    if (productCreated) {
      await openPage(page, "/menu", /your menu/i);
      const card = page.getByRole("article", { name: dish, exact: true });
      if (await card.waitFor({ timeout: 15_000 }).then(() => true, () => false)) {
        await card.locator("summary").click();
        await card.getByRole("button", { name: `Delete ${dish}` }).click();
        await page.getByRole("dialog").getByRole("button", { name: /delete/i }).last().click();
        await expect(card).toHaveCount(0);
      }
    }
    if (categoryCreated) {
      await openPage(page, "/categories", /your categories/i);
      const c = page.locator("article").filter({ has: page.getByRole("heading", { name: category, exact: true }) });
      if (await c.first().waitFor({ timeout: 15_000 }).then(() => true, () => false)) {
        await c.first().locator("summary").click();
        await c.first().getByRole("button", { name: "Delete category" }).click();
        await page.getByRole("dialog").getByRole("button", { name: /delete/i }).last().click();
        await expect(c).toHaveCount(0);
      }
    }
  } finally {
    await ctx.close();
  }
}

const openPromotions = (page: Page) => openPage(page, "/promotions", /^promotions$/i);

function when(days: number): string {
  const d = new Date(Date.now() + days * 24 * 3600 * 1000);
  return `${d.toISOString().slice(0, 10)}T10:00`;
}

async function openBuilder(page: Page) {
  await page.getByRole("button", { name: "Create promotion" }).first().click();
  await expect(page.getByRole("heading", { name: "Create promotion" })).toBeVisible();
}

async function chooseReward(page: Page, label: RegExp) {
  await page.getByRole("radio", { name: label }).check();
}

async function fillSchedule(page: Page) {
  await page.getByLabel("Starts").fill(when(30));
  await page.getByLabel("Ends").fill(when(60));
}

/** Picks the first real option of a select (index 0 is the placeholder). */
async function pickFirstOption(page: Page, label: string) {
  // The label wraps the select, so its accessible name includes the option texts; match the label by prefix.
  const select = page.locator("label").filter({ hasText: new RegExp(`^${label}`) }).locator("select").first();
  const optionEls = select.locator("option");
  await expect.poll(() => optionEls.count(), { message: `"${label}" lists menu items`, timeout: 30_000 }).toBeGreaterThan(1);
  const options = await optionEls.evaluateAll((els) => els.map((e) => (e as HTMLOptionElement).value).filter(Boolean));
  expect(options.length, `"${label}" has a selectable menu item`).toBeGreaterThan(0);
  await select.selectOption(options[0]);
}

async function saveDraftAndShow(page: Page, name: string) {
  await page.getByRole("button", { name: "Save draft" }).click();
  await expect(page.getByRole("heading", { name: "Create promotion" })).toHaveCount(0, { timeout: 20_000 });
  await filterButton(page, "Draft").click();

  await revealPromotion(page, name);
}

test.describe("promotions: reward types, activation, limits and lifecycle", () => {
  test.beforeAll(() => requireWrites());
  test.afterAll(async ({ browser }) => {
    test.setTimeout(180_000);
    await archiveE2EPromotions(browser, test.info().project.use.baseURL);
    await removeMenuFixtures(browser, test.info().project.use.baseURL);
  });

  test("setup: the suite's own category and product exist for item-based rewards", async ({ page }) => {
    test.setTimeout(120_000);
    await openPage(page, "/categories", /your categories/i);
    await page.getByRole("button", { name: "Add category" }).first().click();
    await page.getByRole("dialog").getByLabel("Category name").fill(category);
    await page.getByRole("dialog").getByRole("button", { name: "Add category" }).click();
    categoryCreated = true;
    await expect(page.getByRole("heading", { name: category, exact: true })).toBeVisible();
    await openPage(page, "/menu", /your menu/i);
    await page.getByRole("button", { name: "Add product" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Category").selectOption({ label: category });
    await dialog.getByLabel("Product name").fill(dish);
    await dialog.getByLabel("Price in pesos").fill("50");
    await dialog.getByRole("button", { name: "Save product" }).click();
    productCreated = true;
    await expect(page.getByRole("article", { name: dish, exact: true })).toBeVisible({ timeout: 30_000 });
  });

  const fixed = uniqueName("PromoFixed");
  const bxgy = uniqueName("PromoBxGy");
  const free = uniqueName("PromoFree");
  const bundle = uniqueName("PromoBundle");
  const coded = uniqueName("PromoCode");

  test("fixed amount reward is saved as a draft", async ({ page }) => {
    await openPromotions(page);
    await openBuilder(page);
    await page.getByLabel("Promotion name").fill(fixed);
    await chooseReward(page, /^Fixed amount discount/);
    await page.getByLabel("Fixed discount (PHP)").fill("100");
    await page.getByLabel("Minimum spend (PHP)").fill("1000");
    await fillSchedule(page);
    await expect(page.getByRole("region", { name: "Review" })).toContainText(/100/);
    await saveDraftAndShow(page, fixed);
  });

  test("buy X get Y reward is saved as a draft", async ({ page }) => {
    await openPromotions(page);
    await openBuilder(page);
    await page.getByLabel("Promotion name").fill(bxgy);
    await chooseReward(page, /^Buy X get Y/);
    await page.getByLabel("Guests buy").fill("1");
    await page.getByLabel("Guests get").fill("1");
    await page.getByLabel("Reward discount (%)").fill("100");
    await pickFirstOption(page, "Reward item");
    await fillSchedule(page);
    await saveDraftAndShow(page, bxgy);
  });

  test("free item reward is saved as a draft", async ({ page }) => {
    await openPromotions(page);
    await openBuilder(page);
    await page.getByLabel("Promotion name").fill(free);
    await chooseReward(page, /^Free item/);
    await pickFirstOption(page, "Free item");
    await page.getByLabel("How many").fill("1");
    await page.getByLabel("Minimum spend (PHP)").fill("500");
    await fillSchedule(page);
    await saveDraftAndShow(page, free);
  });

  test("bundle reward is saved as a draft", async ({ page }) => {
    await openPromotions(page);
    await openBuilder(page);
    await page.getByLabel("Promotion name").fill(bundle);
    await chooseReward(page, /^Bundle or meal deal/);
    await page.getByRole("button", { name: "Add a choice" }).click();
    const choice = page.getByRole("group", { name: "Choice 1" });
    await choice.getByRole("textbox", { name: "Name" }).fill("1 Main");
    await choice.getByRole("textbox", { name: "How many items" }).fill("1");
    await choice.locator("label").filter({ hasText: /^Items guests may choose/ }).locator("select").selectOption({ label: dish });
    await page.getByLabel("Bundle price (PHP)").fill("10");
    await fillSchedule(page);
    await saveDraftAndShow(page, bundle);
  });

  test("promo-code activation, limits and combination are saved and reload into the editor", async ({ page }) => {
    await openPromotions(page);
    await openBuilder(page);
    await page.getByLabel("Promotion name").fill(coded);
    await page.getByRole("textbox", { name: "Percentage off" }).fill("10");
    await chooseReward(page, /^Promo code$/);
    await page.getByRole("textbox", { name: /^Promo code/ }).fill("E2ECODE10");
    await chooseReward(page, /^Limited$/);
    await page.getByLabel("Maximum redemptions").fill("25");
    await page.getByLabel("Maximum promotion cost (PHP)").fill("5000");
    await chooseReward(page, /^Combine with merchant promotions/);
    await page.getByLabel("Priority").fill("5");
    await fillSchedule(page);
    await saveDraftAndShow(page, coded);
    await page.getByRole("button", { name: `Edit ${coded}` }).click();
    await expect(page.getByRole("radio", { name: /^Promo code$/ })).toBeChecked();
    await expect(page.getByRole("textbox", { name: /^Promo code/ })).toHaveValue(/E2ECODE10/i);
    await expect(page.getByRole("radio", { name: /^Limited$/ })).toBeChecked();
    await expect(page.getByLabel("Maximum redemptions")).toHaveValue("25");
    await expect(page.getByLabel("Priority")).toHaveValue("5");
    await page.getByRole("button", { name: "Cancel" }).click();
  });

  test("publish schedules a future promotion, pause and resume move it, and it appears only under its status", async ({ page }) => {
    await openPromotions(page);
    await filterButton(page, "Draft").click();
    await page.getByRole("button", { name: `Publish ${fixed}` }).click();
    await expect(page.getByText("Promotion published.")).toBeVisible();
    await filterButton(page, "Scheduled").click();
    await expect(page.getByRole("button", { name: `Pause ${fixed}` })).toBeVisible();
    await page.getByRole("button", { name: `Pause ${fixed}` }).click();
    await expect(page.getByText("Promotion paused.")).toBeVisible();
    await filterButton(page, "Paused").click();
    await expect(page.getByRole("button", { name: `Resume ${fixed}` })).toBeVisible();
    await page.getByRole("button", { name: `Resume ${fixed}` }).click();
    await filterButton(page, "Scheduled").click();
    await expect(page.getByRole("button", { name: `Pause ${fixed}` })).toBeVisible();
    await filterButton(page, "Draft").click();
    await expect(page.getByText(fixed, { exact: true })).toHaveCount(0);
  });

  test("results view opens for a promotion and returns to the list", async ({ page }) => {
    await openPromotions(page);
    await filterButton(page, "Scheduled").click();
    await page.getByRole("button", { name: "Results" }).first().click();
    await expect(page.getByText(/No paid orders in these days|Paid orders/).first()).toBeVisible();
    await page.getByRole("button", { name: "Back to promotions" }).click();
    await expect(page.getByRole("button", { name: "Create promotion" }).first()).toBeVisible();
  });

  test("archive can be kept or confirmed, and the promotion ends", async ({ page }) => {
    await openPromotions(page);
    await filterButton(page, "Scheduled").click();
    await page.getByRole("button", { name: `Archive ${fixed}` }).click();
    await page.getByRole("dialog", { name: `Archive ${fixed}?` }).getByRole("button", { name: "Keep promotion" }).click();
    await expect(page.getByRole("button", { name: `Pause ${fixed}` })).toBeVisible();
    await page.getByRole("button", { name: `Archive ${fixed}` }).click();
    await page.getByRole("dialog", { name: `Archive ${fixed}?` }).getByRole("button", { name: "Archive promotion" }).click();
    await filterButton(page, "Ended").click();
    await expect(page.getByText(fixed, { exact: true }).first()).toBeVisible();
    await expect(page.getByText("Archived").first()).toBeVisible();
  });
});
