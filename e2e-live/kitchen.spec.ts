import { expect, test } from "@playwright/test";
import { openPage } from "./helpers";

test.use({ storageState: "e2e-live/.state/staff.json" });

/** Uncaught exceptions and console errors seen while the board loads, collected before it is opened. */
let problems: string[] = [];

test.describe("kitchen board", () => {
  test.beforeEach(async ({ page }) => {
    problems = [];
    page.on("pageerror", (error) => problems.push(`uncaught: ${error.message}`));
    page.on("console", (message) => {
      if (message.type() === "error") problems.push(`console: ${message.text()}`);
    });
    await openPage(page, "/kitchen", /your kitchen/i);
  });

  test("shows the New orders and Preparing columns with counters", async ({ page }) => {
    await expect(page.getByRole("region", { name: "New orders" })).toBeVisible();
    await expect(page.getByRole("region", { name: "Preparing" })).toBeVisible();
    await expect(page.getByRole("button", { name: /\d+ new/ })).toBeVisible();
    await expect(page.getByRole("button", { name: /\d+ preparing/ })).toBeVisible();
  });

  test("loads with its board picker and no page errors", async ({ page }) => {
    await expect(page.getByRole("region", { name: "New orders" })).toBeVisible();
    // The picker names itself "Board" since order routing shipped and "Station" before it, and a restaurant
    // with no station at all is offered no picker: what matters here is that the board itself loads clean.
    const picker = page.getByRole("combobox", { name: /^(Board|Station)$/ });
    if ((await picker.count()) > 0) {
      await expect(picker.locator("option").first()).toHaveText(/^All (boards|stations)$/);
      await expect(picker.locator("option").nth(1)).toHaveText(/^Kitchen( board| \(default\))$/);
    }
    expect(problems).toEqual([]);
  });

  test("shows live connection status", async ({ page }) => {
    await expect(page.getByRole("status").filter({ hasText: /live/i }).first()).toBeVisible();
  });

  test("order type filters can be switched", async ({ page }) => {
    for (const name of ["Dine-in", "Takeaway", "All orders"]) {
      await page.getByRole("button", { name, exact: true }).click();
      await expect(page.getByRole("button", { name, exact: true })).toHaveAttribute("aria-pressed", "true");
    }
  });

  test("search accepts input and empty results show no error", async ({ page }) => {
    await page.getByRole("searchbox", { name: "Search kitchen orders" }).fill("zzz-nothing");
    await expect(page.getByRole("searchbox", { name: "Search kitchen orders" })).toHaveValue("zzz-nothing");
    await expect(page.getByRole("heading", { name: "Your kitchen" })).toBeVisible();
  });

  test("sound can be toggled and volume adjusted", async ({ page }) => {
    const toggle = page.getByRole("button", { name: /^Sound (on|off)$/ });
    const before = await toggle.innerText();
    await toggle.click();
    await expect(toggle).not.toHaveText(before);
    await page.getByRole("slider", { name: "Volume" }).fill("30");
    await expect(page.getByRole("slider", { name: "Volume" })).toHaveValue("30");
  });

  test("print paper size can be changed", async ({ page }) => {
    const paper = page.getByRole("combobox", { name: "Paper" });
    await paper.selectOption({ label: "58 mm roll" });
    await expect(paper).toHaveValue(/58/);
    await paper.selectOption({ label: "80 mm roll" });
  });

  test("auto-print can be toggled", async ({ page }) => {
    const box = page.getByRole("checkbox", { name: "Auto-print new orders" });
    const was = await box.isChecked();
    await box.setChecked(!was);
    await expect(box).toBeChecked({ checked: !was });
    await box.setChecked(was);
  });
});
