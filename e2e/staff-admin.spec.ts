import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import { fixture, signedIn, staffUrl } from "./fixtures";

async function signIn(page: import("@playwright/test").Page) {
  const { tenantA } = fixture();
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(tenantA.slug);
  await page.getByLabel("Email").fill(tenantA.email);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(tenantA.password);
  await expect(page.getByLabel("Restaurant code")).toHaveValue(tenantA.slug);
  await expect(page.getByLabel("Email")).toHaveValue(tenantA.email);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

test("administrator manages catalog items and chair-specific table QR codes", async ({ page }, testInfo) => {
  await signIn(page);
  await page.goto(`${staffUrl}/categories`);
  const axe = await new AxeBuilder({ page }).analyze();
  expect(axe.violations.filter((item) => item.impact === "critical")).toEqual([]);
  const suffix = `${testInfo.project.name}-${fixture().tenantA.slug.slice(-6)}`;
  const createdName = `Desserts ${suffix}`;
  const updatedName = `Sweets ${suffix}`;
  await page.getByRole("button", { name: "Add category" }).click();
  const addDialog = page.getByRole("dialog", { name: "Add category" });
  await addDialog.getByLabel("Category name").fill(createdName);
  await addDialog.getByLabel("Display order").fill(testInfo.project.name === "webkit" ? "32" : "31");
  await addDialog.getByRole("button", { name: "Add category" }).click();
  await expect(page.getByText(createdName, { exact: true })).toBeVisible();

  const createdCard = page.getByRole("article").filter({ has: page.getByRole("heading", { level: 3, name: createdName }) });
  await createdCard.getByRole("button", { name: "Edit category" }).click();
  await page.getByLabel("Category name").fill(updatedName);
  await page.getByRole("button", { name: "Save category" }).click();
  await expect(page.getByText(updatedName, { exact: true })).toBeVisible();
  const updatedCard = page.getByRole("article").filter({ has: page.getByRole("heading", { level: 3, name: updatedName }) });
  await updatedCard.getByLabel(`More actions for ${updatedName}`).click();
  await updatedCard.getByRole("button", { name: "Delete category" }).click();
  await page.getByRole("button", { name: "Delete category" }).click();
  await expect(page.getByText(updatedName, { exact: true })).toHaveCount(0);

  await page.goto(`${staffUrl}/tables`);
  await expect(page.getByRole("heading", { level: 2, name: "Table 12", exact: true })).toBeVisible();
  await expect(page.getByAltText("QR code for Table 12 · Chair 01")).toBeVisible();
  await expect(page.getByText("4 chairs · 4 enabled").first()).toBeVisible();
  await expect(page.getByRole("button", { name: "Save PNG" })).toBeVisible();
  await expect(page.getByRole("button", { name: "Copy ordering link" })).toBeVisible();

  await page.evaluate(() => { window.print = () => undefined; });
  await page.getByRole("button", { name: "Print all QR codes" }).click();
  const preview = page.getByRole("region", { name: "Print preview for 4 chairs" });
  await expect(preview).toBeVisible();
  await expect(preview.getByText("Table 12")).toHaveCount(4);
  for (const label of ["Chair 01", "Chair 02", "Chair 03", "Chair 04"]) {
    await expect(preview.getByText(label, { exact: true })).toBeVisible();
  }
  await preview.getByRole("button", { name: "Close print view" }).click();

  const card = page.getByRole("article", { name: "Table 12" });
  await card.getByLabel("More actions for Table 12").click();
  await card.getByRole("button", { name: "Edit table" }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByRole("button", { name: "Remove one chair" }).click();
  await expect(dialog.getByText("Choose which chairs to keep")).toBeVisible();
  await dialog.getByRole("button", { name: "Save table" }).click();
  await expect(dialog.getByRole("alert")).toContainText("Choose exactly 3 chairs to keep");
  await dialog.getByRole("button", { name: "Cancel" }).click();
});
