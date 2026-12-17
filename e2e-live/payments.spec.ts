import { expect, test } from "@playwright/test";
import { openPage } from "./helpers";

test.use({ storageState: "e2e-live/.state/staff.json" });

test.describe("payments (read-only)", () => {
  test.beforeEach(async ({ page }) => {
    await openPage(page, "/payments", /your payments/i);
  });

  test("shows the four summary cards", async ({ page }) => {
    const summary = page.getByRole("region", { name: "Payment summary" });
    for (const label of [/Collected/, /Pending/, /Failed/, /Refunded/]) {
      await expect(summary).toContainText(label);
    }
  });

  test("date range offers today, 7 days, 30 days and custom", async ({ page }) => {
    const range = page.getByRole("combobox", { name: "Payment date range" });
    for (const label of ["Today", "Last 7 days", "Last 30 days", "Custom"]) {
      await expect(range.getByRole("option", { name: label })).toHaveCount(1);
    }
    await range.selectOption({ label: "Last 30 days" });
    await expect(range).toHaveValue(/30/);
  });

  test("status filters can be selected", async ({ page }) => {
    for (const name of [/^Successful/, /^Pending/, /^Failed/, /^All/]) {
      await page.getByRole("button", { name }).first().click();
      await expect(page.getByRole("button", { name }).first()).toHaveAttribute("aria-pressed", "true");
    }
  });

  test("search with no match shows the empty state and Clear filters recovers", async ({ page }) => {
    await page.getByRole("searchbox", { name: "Search payments" }).fill("zzz-none");
    await expect(page.getByRole("heading", { name: "No payments found" })).toBeVisible();
    await page.getByRole("button", { name: "Clear filters" }).click();
    await expect(page.getByRole("searchbox", { name: "Search payments" })).toHaveValue("");
  });

  test("export control is available", async ({ page }) => {
    await expect(page.getByRole("button", { name: "Export payment records" })).toBeVisible();
  });
});
