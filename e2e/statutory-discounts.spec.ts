import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import { apiUrl, fixture, staffUrl } from "./fixtures";

const claimEvidence = { customerName: "E2E Test Customer", idType: "TEST_ID", idReference: "TEST-00001234" };

async function signIn(page: import("@playwright/test").Page) {
  const { tenantA } = fixture();
  await page.goto(`${staffUrl}/login`);
  await page.getByLabel("Restaurant code").fill(tenantA.slug);
  await page.getByLabel("Email").fill(tenantA.email);
  await page.getByLabel("Password").fill(tenantA.password);
  await Promise.all([page.waitForURL(`${staffUrl}/menu`), page.getByRole("button", { name: "Sign in" }).click()]);
}

test("statutory claims move from public checkout through staff review to one frozen payment", async ({ request, browserName, browser }) => {
  test.skip(browserName === "webkit", "The stateful financial flow runs once in Chromium; shared UI suites cover WebKit.");
  const { tenantA, tenantB } = fixture();
  const admin = { Authorization: `Bearer ${tenantA.token}` };
  const menuResponse = await request.get(`${apiUrl}/api/public/v1/tables/${tenantA.scene}/menu`);
  const menu = await menuResponse.json() as { categories: Array<{ products: Array<{ id: string; name: string }> }> };
  const product = menu.categories.flatMap((category) => category.products).find((item) => item.name === "Garlic Rice")!;

  async function checkout(type?: "SENIOR_CITIZEN" | "PWD") {
    const response = await request.post(`${apiUrl}/api/public/v1/tables/${tenantA.scene}/checkout`, {
      data: { clientRequestId: crypto.randomUUID(), items: [{ productId: product.id, quantity: 1 }],
        ...(type ? { statutoryClaim: { type, ...claimEvidence } } : {}) },
    });
    expect(response.status()).toBe(201);
    return await response.json() as { state: string; orderPublicId: string; orderAccessToken: string; checkoutUrl: string | null; amountCentavos: number; calculation: Record<string, number> };
  }

  const regular = await checkout();
  expect(regular.state).toBe("READY_FOR_PAYMENT");
  expect(regular.checkoutUrl).toContain("/test-payments/cs_fake_");

  const senior = await checkout("SENIOR_CITIZEN");
  expect(senior.state).toBe("AWAITING_VERIFICATION");
  expect(senior.checkoutUrl).toBeNull();
  expect(senior.calculation.grossCentavos! - senior.calculation.vatExemptCentavos! - senior.calculation.discountCentavos!)
    .toBe(senior.calculation.payableCentavos);

  const queue = await request.get(`${apiUrl}/api/staff/v1/discount-claims?status=PENDING&page=0&size=100`, { headers: admin });
  const claims = await queue.json() as { items: Array<{ id: string; orderId: string; type: string; version: number }> };
  const seniorClaim = claims.items.find((claim) => claim.type === "SENIOR_CITIZEN")!;
  expect(seniorClaim).toBeTruthy();
  expect((await request.get(`${apiUrl}/api/staff/v1/discount-claims/${seniorClaim.id}`, { headers: { Authorization: `Bearer ${tenantB.token}` } })).status()).toBe(404);

  const staffContext = await browser.newContext({ baseURL: staffUrl, ignoreHTTPSErrors: true });
  const staff = await staffContext.newPage();
  await signIn(staff);
  await staff.goto(`${staffUrl}/discounts`);
  await expect(staff.getByText("E2E Test Customer").first()).toBeVisible();
  const accessibility = await new AxeBuilder({ page: staff }).analyze();
  expect(accessibility.violations.filter((finding) => finding.impact === "critical")).toEqual([]);
  await staffContext.close();

  const originalResponse = await request.get(`${apiUrl}/api/staff/v1/products/${product.id}`, { headers: admin });
  const original = await originalResponse.json() as Record<string, unknown>;
  const update = structuredClone(original) as Record<string, unknown>;
  for (const key of ["id", "currency", "imageUrl"]) delete update[key];
  for (const group of (update.modifierGroups as Array<Record<string, unknown>> ?? [])) delete group.required;
  update.taxTreatment = "ZERO_RATED";
  update.statutoryDiscountEligible = false;
  expect((await request.put(`${apiUrl}/api/staff/v1/products/${product.id}`, { headers: admin, data: update })).status()).toBe(200);

  const verified = await request.post(`${apiUrl}/api/staff/v1/discount-claims/${seniorClaim.id}/verify`, { headers: admin, data: { expectedVersion: seniorClaim.version } });
  expect(verified.status()).toBe(200);
  const verifiedBody = await verified.json() as { calculation: Record<string, number> };
  expect(verifiedBody.calculation.grossCentavos).toBe(senior.calculation.grossCentavos);

  const originalUpdate = structuredClone(original) as Record<string, unknown>;
  for (const key of ["id", "currency", "imageUrl"]) delete originalUpdate[key];
  for (const group of (originalUpdate.modifierGroups as Array<Record<string, unknown>> ?? [])) delete group.required;
  await request.put(`${apiUrl}/api/staff/v1/products/${product.id}`, { headers: admin, data: originalUpdate });

  const orderHeaders = { "X-Order-Token": senior.orderAccessToken };
  const status = await request.get(`${apiUrl}/api/public/v1/orders/${senior.orderPublicId}`, { headers: orderHeaders });
  expect(await status.json()).toMatchObject({ statutoryClaim: { status: "VERIFIED", maskedIdReference: "••••1234" }, calculation: { provisional: false } });
  const paid = await request.post(`${apiUrl}/api/public/v1/orders/${senior.orderPublicId}/payment`, { headers: orderHeaders });
  const paidAgain = await request.post(`${apiUrl}/api/public/v1/orders/${senior.orderPublicId}/payment`, { headers: orderHeaders });
  expect((await paid.json()).checkoutUrl).toBe((await paidAgain.json()).checkoutUrl);

  const pwd = await checkout("PWD");
  const pwdQueue = await request.get(`${apiUrl}/api/staff/v1/discount-claims?status=PENDING&page=0&size=100`, { headers: admin });
  const pwdClaim = (await pwdQueue.json() as { items: Array<{ id: string; type: string; version: number }> }).items.find((claim) => claim.type === "PWD")!;
  expect((await request.post(`${apiUrl}/api/staff/v1/discount-claims/${pwdClaim.id}/reject`, { headers: admin, data: { expectedVersion: pwdClaim.version, reason: "E2E rejection" } })).status()).toBe(200);
  const rejectedPayment = await request.post(`${apiUrl}/api/public/v1/orders/${pwd.orderPublicId}/payment`, { headers: { "X-Order-Token": pwd.orderAccessToken } });
  expect((await rejectedPayment.json()).amountCentavos).toBe(pwd.calculation.grossCentavos);
});
