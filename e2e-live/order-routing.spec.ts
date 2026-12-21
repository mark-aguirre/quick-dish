import { expect, test, type Browser, type Locator, type Page } from "@playwright/test";
import { openPage, requireWrites, uniqueName } from "./helpers";

// Order routing by kitchen station: where a station's orders go, the category that follows it, the product that
// overrides it, and the board picker that reads them. The suite creates its own station, category and product
// (unique per-run names) and removes exactly those in afterAll. No order is placed and nothing is paid.
//
// An environment that predates the feature has no destination control on the station card, so the suite would
// have nothing to drive: beforeAll looks for that control once and every test skips with that reason when it is
// missing. The probe only reads, so it is safe before the feature ships, and the skip stops applying by itself
// the moment the control is there.
test.use({ storageState: "e2e-live/.state/staff.json" });
test.describe.configure({ mode: "serial" });

const station = uniqueName("Bar");
const category = uniqueName("RouteCat");
const dish = uniqueName("RouteDish");

/** What this run actually created, so cleanup removes only its own records, never by bare prefix. */
let stationCreated = false;
let categoryCreated = false;
let productCreated = false;
/** Whether this environment has shipped order routing. Set by the beforeAll probe. */
let routingDeployed = false;

const NOT_DEPLOYED = "Order routing by station is not deployed to this environment: the kitchen stations card "
  + "offers no 'Where its orders go' control.";

/** The three destinations, worded as the station card words them. */
const KITCHEN_BOARD = "Kitchen board (default)";
const OWN_BOARD = "Its own board";
const NO_TICKET = "No ticket (ready immediately)";

const OVERRIDE = "Send this item somewhere else than its category";

const openCategories = (page: Page) => openPage(page, "/categories", /your categories/i);
const openMenu = (page: Page) => openPage(page, "/menu", /your menu/i);
const categoryCard = (page: Page, title: string) =>
  page.locator("article").filter({ has: page.getByRole("heading", { name: title, exact: true }) });
const productCard = (page: Page, title: string) => page.getByRole("article", { name: title, exact: true });

/** Lists load after the heading, so give a record a moment to appear before deciding it is gone. */
const present = (node: Locator) => node.first().waitFor({ timeout: 15_000 }).then(() => true, () => false);

/** The settings page with its stations card loaded: the add form is what the card renders once it is ready. */
async function openSettings(page: Page) {
  await openPage(page, "/settings", /restaurant settings/i);
  await expect(page.getByRole("button", { name: "Save changes" })).toBeVisible({ timeout: 30_000 });
  await expect(page.getByRole("textbox", { name: "Station name" })).toBeVisible({ timeout: 30_000 });
}

const stationRow = (page: Page, name: string) =>
  page
    .getByRole("list", { name: "Kitchen stations" })
    .getByRole("listitem")
    .filter({ has: page.locator(`input[value="${name}"]`) });

/** Where this station's orders go, as the row's own control. */
const destinationOf = (page: Page, name: string) =>
  stationRow(page, name).getByLabel(`Where orders go for ${name}`);

async function deleteStation(page: Page, name: string) {
  const row = stationRow(page, name);
  if (!(await present(row))) return;
  await row.getByRole("button", { name: "Delete station" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Delete station" }).click();
  await expect(page.locator(`input[value="${name}"]`)).toHaveCount(0);
}

async function cleanup(browser: Browser, baseURL: string | undefined) {
  if (!stationCreated && !categoryCreated && !productCreated) return;
  const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL });
  const page = await ctx.newPage();
  const failures: unknown[] = [];
  try {
    // Each step is independent so one failure never strands the other records.
    if (productCreated) {
      try {
        await openMenu(page);
        const card = productCard(page, dish);
        if (await present(card)) {
          await card.locator("summary").click();
          await card.getByRole("button", { name: `Delete ${dish}` }).click();
          await page.getByRole("dialog").getByRole("button", { name: /delete/i }).last().click();
          await expect(card).toHaveCount(0);
        }
      } catch (error) {
        failures.push(error);
      }
    }
    if (categoryCreated) {
      try {
        await openCategories(page);
        const card = categoryCard(page, category);
        if (await present(card)) {
          await card.first().locator("summary").click();
          await card.first().getByRole("button", { name: "Delete category" }).click();
          await page.getByRole("dialog").getByRole("button", { name: /delete/i }).last().click();
          await expect(card).toHaveCount(0);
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

test.describe("order routing by kitchen station", () => {
  test.beforeAll(async ({ browser }) => {
    requireWrites();
    const ctx = await browser.newContext({
      storageState: "e2e-live/.state/staff.json",
      baseURL: test.info().project.use.baseURL,
    });
    const page = await ctx.newPage();
    try {
      await openSettings(page);
      routingDeployed = await page.getByLabel("Where its orders go").isVisible().catch(() => false);
    } finally {
      await ctx.close();
    }
  });

  test.beforeEach(() => {
    test.skip(!routingDeployed, NOT_DEPLOYED);
  });

  test.afterAll(async ({ browser }) => {
    test.setTimeout(240_000);
    await cleanup(browser, test.info().project.use.baseURL);
  });

  test("setup: a station with its own board, a category and a product exist", async ({ page }) => {
    await openSettings(page);
    await page.getByRole("textbox", { name: "Station name" }).fill(station);
    await page.getByLabel("Where its orders go").selectOption({ label: OWN_BOARD });
    await page.getByRole("button", { name: "Add station" }).click();
    stationCreated = true;
    await expect(page.getByText(`${station} is a station now.`)).toBeVisible();
    await expect(destinationOf(page, station).locator("option:checked")).toHaveText(OWN_BOARD);

    await openCategories(page);
    await page.getByRole("button", { name: "Add category" }).first().click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Category name").fill(category);
    await dialog.getByRole("button", { name: "Add category" }).click();
    categoryCreated = true;
    await expect(categoryCard(page, category)).toBeVisible();

    await openMenu(page);
    await page.getByRole("button", { name: "Add product" }).first().click();
    const form = page.getByRole("dialog");
    await form.getByLabel("Category").selectOption({ label: category });
    await form.getByLabel("Product name").fill(dish);
    await form.getByLabel("Price in pesos").fill("99.00");
    await form.getByRole("button", { name: "Save product" }).click();
    productCreated = true;
    await expect(productCard(page, dish)).toBeVisible();
  });

  test("station card: each destination is saved and survives a reload", async ({ page }) => {
    await openSettings(page);
    // Ends on its own board, which is what the category, product and board-picker tests below read.
    for (const destination of [KITCHEN_BOARD, NO_TICKET, OWN_BOARD]) {
      await destinationOf(page, station).selectOption({ label: destination });
      await stationRow(page, station).getByRole("button", { name: "Save station" }).click();
      await expect(page.getByText(`${station} is saved`)).toBeVisible();
      await page.reload();
      await expect(page.getByRole("textbox", { name: "Station name" })).toBeVisible({ timeout: 30_000 });
      await expect(destinationOf(page, station).locator("option:checked")).toHaveText(destination);
    }
  });

  test("categories: the category follows the station and the option says where its orders go", async ({ page }) => {
    await openCategories(page);
    await categoryCard(page, category).getByRole("button", { name: "Edit category" }).click();
    const select = page.getByRole("dialog").getByLabel("Station");
    const option = select.locator("option").filter({ hasText: station });
    await expect(option).toContainText("its own board");
    await select.selectOption((await option.getAttribute("value")) ?? "");
    await page.getByRole("dialog").getByRole("button", { name: /save|update/i }).click();
    await expect(page.getByRole("dialog")).toBeHidden();

    await page.reload();
    await categoryCard(page, category).getByRole("button", { name: "Edit category" }).click();
    await expect(page.getByRole("dialog").getByLabel("Station").locator("option:checked")).toContainText(station);
    await page.getByRole("dialog").getByRole("button", { name: "Cancel" }).click();
  });

  test("product form: an override sends the product to the station and persists", async ({ page }) => {
    await openMenu(page);
    await productCard(page, dish).getByRole("button", { name: "Edit", exact: true }).click();
    const form = page.getByRole("dialog");
    await form.getByRole("checkbox", { name: OVERRIDE }).check();
    await form.getByLabel("Kitchen routing").selectOption({ label: station });
    await form.getByRole("button", { name: "Save product" }).click();
    await expect(form).toBeHidden();

    await page.reload();
    await productCard(page, dish).getByRole("button", { name: "Edit", exact: true }).click();
    const reopened = page.getByRole("dialog");
    await expect(reopened.getByRole("checkbox", { name: OVERRIDE })).toBeChecked();
    await expect(reopened.getByLabel("Kitchen routing").locator("option:checked")).toHaveText(station);
    await reopened.getByRole("button", { name: "Cancel" }).click();
  });

  test("kitchen board: the board picker offers the station as a board of its own", async ({ page }) => {
    await openPage(page, "/kitchen", /your kitchen/i);
    const picker = page.getByRole("combobox", { name: "Board" });
    await expect(picker).toBeVisible({ timeout: 30_000 });
    await expect(picker.locator("option").filter({ hasText: station })).toContainText("(own board)");
  });

  test("delete: the station leaves the category, the product and the board picker", async ({ page }) => {
    await openSettings(page);
    await deleteStation(page, station);
    stationCreated = false;
    await page.reload();
    await expect(page.getByRole("textbox", { name: "Station name" })).toBeVisible({ timeout: 30_000 });
    await expect(page.locator(`input[value="${station}"]`)).toHaveCount(0);

    await openCategories(page);
    await categoryCard(page, category).getByRole("button", { name: "Edit category" }).click();
    const select = page.getByRole("dialog").getByLabel("Station");
    // The picker is hidden altogether when the account has no station left, which says the same thing.
    if (await select.isVisible().catch(() => false)) {
      await expect(select.locator("option").filter({ hasText: station })).toHaveCount(0);
      await expect(select.locator("option:checked")).toHaveText("Kitchen (default)");
    }
    await page.getByRole("dialog").getByRole("button", { name: "Cancel" }).click();

    await openMenu(page);
    await productCard(page, dish).getByRole("button", { name: "Edit", exact: true }).click();
    const form = page.getByRole("dialog");
    const override = form.getByRole("checkbox", { name: OVERRIDE });
    if (await override.isVisible().catch(() => false)) {
      await expect(override).not.toBeChecked();
    }
    await form.getByRole("button", { name: "Cancel" }).click();

    await openPage(page, "/kitchen", /your kitchen/i);
    await expect(page.locator("option").filter({ hasText: station })).toHaveCount(0);
  });
});
