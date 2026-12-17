import { expect, test, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const name = uniqueName("Cat");
const renamed = `${name} edited`;
/** Names this run actually created, so cleanup removes only its own records, never by bare prefix. */
const created = new Set<string>();

async function openCategories(page: Page) {
  await openPage(page, "/categories", /your categories/i);
}

function card(page: Page, title: string) {
  return page.locator("article").filter({ has: page.getByRole("heading", { name: title, exact: true }) });
}

async function openActions(page: Page, title: string) {
  await card(page, title).locator("summary, [aria-label^='More actions']").first().click();
}

async function deleteCategory(page: Page, title: string) {
  await openActions(page, title);
  await card(page, title).getByRole("button", { name: "Delete category" }).click();
  await page.getByRole("dialog").getByRole("button", { name: /delete/i }).last().click();
  await expect(card(page, title)).toHaveCount(0);
}

test.describe("categories CRUD", () => {
  test.beforeAll(() => requireWrites());

  test.afterAll(async ({ browser }) => {
    // Remove only the records this run created (tracked by their unique per-run names), so a real
    // category that happens to share the "E2E" prefix is never deleted.
    if (created.size === 0) return;
    const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL: test.info().project.use.baseURL });
    const page = await ctx.newPage();
    await openCategories(page);
    for (const title of created) {
      if ((await card(page, title).count()) > 0) await deleteCategory(page, title);
    }
    await ctx.close();
  });

  test("create: a new category is saved and listed", async ({ page }) => {
    await openCategories(page);
    await page.getByRole("button", { name: "Add category" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Category name").fill(name);
    await dialog.getByRole("button", { name: "Add category" }).click();
    created.add(name);
    await expect(page.getByText(`Category saved. ${name} is on your menu.`)).toBeVisible();
    await expect(card(page, name)).toBeVisible();
  });

  test("create: rejects an empty name", async ({ page }) => {
    await openCategories(page);
    await page.getByRole("button", { name: "Add category" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("button", { name: "Add category" }).click();
    await expect(dialog).toBeVisible();
  });

  test("read: the category persists after reload and is found by search", async ({ page }) => {
    await openCategories(page);
    await expect(card(page, name)).toBeVisible();
    await page.getByPlaceholder(/search categories/i).or(page.getByRole("searchbox")).first().fill(name);
    await expect(card(page, name)).toBeVisible();
  });

  test("update: renaming a category is saved", async ({ page }) => {
    await openCategories(page);
    await card(page, name).getByRole("button", { name: "Edit category" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Category name").fill(renamed);
    await dialog.getByRole("button", { name: /save|update/i }).click();
    created.add(renamed);
    await expect(card(page, renamed)).toBeVisible();
    await expect(card(page, name)).toHaveCount(0);
  });

  test("update: hiding a category from guests is reflected", async ({ page }) => {
    await openCategories(page);
    await openActions(page, renamed);
    await card(page, renamed).getByRole("button", { name: "Hide from guests" }).click();
    await page.reload();
    await openActions(page, renamed);
    await expect(card(page, renamed).getByRole("button", { name: /show|unhide|visible/i })).toBeVisible();
  });

  test("delete: removing the category takes it off the list", async ({ page }) => {
    await openCategories(page);
    await deleteCategory(page, renamed);
    await page.reload();
    await expect(card(page, renamed)).toHaveCount(0);
  });
});
