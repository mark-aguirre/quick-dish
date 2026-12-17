import { expect, test, type Browser, type Locator, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

// Product-editor fields beyond the basic CRUD in products-crud: modifier groups, stock tracking, the
// chef-recommends flag, tax treatment / Senior-PWD eligibility and the product image. The suite creates its
// own category and one product (unique names) and removes exactly those in afterAll.
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const category = uniqueName("MenuCat");
const dish = uniqueName("MenuDish");
const createdProducts = new Set<string>();
const createdCategories = new Set<string>();

const openMenu = (page: Page) => openPage(page, "/menu", /your menu/i);
const productCard = (page: Page, title: string) => page.getByRole("article", { name: title, exact: true });
const dialogOf = (page: Page) => page.getByRole("dialog");
/** Lists load after the heading, so give a record a moment to appear before deciding it is gone. */
const present = (node: Locator) => node.first().waitFor({ timeout: 15_000 }).then(() => true, () => false);

async function openEditor(page: Page): Promise<Locator> {
  await openMenu(page);
  await expect(productCard(page, dish)).toBeVisible({ timeout: 30_000 });
  await productCard(page, dish).getByRole("button", { name: "Edit", exact: true }).click();
  const dialog = dialogOf(page);
  await expect(dialog.getByLabel("Product name")).toHaveValue(dish);
  return dialog;
}

async function saveEditor(page: Page) {
  const dialog = dialogOf(page);
  await dialog.getByRole("button", { name: "Save product" }).click();
  await expect(dialog).toBeHidden({ timeout: 30_000 });
}

async function deleteProduct(page: Page, title: string) {
  await productCard(page, title).locator("summary").click();
  await productCard(page, title).getByRole("button", { name: `Delete ${title}` }).click();
  await dialogOf(page).getByRole("button", { name: /delete/i }).last().click();
  await expect(productCard(page, title)).toHaveCount(0);
}

async function cleanup(browser: Browser, baseURL: string | undefined) {
  const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL });
  const page = await ctx.newPage();
  const failures: unknown[] = [];
  try {
    try {
      if (createdProducts.size > 0) {
        await openMenu(page);
        for (const title of createdProducts) {
          if (await present(productCard(page, title))) await deleteProduct(page, title);
        }
      }
    } catch (error) {
      failures.push(error);
    }
    try {
      if (createdCategories.size > 0) {
        await openPage(page, "/categories", /your categories/i);
        for (const title of createdCategories) {
          const left = page.locator("article").filter({ has: page.getByRole("heading", { name: title, exact: true }) });
          if (!(await present(left))) continue;
          await left.first().locator("summary").click();
          await left.first().getByRole("button", { name: "Delete category" }).click();
          await dialogOf(page).getByRole("button", { name: /delete/i }).last().click();
          await expect(left).toHaveCount(0);
        }
      }
    } catch (error) {
      failures.push(error);
    }
  } finally {
    await ctx.close();
  }
  if (failures.length > 0) throw failures[0];
}

test.describe("menu: product editor options", () => {
  test.beforeAll(async ({ browser }) => {
    requireWrites();
    const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL: test.info().project.use.baseURL });
    const page = await ctx.newPage();
    await openPage(page, "/categories", /your categories/i);
    await page.getByRole("button", { name: "Add category" }).first().click();
    await dialogOf(page).getByLabel("Category name").fill(category);
    await dialogOf(page).getByRole("button", { name: "Add category" }).click();
    createdCategories.add(category);
    await expect(page.getByRole("heading", { name: category, exact: true })).toBeVisible();
    await ctx.close();
  });
  test.afterAll(async ({ browser }) => {
    test.setTimeout(240_000);
    await cleanup(browser, test.info().project.use.baseURL);
  });

  test("modifier groups: a required group with two priced options is saved with the product", async ({ page }) => {
    await openMenu(page);
    await page.getByRole("button", { name: "Add product" }).first().click();
    const dialog = dialogOf(page);
    await dialog.getByLabel("Category").selectOption({ label: category });
    await dialog.getByLabel("Product name").fill(dish);
    await dialog.getByLabel("Price in pesos").fill("100");
    await dialog.getByRole("button", { name: "Add modifier group" }).click();
    await dialog.getByLabel("Modifier group name").fill("Size");
    await dialog.getByLabel("Required group").check();
    await dialog.getByLabel("Option name").first().fill("Regular");
    await dialog.getByLabel("Option price in pesos").first().fill("0");
    await dialog.getByRole("button", { name: "Add option" }).click();
    await dialog.getByLabel("Option name").nth(1).fill("Large");
    await dialog.getByLabel("Option price in pesos").nth(1).fill("25");
    await dialog.getByRole("button", { name: "Save product" }).click();
    createdProducts.add(dish);
    await expect(dialog).toBeHidden({ timeout: 30_000 });
    await expect(productCard(page, dish)).toBeVisible();
  });

  test("modifier groups: the group, required flag and options persist after reload", async ({ page }) => {
    const dialog = await openEditor(page);
    await expect(dialog.getByLabel("Modifier group name")).toHaveValue("Size");
    await expect(dialog.getByLabel("Required group")).toBeChecked();
    await expect(dialog.getByLabel("Option name").first()).toHaveValue("Regular");
    await expect(dialog.getByLabel("Option name").nth(1)).toHaveValue("Large");
    await expect(dialog.getByLabel("Option price in pesos").nth(1)).toHaveValue(/^25(\.00)?$/);
    await dialog.getByRole("button", { name: "Cancel" }).click();
  });

  test("modifier groups: an option can be removed and a second group added", async ({ page }) => {
    const dialog = await openEditor(page);
    await dialog.getByRole("button", { name: "Remove Large" }).click();
    await expect(dialog.getByLabel("Option name")).toHaveCount(1);
    await dialog.getByRole("button", { name: "Add modifier group" }).click();
    await dialog.getByLabel("Modifier group name").nth(1).fill("Extras");
    await dialog.getByLabel("Option name").nth(1).fill("Egg");
    await dialog.getByLabel("Option price in pesos").nth(1).fill("15");
    await saveEditor(page);
    const again = await openEditor(page);
    await expect(again.getByLabel("Modifier group name")).toHaveCount(2);
    await expect(again.getByLabel("Option name")).toHaveCount(2);
    await expect(again.getByLabel("Modifier group name").nth(1)).toHaveValue("Extras");
    await again.getByRole("button", { name: "Cancel" }).click();
  });

  test("modifier groups: a group can be removed", async ({ page }) => {
    const dialog = await openEditor(page);
    await dialog.getByRole("button", { name: "Remove group" }).last().click();
    await expect(dialog.getByLabel("Modifier group name")).toHaveCount(1);
    await saveEditor(page);
    const again = await openEditor(page);
    await expect(again.getByLabel("Modifier group name")).toHaveCount(1);
    await again.getByRole("button", { name: "Cancel" }).click();
  });

  test("stock tracking: stock count and low-stock alert are saved", async ({ page }) => {
    const dialog = await openEditor(page);
    await expect(dialog.getByLabel("Track stock for this product")).not.toBeChecked();
    await expect(dialog.getByLabel("Stock count")).toHaveCount(0);
    await dialog.getByLabel("Track stock for this product").check();
    await dialog.getByLabel("Stock count").fill("12");
    await dialog.getByLabel("Low stock alert").fill("3");
    await saveEditor(page);
    const again = await openEditor(page);
    await expect(again.getByLabel("Track stock for this product")).toBeChecked();
    await expect(again.getByLabel("Stock count")).toHaveValue("12");
    await expect(again.getByLabel("Low stock alert")).toHaveValue("3");
    await again.getByRole("button", { name: "Cancel" }).click();
  });

  test("stock tracking: switching tracking off hides the count fields and persists", async ({ page }) => {
    const dialog = await openEditor(page);
    await dialog.getByLabel("Track stock for this product").uncheck();
    await expect(dialog.getByLabel("Stock count")).toHaveCount(0);
    await saveEditor(page);
    const again = await openEditor(page);
    await expect(again.getByLabel("Track stock for this product")).not.toBeChecked();
    await again.getByRole("button", { name: "Cancel" }).click();
  });

  test("chef recommends: the flag is saved and can be cleared", async ({ page }) => {
    const dialog = await openEditor(page);
    await expect(dialog.getByLabel("Chef recommends today")).not.toBeChecked();
    await dialog.getByLabel("Chef recommends today").check();
    await saveEditor(page);
    const on = await openEditor(page);
    await expect(on.getByLabel("Chef recommends today")).toBeChecked();
    await on.getByLabel("Chef recommends today").uncheck();
    await saveEditor(page);
    const off = await openEditor(page);
    await expect(off.getByLabel("Chef recommends today")).not.toBeChecked();
    await off.getByRole("button", { name: "Cancel" }).click();
  });

  test("tax treatment: VAT treatment and Senior/PWD eligibility are saved", async ({ page }) => {
    const dialog = await openEditor(page);
    await expect(dialog.getByLabel("Tax treatment").locator("option:checked")).toHaveText("VAT-able");
    await dialog.getByLabel("Tax treatment").selectOption({ label: "Zero-rated" });
    const senior = dialog.getByLabel("Eligible for Senior/PWD discount");
    await senior.setChecked(!(await senior.isChecked()));
    const seniorAfter = await senior.isChecked();
    await saveEditor(page);
    const again = await openEditor(page);
    await expect(again.getByLabel("Tax treatment").locator("option:checked")).toHaveText("Zero-rated");
    await expect(again.getByLabel("Eligible for Senior/PWD discount")).toBeChecked({ checked: seniorAfter });
    await again.getByLabel("Tax treatment").selectOption({ label: "VAT exempt" });
    await saveEditor(page);
    const exempt = await openEditor(page);
    await expect(exempt.getByLabel("Tax treatment").locator("option:checked")).toHaveText("VAT exempt");
    await exempt.getByRole("button", { name: "Cancel" }).click();
  });

  test("image: a product image can be uploaded and shows on the product", async ({ page }) => {
    const dialog = await openEditor(page);
    await dialog.getByLabel("Product image").setInputFiles("e2e/assets/menu/iced-tea.png");
    await expect(dialog.getByText("No image attached")).toHaveCount(0, { timeout: 30_000 });
    await saveEditor(page);
    await openMenu(page);
    await expect(productCard(page, dish).locator("img")).toBeVisible({ timeout: 30_000 });
    const again = await openEditor(page);
    await expect(again.getByText("No image attached")).toHaveCount(0);
    await again.getByRole("button", { name: "Cancel" }).click();
  });

  test("delete: the product is removed", async ({ page }) => {
    await openMenu(page);
    await deleteProduct(page, dish);
    createdProducts.delete(dish);
  });
});
