import { expect, test } from "@playwright/test";
import { openPage } from "./helpers";

test.use({ storageState: "e2e-live/.state/staff.json" });

test.describe("discount claims and tabs", () => {
  test("discount claims page lists pending claims or an empty state, and refreshes", async ({ page }) => {
    await openPage(page, "/discounts", /discount claims/i);
    await expect(page.getByText(/Verify Senior Citizen and PWD claims/)).toBeVisible();
    await page.getByRole("button", { name: "Refresh" }).click();
    await expect(page.getByRole("heading", { name: /discount claims/i }).first()).toBeVisible();
    await expect(page.getByRole("heading", { name: /no pending discount claims/i }).or(page.getByRole("list")).first()).toBeVisible();
  });

  test("tabs page explains tab mode and shows the open-tab count", async ({ page }) => {
    await openPage(page, "/tabs", /^tabs$/i);
    await expect(page.getByText(/tabs? (are|is) open/i)).toBeVisible();
  });

  test("reports page exposes every range and CSV export", async ({ page }) => {
    await openPage(page, "/reports", /your reports/i);
    for (const name of ["Today", "Yesterday", "Last 7 days", "This month", "Custom"]) {
      await page.getByRole("button", { name, exact: true }).click();
      await expect(page.getByRole("heading", { name: "Daily sales" })).toBeVisible();
    }
    for (const name of ["Download sales CSV", "Download breakdown CSV", "Download payments CSV", "Download statutory CSV"]) {
      await expect(page.getByRole("button", { name }).or(page.getByRole("link", { name })).first()).toBeVisible();
    }
  });
});
