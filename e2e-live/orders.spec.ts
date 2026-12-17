import { expect, test } from "@playwright/test";
import { openPage } from "./helpers";

test.use({ storageState: "e2e-live/.state/staff.json" });

test.describe("orders (read-only)", () => {
  test.beforeEach(async ({ page }) => {
    await openPage(page, "/orders", /your orders/i);
  });

  test("shows the history region, live status and result counters", async ({ page }) => {
    await expect(page.getByRole("region", { name: "Order history" })).toBeVisible();
    await expect(page.getByRole("status", { name: "Live order updates" })).toBeVisible();
    await expect(page.getByRole("region", { name: "Current order results" })).toContainText(/orders shown/);
  });

  test("offers every order status in the filter", async ({ page }) => {
    const status = page.getByRole("combobox", { name: "Status" });
    for (const label of ["All statuses", "Awaiting payment", "Payment failed", "New", "Accepted", "Preparing", "Ready", "Completed"]) {
      await expect(status.getByRole("option", { name: label, exact: true })).toHaveCount(1);
    }
  });

  test("filters apply and Clear filters resets them", async ({ page }) => {
    await page.getByRole("combobox", { name: "Status" }).selectOption({ label: "Completed" });
    await page.getByRole("searchbox", { name: "Search orders" }).fill("zzz-no-such-order");
    await expect(page.getByRole("combobox", { name: "Status" })).toHaveValue(/completed/i);
    await page.getByRole("button", { name: "Clear filters" }).click();
    await expect(page.getByRole("searchbox", { name: "Search orders" })).toHaveValue("");
    await expect(page.getByRole("combobox", { name: "Status" })).toHaveValue(/all|^$/i);
  });

  test("date range inputs accept a range", async ({ page }) => {
    const from = page.getByRole("textbox", { name: "From" });
    const to = page.getByRole("textbox", { name: "To", exact: true });
    await from.fill("2024-01-01");
    await to.fill("2024-01-31");
    await expect(from).toHaveValue("2024-01-01");
    await expect(to).toHaveValue("2024-01-31");
  });

  test("a search with no match shows an empty state, not an error", async ({ page }) => {
    await page.getByRole("searchbox", { name: "Search orders" }).fill("zzz-no-such-order");
    await expect(page.getByRole("region", { name: "Order history" })).toContainText(/no orders|0 orders shown/i);
  });
});
