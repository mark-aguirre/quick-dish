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
  await expect(page.getByLabel("Restaurant code")).toHaveValue(tenantA.slug);
  await expect(page.getByLabel("Email")).toHaveValue(tenantA.email);
  await Promise.all([
    page.waitForURL(`${staffUrl}/menu`, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

test("administrator can create, update, and delete a project-unique category and download a labeled QR", async ({ page }, testInfo) => {
  await signIn(page);
  await page.goto(`${staffUrl}/categories`);
  const axe = await new AxeBuilder({ page }).analyze();
  expect(axe.violations.filter((item) => item.impact === "critical")).toEqual([]);
  const suffix = `${testInfo.project.name}-${fixture().tenantA.slug.slice(-6)}`;
  const createdName = `Desserts ${suffix}`;
  const updatedName = `Sweets ${suffix}`;
  await page.getByLabel("Category name").fill(createdName);
  await page.getByLabel("Category position").fill(testInfo.project.name === "webkit" ? "32" : "31");
  await page.getByRole("button", { name: "Add category" }).click();
  await expect(page.getByText(createdName, { exact: true })).toBeVisible();

  await page.getByRole("button", { name: `Edit ${createdName}` }).click();
  await page.getByLabel("Category name").fill(updatedName);
  await page.getByRole("button", { name: "Save category" }).click();
  await expect(page.getByText(updatedName, { exact: true })).toBeVisible();
  await page.getByRole("button", { name: `More actions for ${updatedName}` }).click();
  await page.getByRole("button", { name: `Delete ${updatedName}` }).click();
  await page.getByRole("button", { name: "Delete category" }).click();
  await expect(page.getByText(updatedName, { exact: true })).toHaveCount(0);

  await page.goto(`${staffUrl}/tables`);
  await expect(page.getByRole("heading", { level: 2, name: "Table 12" })).toBeVisible();
  await expect(page.getByAltText("QR code for Table 12")).toBeVisible();
  const download = page.waitForEvent("download");
  await page.getByRole("link", { name: "Download SVG for a print shop" }).click();
  expect((await download).suggestedFilename()).toMatch(/table-12.*\.svg/i);
});
