import { expect, test } from "@playwright/test";

test.use({ storageState: "e2e-live/.state/staff.json" });

const pages: Array<[string, string, RegExp]> = [
  ["/menu", "Menu", /your menu/i],
  ["/categories", "Categories", /your categories/i],
  ["/tables", "Tables & QR", /your tables/i],
  ["/orders", "Orders", /your orders/i],
  ["/tabs", "Tabs", /^tabs$/i],
  ["/kitchen", "Kitchen", /your kitchen/i],
  ["/discounts", "Discount claims", /discount claims/i],
  ["/promotions", "Promotions", /promotions/i],
  ["/payments", "Payments", /your payments/i],
  ["/reports", "Reports", /your reports/i],
  ["/staff", "Staff", /^staff$/i],
  ["/settings", "Settings", /restaurant settings/i],
];

test.describe("console navigation", () => {
  for (const [path, , heading] of pages) {
    test(`${path} renders its heading without errors`, async ({ page }) => {
      const errors: string[] = [];
      page.on("pageerror", (e) => errors.push(e.message));
      const res = await page.goto(path);
      expect(res?.status()).toBeLessThan(400);
      await expect(page.getByRole("heading", { name: heading }).first()).toBeVisible();
      expect(errors).toEqual([]);
    });
  }

  test("sidebar links navigate to each page", async ({ page }) => {
    await page.goto("/menu");
    for (const [path, label] of pages) {
      // A link may carry a live count badge in its name ("Kitchen 4 kitchen orders").
      await page.locator("nav").getByRole("link", { name: new RegExp(`^${label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}( \\d+ .*)?$`) }).click();
      await expect(page).toHaveURL(new RegExp(`${path}$`));
    }
  });
});
