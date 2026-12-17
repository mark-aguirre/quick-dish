import { expect, test, type Browser, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const category = uniqueName("Cat");
const dish = uniqueName("Dish");
const dishRenamed = `${dish} B`;
/** The records this run actually created, so cleanup removes only its own, never by bare prefix. */
const createdProducts = new Set<string>();
const createdCategories = new Set<string>();

const openMenu = (page: Page) => openPage(page, "/menu", /your menu/i);
const productCard = (page: Page, title: string) => page.getByRole("article", { name: title, exact: true });

async function confirmDelete(page: Page) {
  await page.getByRole("dialog").getByRole("button", { name: /delete/i }).last().click();
}

async function deleteProduct(page: Page, title: string) {
  await productCard(page, title).locator("summary").click();
  await productCard(page, title).getByRole("button", { name: `Delete ${title}` }).click();
  await confirmDelete(page);
  await expect(productCard(page, title)).toHaveCount(0);
}

async function deleteLeftovers(browser: Browser, baseURL: string | undefined) {
  if (createdProducts.size === 0 && createdCategories.size === 0) return;
  const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL });
  const page = await ctx.newPage();
  // Remove only the records this run created, by their unique per-run names, never by bare prefix.
  await openMenu(page);
  for (const title of createdProducts) {
    if ((await productCard(page, title).count()) > 0) await deleteProduct(page, title);
  }
  await openPage(page, "/categories", /your categories/i);
  for (const title of createdCategories) {
    const left = page.locator("article").filter({ has: page.getByRole("heading", { name: title, exact: true }) });
    if ((await left.count()) === 0) continue;
    await left.first().locator("summary").click();
    await left.first().getByRole("button", { name: "Delete category" }).click();
    await confirmDelete(page);
    await expect(left).toHaveCount(0);
  }
  await ctx.close();
}

test.describe("products CRUD", () => {
  test.beforeAll(async ({ browser }) => {
    requireWrites();
    const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL: test.info().project.use.baseURL });
    const page = await ctx.newPage();
    await openPage(page, "/categories", /your categories/i);
    await page.getByRole("button", { name: "Add category" }).first().click();
    await page.getByRole("dialog").getByLabel("Category name").fill(category);
    await page.getByRole("dialog").getByRole("button", { name: "Add category" }).click();
    createdCategories.add(category);
    await expect(page.getByRole("heading", { name: category, exact: true })).toBeVisible();
    await ctx.close();
  });

  test.afterAll(async ({ browser }) => {
    await deleteLeftovers(browser, test.info().project.use.baseURL);
  });

  test("create: a product is saved with name, price and category", async ({ page }) => {
    await openMenu(page);
    await page.getByRole("button", { name: "Add product" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Category").selectOption({ label: category });
    await dialog.getByLabel("Product name").fill(dish);
    await dialog.getByLabel("Description").fill("Created by the live e2e suite");
    await dialog.getByLabel("Price in pesos").fill("123.50");
    await dialog.getByRole("button", { name: "Save product" }).click();
    createdProducts.add(dish);
    await expect(productCard(page, dish)).toBeVisible();
    await expect(productCard(page, dish)).toContainText("123.50");
    await expect(productCard(page, dish)).toContainText(category);
  });

  test("create: rejects a product without a name or price", async ({ page }) => {
    await openMenu(page);
    await page.getByRole("button", { name: "Add product" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("button", { name: "Save product" }).click();
    await expect(dialog).toBeVisible();
  });

  test("read: the product persists after reload and is found by search and category filter", async ({ page }) => {
    await openMenu(page);
    await expect(productCard(page, dish)).toBeVisible();
    await page.getByRole("searchbox", { name: "Search products" }).fill(dish);
    await expect(productCard(page, dish)).toBeVisible();
    await page.getByRole("searchbox", { name: "Search products" }).fill("");
    await page.getByRole("group", { name: "Filter by category" }).getByRole("button", { name: category, exact: true }).click();
    await expect(productCard(page, dish)).toBeVisible();
  });

  test("update: editing name and price is saved", async ({ page }) => {
    await openMenu(page);
    await productCard(page, dish).getByRole("button", { name: "Edit", exact: true }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Product name").fill(dishRenamed);
    await dialog.getByLabel("Price in pesos").fill("150");
    await dialog.getByRole("button", { name: "Save product" }).click();
    createdProducts.add(dishRenamed);
    await expect(productCard(page, dishRenamed)).toContainText("150");
    await expect(productCard(page, dish)).toHaveCount(0);
  });

  test("update: toggling availability persists", async ({ page }) => {
    await openMenu(page);
    const toggle = () => productCard(page, dishRenamed).locator("button.qm-availability");
    await expect(toggle()).toHaveAttribute("aria-pressed", "true");
    await toggle().click();
    await expect(toggle()).toHaveAttribute("aria-pressed", "false");
    await page.reload();
    await expect(toggle()).toHaveAttribute("aria-pressed", "false");
  });

  test("delete: removing the product takes it off the menu", async ({ page }) => {
    await openMenu(page);
    await deleteProduct(page, dishRenamed);
    await page.reload();
    await expect(productCard(page, dishRenamed)).toHaveCount(0);
  });
});
