import { expect, test, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

// The diner's privacy notice, reached from a chair link of a table this suite creates (unique name). Tables
// cannot be deleted, so afterAll takes the table out of service and the retired table stays listed. The notice
// is only read: no order, claim or discount is created.
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const name = uniqueName("NoticeTable");
let created = false;
let dinerLink = "";

const tableCard = (page: Page) => page.getByRole("article", { name, exact: true });
const openTables = (page: Page) => openPage(page, "/tables", /your tables/i);

test.describe("diner privacy notice", () => {
  test.beforeAll(() => requireWrites());

  test.afterAll(async ({ browser }) => {
    if (!created) return;
    const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL: test.info().project.use.baseURL });
    const page = await ctx.newPage();
    try {
      await openTables(page);
      const node = tableCard(page);
      await node.waitFor({ timeout: 30_000 });
      if (!(await node.innerText()).includes("Out of service")) {
        await node.locator("summary").first().click();
        await node.getByRole("button", { name: "Take table out of service" }).click();
        await page.getByRole("dialog").getByRole("button", { name: /out of service|confirm|remove/i }).last().click();
        await expect(node).toContainText("Out of service");
      }
    } finally {
      await ctx.close();
    }
  });

  test("setup: a table with one chair gives a diner link", async ({ page, context, baseURL }) => {
    await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: new URL(baseURL!).origin });
    await openTables(page);
    await page.getByRole("button", { name: "Add table" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Table number").fill(name);
    await dialog.getByRole("button", { name: "Remove one chair" }).click();
    await dialog.getByRole("button", { name: "Remove one chair" }).click();
    await dialog.getByRole("button", { name: /create table and 2 chairs/i }).click();
    created = true;
    await expect(tableCard(page)).toBeVisible();
    await tableCard(page).click();
    await page.getByRole("button", { name: "View QR for Chair 01" }).click();
    await page.getByRole("button", { name: "Copy ordering link" }).click();
    await expect(page.getByText("Ordering link copied")).toBeVisible();
    dinerLink = await page.evaluate(() => navigator.clipboard.readText());
    expect(dinerLink).toMatch(/^https:\/\/order\.quickdishhub\.app\/t\/[A-Za-z0-9_-]+$/);
  });

  test("the notice names its version, who to contact, and is kept out of search engines", async ({ browser }) => {
    expect(dinerLink, "the chair link from the setup test").not.toBe("");
    const diner = await browser.newContext({ storageState: undefined });
    try {
      const page = await diner.newPage();
      let status = 0;
      for (let attempt = 0; attempt < 3; attempt++) {
        status = (await page.goto(`${dinerLink}/privacy`).catch(() => null))?.status() ?? 0;
        if (status === 200) break;
      }
      expect(status).toBe(200);
      await expect(page.getByRole("heading", { name: "Privacy notice", level: 1 })).toBeVisible();
      await expect(page.locator(".cm-policy__meta")).toContainText(/Version QUICKDISH_PRIVACY_NOTICE_/);
      await expect(page.getByRole("heading", { name: "Who to contact", level: 2 })).toBeVisible();
      await expect(page.locator("head meta[name='robots']")).toHaveAttribute("content", /noindex/);
    } finally {
      await diner.close();
    }
  });
});
