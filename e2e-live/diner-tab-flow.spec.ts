import { expect, test, type Browser, type BrowserContext, type Locator, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

// End-to-end diner ordering in Table tab mode. The suite creates its own category, product and table, switches
// the restaurant to Table tab, orders from a chair link as a diner, follows the round through Kitchen
// (Start -> Complete, with Undo), Orders and Tabs, then closes the tab without any payment ("Opened by
// mistake") and switches back to Pay per order. afterAll repeats the close-and-restore even when a test failed,
// so the restaurant is never left in Table tab mode. No payment is ever started.
//
// Touches the restaurant-wide ordering mode, so it runs serially and must not run alongside other writers
// (the live config runs one worker).
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const category = uniqueName("DinerCat");
const dish = uniqueName("DinerDish");
const table = uniqueName("DinerTable");
let categoryCreated = false;
let productCreated = false;
let tableCreated = false;
let modeSwitched = false;
let dinerLink = "";
let orderNumber = "";
// The tab is bound to the browser that opened it, so the diner context stays open until afterAll.
let dinerContext: BrowserContext | undefined;
let dinerTabPage: Page | undefined;

const save = (page: Page) => page.getByRole("button", { name: "Save changes" });
const payPerOrder = (page: Page) => page.getByRole("radio", { name: /^Pay per order/ });
const tableTab = (page: Page) => page.getByRole("radio", { name: /^Table tab/ });
const productCard = (page: Page) => page.getByRole("article", { name: dish, exact: true });
const tableCard = (page: Page) => page.getByRole("article", { name: table, exact: true });
const kitchenTicket = (page: Page) => page.locator("article.qk-ticket").filter({ hasText: dish });

/** The tables list sometimes stalls on "Loading tables..."; reload until the suite's table shows. */
async function openTables(page: Page) {
  for (let attempt = 0; attempt < 3; attempt++) {
    await openPage(page, "/tables", /your tables/i);
    if (await tableCard(page).waitFor({ timeout: 25_000 }).then(() => true, () => false)) return;
  }
  await expect(tableCard(page)).toBeVisible();
}

async function openSettings(page: Page) {
  await openPage(page, "/settings", /restaurant settings/i);
  if (!(await save(page).isVisible({ timeout: 20_000 }).catch(() => false))) await page.reload();
  await expect(save(page)).toBeVisible({ timeout: 30_000 });
  await expect(payPerOrder(page)).toBeVisible({ timeout: 30_000 });
}

/** Selects an ordering mode and saves. Returns false when the console refuses the switch (a tab is still open). */
async function setMode(page: Page, mode: "pay" | "tab"): Promise<boolean> {
  await openSettings(page);
  const radio = mode === "pay" ? payPerOrder(page) : tableTab(page);
  if (await radio.isChecked()) return true;
  await radio.check();
  await expect(save(page)).toBeEnabled();
  await save(page).click();
  const blocked = page.getByText("A table still has an open tab.");
  const outcome = await Promise.race([
    expect(save(page)).toBeDisabled({ timeout: 30_000 }).then(() => "saved" as const),
    blocked.waitFor({ timeout: 30_000 }).then(() => "blocked" as const),
  ]).catch(() => "unknown" as const);
  if (outcome !== "saved") return false;
  await page.reload();
  await expect(save(page)).toBeVisible({ timeout: 30_000 });
  await expect(mode === "pay" ? payPerOrder(page) : tableTab(page)).toBeChecked({ timeout: 30_000 });
  return true;
}

/** The Status column of a Tabs row (columns: Tab, Table, Opened, Rounds, Amount due, Paid, Balance, Status). */
const tabStatus = (row: Locator) => row.getByRole("cell").nth(6).innerText();

/** Closes every open tab on this suite's own table, without payment. Returns how many it closed. */
async function closeOwnTabs(page: Page): Promise<number> {
  await openTabs(page);
  let closed = 0;
  for (let i = 0; i < 5; i++) {
    const rows = page.getByRole("row").filter({ hasText: table });
    await rows.first().waitFor({ timeout: 20_000 }).catch(() => undefined);
    let target = -1;
    const count = await rows.count();
    for (let r = 0; r < count; r++) {
      if (/^(Open|Settling)/.test((await tabStatus(rows.nth(r))).trim())) { target = r; break; }
    }
    if (target < 0) break;
    await rows.nth(target).getByRole("button", { name: /^Open tab / }).click();
    await page.getByRole("button", { name: "Close tab", exact: true }).click();
    const dialog = page.getByRole("dialog").filter({ hasText: "Close this tab" });
    await dialog.getByRole("combobox").first().selectOption({ label: "Opened by mistake" });
    await dialog.getByRole("button", { name: "Close tab", exact: true }).click();
    const refused = dialog.getByRole("alert");
    const result = await Promise.race([
      dialog.waitFor({ state: "hidden", timeout: 30_000 }).then(() => "closed" as const),
      refused.waitFor({ timeout: 30_000 }).then(() => "refused" as const),
    ]);
    if (result === "refused") {
      // "Opened by mistake" is refused once rounds exist; closing it by hand still records no payment.
      await dialog.getByRole("combobox").first().selectOption({ label: "Closing it by hand" });
      await dialog.getByRole("button", { name: "Close tab", exact: true }).click();
      await expect(dialog).toBeHidden({ timeout: 30_000 });
    }
    closed++;
    await openTabs(page);
  }
  return closed;
}

/** Opens Tabs and waits for the list itself (or its empty state), reloading when the page stalls. */
async function openTabs(page: Page) {
  const loaded = page.getByText("Tabs, newest first").or(page.getByText("No table has opened a tab yet."));
  for (let attempt = 0; attempt < 3; attempt++) {
    await openPage(page, "/tabs", /^tabs$/i);
    if (await loaded.first().waitFor({ timeout: 30_000 }).then(() => true, () => false)) return;
  }
  await expect(loaded.first()).toBeVisible();
}

/** True when this suite's table has an Open or Settling tab. */
async function hasOpenTab(page: Page): Promise<boolean> {
  const rows = page.getByRole("row").filter({ hasText: table });
  const count = await rows.count();
  for (let r = 0; r < count; r++) {
    if (/^(Open|Settling)/.test((await tabStatus(rows.nth(r))).trim())) return true;
  }
  return false;
}

async function staffContext(browser: Browser): Promise<BrowserContext> {
  return browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL: test.info().project.use.baseURL });
}

async function restore(browser: Browser) {
  const ctx = await staffContext(browser);
  const page = await ctx.newPage();
  const failures: unknown[] = [];
  const step = async (fn: () => Promise<unknown>) => {
    try { await fn(); } catch (error) { failures.push(error); }
  };
  try {
    // Always confirm Pay per order, even when this run never managed to record the switch. A slow Tabs page
    // can hide the open tab on the first pass, so close-and-switch is tried more than once.
    await step(async () => {
      for (let attempt = 0; attempt < 3; attempt++) {
        if (tableCreated) await closeOwnTabs(page).catch(() => 0);
        if (await setMode(page, "pay")) return;
      }
      throw new Error("Could not switch the restaurant back to Pay per order (a tab is still open).");
    });
    if (productCreated) {
      await step(async () => {
        await openPage(page, "/menu", /your menu/i);
        if (await productCard(page).waitFor({ timeout: 15_000 }).then(() => true, () => false)) {
          await productCard(page).locator("summary").click();
          await productCard(page).getByRole("button", { name: `Delete ${dish}` }).click();
          await page.getByRole("dialog").getByRole("button", { name: /delete/i }).last().click();
          await expect(productCard(page)).toHaveCount(0);
        }
      });
    }
    if (categoryCreated) {
      await step(async () => {
        await openPage(page, "/categories", /your categories/i);
        const c = page.locator("article").filter({ has: page.getByRole("heading", { name: category, exact: true }) });
        if (await c.first().waitFor({ timeout: 15_000 }).then(() => true, () => false)) {
          await c.first().locator("summary").click();
          await c.first().getByRole("button", { name: "Delete category" }).click();
          await page.getByRole("dialog").getByRole("button", { name: /delete/i }).last().click();
          await expect(c).toHaveCount(0);
        }
      });
    }
    if (tableCreated) {
      await step(async () => {
        await openTables(page);
        const node = tableCard(page);
        if (!(await node.innerText()).includes("Out of service")) {
          await node.locator("summary").first().click();
          await node.getByRole("button", { name: "Take table out of service" }).click();
          await page.getByRole("dialog").getByRole("button", { name: /out of service|confirm|remove/i }).last().click();
          await expect(node).toContainText("Out of service");
        }
      });
    }
  } finally {
    await ctx.close();
  }
  if (failures.length > 0) throw failures[0];
}

test.describe("diner ordering in Table tab mode", () => {
  test.beforeAll(() => requireWrites());
  test.afterAll(async ({ browser }) => {
    test.setTimeout(300_000);
    await dinerContext?.close().catch(() => undefined);
    await restore(browser);
  });

  test("setup: the suite's own category, product and table exist", async ({ page }) => {
    test.setTimeout(180_000);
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
    await dialog.getByLabel("Price in pesos").fill("1");
    await dialog.getByRole("button", { name: "Save product" }).click();
    productCreated = true;
    await expect(productCard(page)).toBeVisible({ timeout: 30_000 });

    await openPage(page, "/tables", /your tables/i);
    await page.getByRole("button", { name: "Add table" }).first().click();
    const tableDialog = page.getByRole("dialog");
    await tableDialog.getByLabel("Table number").fill(table);
    await tableDialog.getByRole("button", { name: "Remove one chair" }).click();
    await tableDialog.getByRole("button", { name: "Remove one chair" }).click();
    await tableDialog.getByRole("button", { name: /create table and 2 chairs/i }).click();
    tableCreated = true;
    await expect(tableCard(page)).toBeVisible();
  });

  test("ordering mode: the restaurant switches to Table tab", async ({ page }) => {
    modeSwitched = true;
    expect(await setMode(page, "tab")).toBe(true);
  });

  test("chair link: Copy ordering link yields the diner link for Chair 01", async ({ page, context, baseURL }) => {
    await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: new URL(baseURL!).origin });
    await openTables(page);
    await tableCard(page).click();
    await page.getByRole("button", { name: "View QR for Chair 01" }).click();
    await page.getByRole("button", { name: "Copy ordering link" }).click();
    await expect(page.getByText("Ordering link copied")).toBeVisible();
    dinerLink = await page.evaluate(() => navigator.clipboard.readText());
    expect(dinerLink).toMatch(/^https:\/\/order\.quickdishhub\.app\/t\/[A-Za-z0-9_-]+$/);
  });

  test("diner: adds the product and sends the round to the kitchen", async ({ browser }) => {
    test.setTimeout(180_000);
    expect(dinerLink, "the chair link from the previous test").not.toBe("");
    const diner = await browser.newContext({ storageState: undefined });
    dinerContext = diner;
    try {
      const page = await diner.newPage();
      // A product without modifiers is added straight from the menu ("Add <name>"); one with modifiers opens
      // an options sheet ("Choose options for <name>" -> "Add to order").
      const add = page.getByRole("button", { name: `Add ${dish}`, exact: true })
        .or(page.getByRole("button", { name: `Choose options for ${dish}` }));
      for (let attempt = 0; attempt < 3; attempt++) {
        await page.goto(dinerLink).catch(() => undefined);
        if (await add.first().waitFor({ timeout: 20_000 }).then(() => true, () => false)) break;
      }
      const opensSheet = ((await add.first().getAttribute("aria-label")) ?? "").startsWith("Choose options");
      await add.first().click();
      if (opensSheet) await page.getByRole("button", { name: /^Add to order/ }).click();
      await expect(page.getByRole("region", { name: "Your order" })).toContainText("1.00");
      await page.getByRole("button", { name: /View order/ }).click();
      await page.locator("button, a").filter({ hasText: /Review round/ }).last().click();
      await expect(page.getByRole("heading", { name: "Review your round" })).toBeVisible({ timeout: 30_000 });
      await expect(page.getByText(dish).first()).toBeVisible();
      await page.getByRole("button", { name: /Send to kitchen/ }).click();
      await page.waitForURL(/\/tab\//, { timeout: 60_000 });
      dinerTabPage = page;
    } catch (error) {
      await diner.close();
      dinerContext = undefined;
      throw error;
    }
  });

  test("kitchen: the round arrives as a new ticket and Start moves it to Preparing", async ({ page }) => {
    test.setTimeout(120_000);
    await openPage(page, "/kitchen", /your kitchen/i);
    const newColumn = page.getByRole("region", { name: "New orders" });
    await expect(newColumn.locator("article.qk-ticket").filter({ hasText: dish })).toBeVisible({ timeout: 60_000 });
    const ticket = kitchenTicket(page);
    orderNumber = ((await ticket.getByRole("button", { name: /^Start order / }).getAttribute("aria-label")) ?? "").replace(/^Start order /, "");
    expect(orderNumber).not.toBe("");
    const started = page.waitForResponse((response) => {
      if (!response.url().includes("/api/kitchen/orders/") || !response.url().endsWith("/transitions")) return false;
      try {
        return (response.request().postDataJSON() as { targetStatus?: string }).targetStatus === "PREPARING";
      } catch {
        return false;
      }
    });
    await ticket.getByRole("button", { name: /^Start order / }).click();
    expect((await started).ok()).toBe(true);
    await expect(page.getByRole("region", { name: "Preparing" }).locator("article.qk-ticket").filter({ hasText: dish })).toBeVisible({ timeout: 30_000 });
    await expect(ticket.getByRole("button", { name: /^Start order / })).toHaveCount(0);
    await expect(ticket.getByRole("button", { name: /^Complete order / })).toBeVisible();
  });

  test("diner: the customer status page reflects Preparing", async () => {
    test.setTimeout(120_000);
    expect(dinerTabPage, "the diner tab page from the send-to-kitchen test").toBeDefined();
    const page = dinerTabPage!;
    await page.reload();
    // In Table tab mode the diner's tab page lists each round with the kitchen's status.
    const round = page.getByRole("region", { name: "Rounds" }).getByRole("listitem").filter({ hasText: "Round 1" }).first();
    await expect(round).toContainText("Preparing", { timeout: 30_000 });
    await expect(round).not.toContainText(/Completed|Received/);
  });

  test("kitchen: Complete shows an Undo toast, Undo keeps the ticket, and a second Complete finishes it", async ({ page }) => {
    test.setTimeout(120_000);
    await openPage(page, "/kitchen", /your kitchen/i);
    const ticket = kitchenTicket(page);
    await expect(ticket).toBeVisible({ timeout: 30_000 });
    await ticket.getByRole("button", { name: /^Complete order / }).click();
    const undo = page.getByRole("button", { name: `Undo completion for ${orderNumber}` });
    await expect(undo).toBeVisible();
    await undo.click();
    await expect(undo).toHaveCount(0);
    await expect(page.getByRole("region", { name: "Preparing" }).locator("article.qk-ticket").filter({ hasText: dish })).toBeVisible();
    // Wait past the undo window to make sure the undo really cancelled the completion.
    await page.waitForTimeout(8_000);
    await page.reload();
    await expect(kitchenTicket(page)).toBeVisible({ timeout: 30_000 });

    await kitchenTicket(page).getByRole("button", { name: /^Complete order / }).click();
    await expect(page.getByRole("button", { name: `Undo completion for ${orderNumber}` })).toBeVisible();
    await expect(page.getByRole("button", { name: `Undo completion for ${orderNumber}` })).toHaveCount(0, { timeout: 20_000 });
    await page.reload();
    await expect(page.getByRole("heading", { name: /your kitchen/i })).toBeVisible();
    await expect(kitchenTicket(page)).toHaveCount(0, { timeout: 30_000 });
  });

  test("orders: the completed round is listed for the suite's table", async ({ page }) => {
    await openPage(page, "/orders", /your orders/i);
    await page.getByRole("searchbox", { name: "Search orders" }).fill(orderNumber);
    const row = page.getByRole("table", { name: "Order history" }).getByRole("row").filter({ hasText: orderNumber });
    await expect(row).toBeVisible({ timeout: 30_000 });
    await expect(row).toContainText(table);
    await expect(row).toContainText(/Completed/i);
  });

  test("tabs: the table's tab is open with one round and an unpaid balance", async ({ page }) => {
    await openTabs(page);
    const row = page.getByRole("row").filter({ hasText: table });
    await expect(row.first()).toBeVisible({ timeout: 30_000 });
    expect((await tabStatus(row.first())).trim()).toMatch(/^Open/);
    await expect(row.first()).toContainText("1.00");
    await row.first().getByRole("button", { name: /^Open tab / }).click();
    await expect(page.getByRole("button", { name: "Close tab", exact: true })).toBeVisible();
    // The tab detail lists the round by its order number, with the kitchen's status.
    await expect(page.getByText("Round 1", { exact: true })).toBeVisible();
    await expect(page.getByText(orderNumber, { exact: true })).toBeVisible();
    await expect(page.getByText("This table has not asked for the bill yet.")).toBeVisible();
  });

  test("tabs: the tab is closed without a payment", async ({ page }) => {
    expect(await closeOwnTabs(page)).toBeGreaterThan(0);
    // A closed tab leaves the open list (it may still show as Closed under recently closed tabs).
    expect(await hasOpenTab(page)).toBe(false);
  });

  test("ordering mode: the restaurant switches back to Pay per order", async ({ page }) => {
    expect(modeSwitched).toBe(true);
    expect(await setMode(page, "pay")).toBe(true);
    await expect(payPerOrder(page)).toBeChecked();
  });
});
