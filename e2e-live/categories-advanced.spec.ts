import { expect, test, type Browser, type Locator, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

// Display order, the reorder dialog and kitchen-station assignment for categories. The suite creates its own
// station and categories (unique names) and removes exactly those in afterAll.
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const first = uniqueName("CatA");
const second = uniqueName("CatB");
const station = uniqueName("Stn");
const createdCategories = new Set<string>();
let stationCreated = false;

const openCategories = (page: Page) => openPage(page, "/categories", /your categories/i);
const card = (page: Page, title: string) =>
  page.locator("article").filter({ has: page.getByRole("heading", { name: title, exact: true }) });

/** Lists load after the heading, so give a record a moment to appear before deciding it is gone. */
const present = (node: Locator) => node.first().waitFor({ timeout: 15_000 }).then(() => true, () => false);

async function openSettings(page: Page) {
  await openPage(page, "/settings", /restaurant settings/i);
  await expect(page.getByRole("button", { name: "Save changes" })).toBeVisible({ timeout: 30_000 });
}

async function deleteStation(page: Page, name: string) {
  const row = page
    .getByRole("list", { name: "Kitchen stations" })
    .getByRole("listitem")
    .filter({ has: page.locator(`input[value="${name}"]`) });
  if (!(await present(row))) return;
  await row.getByRole("button", { name: "Delete station" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Delete station" }).click();
  await expect(page.locator(`input[value="${name}"]`)).toHaveCount(0);
}

async function addCategory(page: Page, name: string) {
  await page.getByRole("button", { name: "Add category" }).first().click();
  const dialog = page.getByRole("dialog");
  await dialog.getByLabel("Category name").fill(name);
  await dialog.getByRole("button", { name: "Add category" }).click();
  createdCategories.add(name);
  await expect(card(page, name)).toBeVisible();
}

/** Names in the "Menu display order" panel, top to bottom. */
async function displayOrder(page: Page): Promise<string[]> {
  await expect(page.locator("ol.qc-order__list li").filter({ hasText: first })).toBeVisible({ timeout: 30_000 });
  const items = await page.locator("ol.qc-order__list li").allInnerTexts();
  return items.map((t) => t.replace(/^\s*\d+\s*/, "").trim()).filter((t) => t.startsWith("E2E "));
}

async function cleanup(browser: Browser, baseURL: string | undefined) {
  const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL });
  const page = await ctx.newPage();
  const failures: unknown[] = [];
  try {
    // Each step is independent so one failure never strands the other records.
    if (createdCategories.size > 0) {
      try {
        await openCategories(page);
        for (const title of createdCategories) {
          const c = card(page, title);
          if (!(await present(c))) continue;
          await c.first().locator("summary").click();
          await c.first().getByRole("button", { name: "Delete category" }).click();
          await page.getByRole("dialog").getByRole("button", { name: /delete/i }).last().click();
          await expect(c).toHaveCount(0);
        }
      } catch (error) {
        failures.push(error);
      }
    }
    if (stationCreated) {
      try {
        await openSettings(page);
        await deleteStation(page, station);
      } catch (error) {
        failures.push(error);
      }
    }
  } finally {
    await ctx.close();
  }
  if (failures.length > 0) throw failures[0];
}

test.describe("categories: ordering and kitchen stations", () => {
  test.beforeAll(() => requireWrites());
  test.afterAll(async ({ browser }) => {
    test.setTimeout(240_000);
    await cleanup(browser, test.info().project.use.baseURL);
  });

  test("setup: a kitchen station and two categories exist", async ({ page }) => {
    await openSettings(page);
    await page.getByRole("textbox", { name: "Station name" }).fill(station);
    await page.getByRole("button", { name: "Add station" }).click();
    stationCreated = true;
    await expect(page.getByText(`${station} is a station now.`)).toBeVisible();
    await openCategories(page);
    await addCategory(page, first);
    await addCategory(page, second);
  });

  test("display order: the category form exposes a display order and the menu order panel lists the categories", async ({ page }) => {
    await openCategories(page);
    await card(page, first).getByRole("button", { name: "Edit category" }).click();
    const dialog = page.getByRole("dialog");
    await expect(dialog.getByLabel("Display order")).toBeVisible();
    await expect(dialog.getByLabel("Visible to guests")).toBeChecked();
    await dialog.getByRole("button", { name: "Cancel" }).click();
    await expect(page.getByRole("heading", { name: "Menu display order" })).toBeVisible();
    const order = await displayOrder(page);
    expect(order).toEqual(expect.arrayContaining([first, second]));
    expect(order.indexOf(first)).toBeLessThan(order.indexOf(second));
  });

  test("display order: the reorder dialog moves a category up and the new order persists", async ({ page }) => {
    await openCategories(page);
    await page.getByRole("button", { name: "Reorder", exact: true }).click();
    const dialog = page.getByRole("dialog");
    await expect(dialog.getByRole("heading", { name: "Change menu order" })).toBeVisible();
    // The account may hold other categories between the two, so move up until the second sits above the first.
    // Read the order from the move buttons, not the dialog text: its live notice names the moved category.
    for (let i = 0; i < 20; i++) {
      const labels = await dialog.getByRole("button", { name: / up$/ }).evaluateAll((els) => els.map((e) => e.getAttribute("aria-label") ?? ""));
      if (labels.indexOf(`Move ${second} up`) < labels.indexOf(`Move ${first} up`)) break;
      await dialog.getByRole("button", { name: `Move ${second} up` }).click();
    }
    await dialog.getByRole("button", { name: "Save order" }).click();
    await expect(dialog).toBeHidden();
    await page.reload();
    await expect(card(page, second)).toBeVisible();
    await expect.poll(async () => {
      const order = await displayOrder(page);
      return order.includes(first) && order.indexOf(second) < order.indexOf(first);
    }, { timeout: 30_000 }).toBe(true);
  });

  test("display order: cancelling the reorder dialog changes nothing", async ({ page }) => {
    await openCategories(page);
    const before = await displayOrder(page);
    await page.getByRole("button", { name: "Reorder", exact: true }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("button", { name: `Move ${first} up` }).click();
    await dialog.getByRole("button", { name: "Cancel" }).click();
    await expect(dialog).toBeHidden();
    expect(await displayOrder(page)).toEqual(before);
  });

  test("display order: the display order field in the category form moves a category to the front", async ({ page }) => {
    await openCategories(page);
    await card(page, first).getByRole("button", { name: "Edit category" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Display order").fill("1");
    await dialog.getByRole("button", { name: /save|update/i }).click();
    await expect(dialog).toBeHidden();
    await page.reload();
    await expect(card(page, first)).toBeVisible();
    await expect.poll(async () => {
      const order = await displayOrder(page);
      return order.includes(second) && order.indexOf(first) < order.indexOf(second);
    }, { timeout: 30_000 }).toBe(true);
  });

  test("kitchen station: a category can be assigned to a station and the assignment persists", async ({ page }) => {
    await openCategories(page);
    await card(page, first).getByRole("button", { name: "Edit category" }).click();
    const dialog = page.getByRole("dialog");
    await expect(dialog.getByLabel("Station")).toBeVisible();
    await dialog.getByLabel("Station").selectOption({ label: station });
    await dialog.getByRole("button", { name: /save|update/i }).click();
    await expect(dialog).toBeHidden();
    await page.reload();
    await card(page, first).getByRole("button", { name: "Edit category" }).click();
    await expect(page.getByRole("dialog").getByLabel("Station")).toHaveValue(/.+/);
    await expect(page.getByRole("dialog").getByLabel("Station").locator("option:checked")).toHaveText(station);
    await page.getByRole("dialog").getByRole("button", { name: "Cancel" }).click();
  });

  test("kitchen station: a category can be moved back to the default ticket", async ({ page }) => {
    await openCategories(page);
    await card(page, first).getByRole("button", { name: "Edit category" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Station").selectOption({ index: 0 });
    await dialog.getByRole("button", { name: /save|update/i }).click();
    await expect(dialog).toBeHidden();
    await page.reload();
    await card(page, first).getByRole("button", { name: "Edit category" }).click();
    await expect(page.getByRole("dialog").getByLabel("Station").locator("option:checked")).not.toHaveText(station);
    await page.getByRole("dialog").getByRole("button", { name: "Cancel" }).click();
  });
});
