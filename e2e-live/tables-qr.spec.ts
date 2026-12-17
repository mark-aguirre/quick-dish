import { readFileSync } from "node:fs";
import { expect, test, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

// Chair QR actions (Save PNG, Print QR, Copy ordering link) and chair reordering. The suite creates its own
// table (unique name). Tables cannot be deleted, so afterAll takes it out of service and the retired
// table stays listed in the account.
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const name = uniqueName("QrTable");
let created = false;

const openTables = (page: Page) => openPage(page, "/tables", /your tables/i);
const tableCard = (page: Page, title: string) => page.getByRole("article", { name: title, exact: true });
const chairList = (page: Page) => page.getByRole("list", { name: `Chairs at ${name}` });

async function selectTable(page: Page) {
  // The tables list sometimes stalls on "Loading tables..."; reload before giving up.
  for (let attempt = 0; attempt < 2; attempt++) {
    if (await tableCard(page, name).waitFor({ timeout: 25_000 }).then(() => true, () => false)) break;
    await openTables(page);
  }
  await expect(tableCard(page, name)).toBeVisible({ timeout: 30_000 });
  await tableCard(page, name).click();
  await expect(page.getByRole("region", { name, exact: true })).toBeVisible();
}

async function openChairQr(page: Page, chair = "Chair 01") {
  await openTables(page);
  await selectTable(page);
  await page.getByRole("button", { name: `View QR for ${chair}` }).click();
  await expect(page.getByRole("img", { name: `QR code for ${name} · ${chair}` })).toBeVisible({ timeout: 30_000 });
}

async function chairOrder(page: Page): Promise<string[]> {
  const items = await chairList(page).getByRole("listitem").allInnerTexts();
  return items.map((t) => (t.match(/Chair \d+/) ?? [""])[0]);
}

test.describe("tables: chair QR actions and chair order", () => {
  test.beforeAll(() => requireWrites());
  test.afterAll(async ({ browser }) => {
    if (!created) return;
    const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL: test.info().project.use.baseURL });
    const page = await ctx.newPage();
    try {
      await openTables(page);
      const node = tableCard(page, name);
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

  test("setup: a table with two chairs is created", async ({ page }) => {
    await openTables(page);
    await page.getByRole("button", { name: "Add table" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Table number").fill(name);
    await dialog.getByRole("button", { name: "Remove one chair" }).click();
    await dialog.getByRole("button", { name: "Remove one chair" }).click();
    await dialog.getByRole("button", { name: /create table and 2 chairs/i }).click();
    created = true;
    await expect(tableCard(page, name)).toBeVisible();
  });

  test("copy ordering link: the clipboard gets a diner link for the chair", async ({ page, context, baseURL }) => {
    await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: new URL(baseURL!).origin });
    await openChairQr(page);
    await page.getByRole("button", { name: "Copy ordering link" }).click();
    await expect(page.getByText("Ordering link copied")).toBeVisible();
    const link = await page.evaluate(() => navigator.clipboard.readText());
    expect(link).toMatch(/^https:\/\/order\.quickdishhub\.app\/t\/[A-Za-z0-9_-]+$/);
  });

  test("save PNG: a PNG of the chair QR code is downloaded", async ({ page }) => {
    await openChairQr(page);
    const save = page.getByRole("button", { name: "Save PNG" });
    await expect(save).toBeEnabled({ timeout: 30_000 });
    const [download] = await Promise.all([page.waitForEvent("download"), save.click()]);
    expect(download.suggestedFilename()).toMatch(/^quickdish-.+-chair-01-qr\.png$/);
    const file = await download.path();
    const bytes = readFileSync(file!);
    expect(bytes.subarray(0, 8).toString("hex")).toBe("89504e470d0a1a0a");
    await expect(page.getByText(`Saved ${download.suggestedFilename()}`)).toBeVisible();
  });

  test("print QR: the print view opens, calls the browser print dialog and closes", async ({ page }) => {
    // Replace window.print so the headless run never blocks on a real print dialog; count the calls.
    await page.addInitScript(() => {
      (window as unknown as { __prints: number }).__prints = 0;
      window.print = () => { (window as unknown as { __prints: number }).__prints++; };
    });
    await openChairQr(page);
    const print = page.getByRole("button", { name: "Print QR", exact: true });
    await expect(print).toBeEnabled({ timeout: 30_000 });
    await print.click();
    await expect(page.getByRole("region", { name: /^Print preview for / })).toBeVisible();
    await expect.poll(() => page.evaluate(() => (window as unknown as { __prints: number }).__prints)).toBeGreaterThan(0);
    await page.getByRole("button", { name: "Close print view" }).click();
    await expect(page.getByRole("region", { name: /^Print preview for / })).toHaveCount(0);
  });

  test("chair order: moving a chair and cancelling restores the order", async ({ page }) => {
    await openTables(page);
    await selectTable(page);
    expect(await chairOrder(page)).toEqual(["Chair 01", "Chair 02"]);
    await page.getByRole("button", { name: "Move Chair 02 up" }).click();
    expect(await chairOrder(page)).toEqual(["Chair 02", "Chair 01"]);
    await page.getByRole("button", { name: "Cancel changes" }).click();
    expect(await chairOrder(page)).toEqual(["Chair 01", "Chair 02"]);
  });

  test("chair order: a saved chair layout persists after reload", async ({ page }) => {
    await openTables(page);
    await selectTable(page);
    await expect(page.getByRole("button", { name: "Move Chair 01 up" })).toBeDisabled();
    await page.getByRole("button", { name: "Move Chair 02 up" }).click();
    await page.locator(".qt-layout-actions").getByRole("button", { name: /save/i }).click();
    await expect(page.getByText(`${name} chair layout saved`)).toBeVisible();
    await page.reload();
    await selectTable(page);
    await expect.poll(() => chairOrder(page)).toEqual(["Chair 02", "Chair 01"]);
  });
});
