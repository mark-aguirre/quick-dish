import { expect, test, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

// This suite writes real data and only runs when opted in (requireWrites: LIVE_ALLOW_WRITES=1 +
// LIVE_STAFF_URL). Tables cannot be deleted, only retired, so an opted-in run deliberately leaves one
// permanent "Out of service" table (named with the unique per-run token below) in the target tenant.
// By default the suite does not run, so a plain run leaves nothing behind.
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const name = uniqueName("Table");
const renamed = `${name} B`;
/** Table names this run created, so cleanup retires only its own, never by bare prefix. */
const created = new Set<string>();

async function openTables(page: Page) {
  await openPage(page, "/tables", /your tables/i);
}

function tableCard(page: Page, title: string) {
  return page.getByRole("article", { name: title, exact: true });
}

async function selectTable(page: Page, title: string) {
  await tableCard(page, title).click();
  await expect(page.getByRole("region", { name: title, exact: true })).toBeVisible();
}

async function deleteTable(page: Page, title: string) {
  await tableCard(page, title).locator("summary, [aria-label^='More actions']").first().click();
  await tableCard(page, title).getByRole("button", { name: "Take table out of service" }).click();
  await page.getByRole("dialog").getByRole("button", { name: /out of service|confirm|remove/i }).last().click();
  await expect(tableCard(page, title)).toContainText("Out of service");
}

test.describe("tables and chairs CRUD", () => {
  test.beforeAll(() => requireWrites());

  test.afterAll(async ({ browser }) => {
    // Retire only the tables this run created, by their unique per-run names, never by bare prefix.
    // (Retiring is the only cleanup the API offers; the record itself stays — see the file header.)
    if (created.size === 0) return;
    const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL: test.info().project.use.baseURL });
    const page = await ctx.newPage();
    await openTables(page);
    for (const title of created) {
      const node = tableCard(page, title);
      if ((await node.count()) > 0 && !(await node.innerText()).includes("Out of service")) {
        await deleteTable(page, title);
      }
    }
    await ctx.close();
  });

  test("create: a table is created with the requested number of chairs", async ({ page }) => {
    await openTables(page);
    await page.getByRole("button", { name: "Add table" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Table number").fill(name);
    await dialog.getByRole("button", { name: "Remove one chair" }).click();
    await dialog.getByRole("button", { name: "Remove one chair" }).click();
    await expect(dialog.getByLabel("Chair 02 label")).toBeVisible();
    await expect(dialog.getByLabel("Chair 03 label")).toHaveCount(0);
    await dialog.getByRole("button", { name: /create table and 2 chairs/i }).click();
    created.add(name);
    await expect(page.getByText(`${name} and 2 chairs created`)).toBeVisible();
    await expect(tableCard(page, name)).toBeVisible();
  });

  test("create: rejects a table without a number", async ({ page }) => {
    await openTables(page);
    await page.getByRole("button", { name: "Add table" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("button", { name: /create table/i }).click();
    await expect(dialog).toBeVisible();
  });

  test("read: the table persists after reload and appears in search", async ({ page }) => {
    await openTables(page);
    await page.getByRole("searchbox", { name: "Search tables" }).fill(name);
    await expect(tableCard(page, name)).toBeVisible();
    await selectTable(page, name);
    await expect(page.getByRole("list", { name: `Chairs at ${name}` }).getByRole("listitem")).toHaveCount(2);
  });

  test("read: a chair exposes its QR code and ordering link controls", async ({ page }) => {
    await openTables(page);
    await selectTable(page, name);
    await page.getByRole("button", { name: "View QR for Chair 01" }).click();
    await expect(page.getByRole("img", { name: `QR code for ${name} · Chair 01` })).toBeVisible();
    await expect(page.getByRole("button", { name: "Copy ordering link" })).toBeVisible();
    await expect(page.getByRole("button", { name: "Print QR", exact: true })).toBeVisible();
  });

  test("update: renaming a table is saved", async ({ page }) => {
    await openTables(page);
    await selectTable(page, name);
    await page.getByRole("button", { name: "Edit table" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Table number").fill(renamed);
    await dialog.getByRole("button", { name: "Save table" }).click();
    created.add(renamed);
    await expect(tableCard(page, renamed)).toBeVisible();
    await expect(tableCard(page, name)).toHaveCount(0);
  });

  test("update: a chair can be renamed and have guest ordering disabled", async ({ page }) => {
    await openTables(page);
    await selectTable(page, renamed);
    await page.getByRole("button", { name: "Edit Chair 02" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Chair label").fill("Window seat");
    await dialog.getByLabel(/Allow guest ordering/).uncheck();
    await dialog.getByRole("button", { name: "Save chair" }).click();
    await expect(page.getByRole("button", { name: "Edit Window seat" })).toBeVisible();
    await expect(page.getByRole("list", { name: `Chairs at ${renamed}` })).toContainText(/ordering (disabled|off|paused)/i);
  });

  test("create: a chair can be added to an existing table", async ({ page }) => {
    await openTables(page);
    await selectTable(page, renamed);
    await page.getByRole("button", { name: "Add chair" }).click();
    const dialog = page.getByRole("dialog");
    if (await dialog.isVisible()) {
      await dialog.getByRole("button", { name: /add chair|save chair|create/i }).last().click();
    }
    await expect(page.getByRole("list", { name: `Chairs at ${renamed}` }).getByRole("listitem")).toHaveCount(3);
  });

  // Tables are retired, not deleted: history is kept and the chair QR codes stop opening the menu.
  test("delete: taking a table out of service retires it and persists", async ({ page }) => {
    await openTables(page);
    await deleteTable(page, renamed);
    await page.reload();
    await expect(tableCard(page, renamed)).toContainText("Out of service");
  });
});
