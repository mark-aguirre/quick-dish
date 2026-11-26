import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import { customerUrl, fixture, secretCanaries, staffUrl } from "./fixtures";

async function addAndPay(page: import("@playwright/test").Page) {
  const { tenantA } = fixture();
  await page.goto(`${customerUrl}/t/${tenantA.scene}`);
  await expect(page.getByText("Table 12", { exact: false })).toBeVisible();
  const accessibility = await new AxeBuilder({ page }).analyze();
  expect(accessibility.violations.filter((item) => item.impact === "critical")).toEqual([]);
  await page.getByRole("button", { name: "Choose options for Chicken Adobo" }).click();
  await page.getByLabel("Steamed rice").check();
  await page.getByRole("button", { name: /Add to order/ }).click();
  await page.getByRole("button", { name: "View order" }).click();
  await page.getByRole("link", { name: /Checkout/ }).click();
  await page.getByRole("button", { name: /Pay/ }).click();
  await expect(page).toHaveURL(/\/test-payments\/cs_fake_/);
  const storage = await page.evaluate(() => JSON.stringify({
    local: Object.fromEntries(Object.entries(localStorage)),
    session: Object.fromEntries(Object.entries(sessionStorage)),
  }));
  for (const secret of [...secretCanaries(), tenantA.token, tenantA.password]) expect(storage).not.toContain(secret);
}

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

test("scan, modifiers, same-tab payment, kitchen workflow, and customer status", async ({ page, browser }) => {
  const responses: string[] = [];
  page.on("response", async (response) => {
    if (["document", "fetch", "xhr"].includes(response.request().resourceType())) {
      try { responses.push(await response.text()); } catch { /* Redirects and streams may not have bodies. */ }
    }
  });
  await addAndPay(page);
  await page.getByRole("button", { name: "Complete payment" }).click();
  await expect(page).toHaveURL(new RegExp(`^${customerUrl.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}/order/[0-9a-f-]+/return$`));
  await expect(page.getByText(/paid|kitchen|new/i).first()).toBeVisible();
  const orderLabel = await page.locator("p").filter({ hasText: /^Order / }).first().textContent();
  expect(orderLabel).toMatch(/^Order \d{8}-\d{4}$/);
  for (const secret of secretCanaries()) expect(responses.join("\n")).not.toContain(secret);

  const staff = await browser.newPage({ baseURL: staffUrl, ignoreHTTPSErrors: true });
  await signIn(staff);
  await staff.goto(`${staffUrl}/kitchen`);
  const ticket = staff.getByRole("article", { name: orderLabel! });
  await expect(ticket).toBeVisible();
  for (const action of [/Accept order/, /Start preparing/, /Mark ready/, /Complete order/]) {
    await ticket.getByRole("button", { name: action }).click();
  }
  await expect(ticket).toHaveCount(0);
  await page.reload();
  await expect(page.getByText(/completed/i).first()).toBeVisible();
  await staff.close();
});

test("a wallet return opened in a new tab retains the Secure order cookie", async ({ page, context }) => {
  await addAndPay(page);
  const fakeUrl = page.url();
  const returned = await context.newPage();
  await returned.goto(fakeUrl);
  await returned.getByRole("button", { name: "Complete payment" }).click();
  await expect(returned).toHaveURL(new RegExp(`^${customerUrl.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}/order/[0-9a-f-]+/return$`));
  const cookies = await context.cookies();
  expect(cookies.some((cookie) => cookie.name.startsWith("qd_order_") && cookie.secure && cookie.httpOnly)).toBe(true);
});
