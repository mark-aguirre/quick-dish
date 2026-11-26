import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import { fixture, staffUrl } from "./fixtures";

async function signIn(page: import("@playwright/test").Page) {
  const { tenantA } = fixture();
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(tenantA.slug);
  await page.getByLabel("Email").fill(tenantA.email);
  await page.getByLabel("Password").fill(tenantA.password);
  await page.getByRole("button", { name: "Sign in" }).click();
  await page.waitForURL(`${staffUrl}/menu`, { waitUntil: "networkidle" });
}

test("administrator can create a category and download a labeled QR", async ({ page }) => {
  await signIn(page);
  await page.goto(`${staffUrl}/categories`);
  const axe = await new AxeBuilder({ page }).analyze();
  expect(axe.violations.filter((item) => item.impact === "critical")).toEqual([]);
  await page.getByLabel("Category name").fill("Desserts");
  await page.getByLabel("Category position").fill("2");
  await page.getByRole("button", { name: "Add category" }).click();
  await expect(page.getByText("Desserts")).toBeVisible();

  await page.goto(`${staffUrl}/tables`);
  await page.getByRole("button", { name: "Download QR", exact: true }).click();
  await page.getByRole("button", { name: "Prepare SVG" }).click();
  const download = page.waitForEvent("download");
  await page.getByRole("link", { name: "Download Table 12 QR" }).click();
  expect((await download).suggestedFilename()).toMatch(/table-12.*\.svg/i);
});
