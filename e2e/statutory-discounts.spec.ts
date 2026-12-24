import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import { apiUrl, customerUrl, fixture, signedIn, staffUrl } from "./fixtures";

const claimEvidence = { consent: { noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0", acknowledged: true }, customerName: "E2E Test Customer", idType: "TEST_ID", idReference: "TEST-00001234" };

/** One automatic percentage campaign, published and then archived by the test that needs it. */
async function publishDeal(api: import("@playwright/test").APIRequestContext, token: string, name: string, basisPoints: number) {
  const headers = { Authorization: `Bearer ${token}` };
  const now = Date.now();
  const created = await api.post(`${apiUrl}/api/staff/v1/promotions`, {
    headers,
    data: {
      name, type: "PERCENTAGE", activation: "AUTOMATIC", code: null, stacking: "EXCLUSIVE", priority: 100,
      startsAt: new Date(now - 3_600_000).toISOString(), endsAt: new Date(now + 86_400_000).toISOString(),
      minimumSpendCentavos: 0, includeAddOns: false, targets: [], schedules: [],
      reward: {
        percentageBasisPoints: basisPoints, fixedDiscountCentavos: null, maximumDiscountCentavos: null,
        buyQuantity: null, qualifierScope: null, rewardQuantity: null, rewardProductId: null,
        rewardDiscountBasisPoints: null, bundlePriceCentavos: null, bundleGroups: null,
      },
      usageLimits: { maximumRedemptions: null, maximumBudgetCentavos: null },
      compliance: { permitRequirement: "NOT_SURE", agency: null, permitNumber: null, validFrom: null, validUntil: null },
    },
  });
  expect(created.status(), await created.text()).toBe(201);
  const promotion = await created.json() as { id: string; version: number };
  const published = await api.post(`${apiUrl}/api/staff/v1/promotions/${promotion.id}/publish`, {
    headers, data: { expectedVersion: promotion.version },
  });
  expect(published.status(), await published.text()).toBe(200);
}

/** Archives every campaign of the restaurant, so one test's deals never price another's cart. */
async function archiveAll(api: import("@playwright/test").APIRequestContext, token: string) {
  const headers = { Authorization: `Bearer ${token}` };
  const list = await api.get(`${apiUrl}/api/staff/v1/promotions?page=0&size=100`, { headers });
  for (const promotion of ((await list.json()) as { items: Array<{ id: string; version: number; lifecycle: string }> }).items) {
    if (promotion.lifecycle === "ARCHIVED") continue;
    await api.post(`${apiUrl}/api/staff/v1/promotions/${promotion.id}/archive`, { headers, data: { expectedVersion: promotion.version } });
  }
}

async function signIn(page: import("@playwright/test").Page) {
  const { tenantA } = fixture();
  await page.goto(`${staffUrl}/login`);
  await page.getByLabel("Restaurant code").fill(tenantA.slug);
  await page.getByLabel("Email").fill(tenantA.email);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(tenantA.password);
  await Promise.all([page.waitForURL(signedIn), page.getByRole("button", { name: "Sign in" }).click()]);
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
  // The read carries derived fields the strict write schema does not take: the two stock flags are computed from
  // the counts, and the three identity fields are the server's.
  for (const key of ["id", "currency", "imageUrl", "lowStock", "soldOut"]) delete update[key];
  for (const group of (update.modifierGroups as Array<Record<string, unknown>> ?? [])) delete group.required;
  update.taxTreatment = "ZERO_RATED";
  update.statutoryDiscountEligible = false;
  expect((await request.put(`${apiUrl}/api/staff/v1/products/${product.id}`, { headers: admin, data: update })).status()).toBe(200);

  const verified = await request.post(`${apiUrl}/api/staff/v1/discount-claims/${seniorClaim.id}/verify`, { headers: admin, data: { expectedVersion: seniorClaim.version } });
  expect(verified.status()).toBe(200);
  const verifiedBody = await verified.json() as { calculation: Record<string, number> };
  expect(verifiedBody.calculation.grossCentavos).toBe(senior.calculation.grossCentavos);

  const originalUpdate = structuredClone(original) as Record<string, unknown>;
  for (const key of ["id", "currency", "imageUrl", "lowStock", "soldOut"]) delete originalUpdate[key];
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

/**
 * V22: the diner's own checkout panel, in a real browser, on an order that carries both a deal and a claim.
 * This is the layer that catches a selection stranded on the server: the panel can only name the comparison
 * if the selection travelled through CheckoutStart, the BFF schema and the browser schema.
 */
test("the checkout panel explains which benefit applied on a promoted claimed order", async ({ page, request, browserName }) => {
  test.skip(browserName === "webkit", "The stateful financial flow runs once in Chromium; shared UI suites cover WebKit.");
  const { tenantA } = fixture();
  await archiveAll(request, tenantA.token);
  await publishDeal(request, tenantA.token, "E2E Selection Deal", 2_000);
  try {
    await page.goto(`${customerUrl}/t/${tenantA.scene}`);
    await page.getByRole("button", { name: /^Mains/ }).click();
    await page.getByRole("button", { name: "Choose options for Chicken Adobo" }).click();
    await page.getByLabel("Steamed rice").check();
    await page.getByRole("button", { name: /Add to order/ }).click();
    await page.getByRole("button", { name: "View order" }).click();
    await page.getByRole("link", { name: /Checkout/ }).click();

    await page.getByRole("button", { name: /Senior \/ PWD discount/ }).click();
    await page.getByRole("radio", { name: "Senior Citizen" }).check();
    await page.getByLabel("Full name on ID").fill("E2E Panel Customer");
    await page.getByLabel("Senior Citizen ID number").fill("TEST-00009876");
    await page.getByRole("checkbox", { name: /agree to .* using my name and ID number/ }).check();
    await page.getByRole("button", { name: "Add discount" }).click();
    await page.getByRole("button", { name: /Submit for verification/ }).click();

    // Chicken Adobo 25000 plus steamed rice 5000. The deal takes 20% of the dish alone, because it does not
    // include add-ons, so it leaves 25000 to pay; the statutory benefit works from the VAT-exclusive base of
    // the whole eligible line and leaves 21429, so the benefit is selected and the deal is named as forgone.
    const breakdown = page.getByRole("region", { name: "Estimated price calculation" });
    await expect(breakdown).toBeVisible();
    await expect(breakdown).toContainText("Deal not applied");
    await expect(breakdown).toContainText("₱50.00");
    await expect(breakdown).toContainText("The Senior Citizen benefit gave you more than today’s deal on this order (₱214.29 instead of ₱250.00).");
    await expect(breakdown).toContainText("Senior Citizen discount");
    await expect(breakdown).toContainText("₱214.29");
    // The pre-change rows would have shown a zero VAT exemption and no explanation at all.
    await expect(breakdown).not.toContainText("₱0.00");
    await expect(page.getByText("Restaurant discounts")).toHaveCount(0);
    // The provisional caption names what a rejection costs, from the server's own merchant candidate.
    await expect(page.locator(".cm-payment__provisional")).toContainText(
      "This is the amount if your Senior Citizen ID is accepted. If it is not, today’s deal applies instead and you will pay ₱250.00.",
    );

    const accessibility = await new AxeBuilder({ page }).analyze();
    expect(accessibility.violations.filter((finding) => finding.impact === "critical")).toEqual([]);
    // V24: the page order is a deliberate h2 then h3, with one h1 for the page itself.
    expect(await page.getByRole("heading", { level: 1 }).count()).toBe(1);
    expect(await page.locator(".cm-payment > h2").count()).toBe(1);
    expect(await page.locator(".cm-calculation > h3").count()).toBe(1);
  } finally {
    await archiveAll(request, tenantA.token);
  }
});

/**
 * Release 2: the diner is shown both lawful options before checkout and takes the statutory one even though
 * today's deal looks cheaper. This is the layer that proves the whole path - the quote carries the claim
 * intent, the comparison reaches the browser, the chosen preference travels with the claim, and the server
 * records the diner's choice rather than the better amount.
 */
test("a diner chooses the statutory discount over a cheaper-looking deal", async ({ page, request, browserName }) => {
  test.skip(browserName === "webkit", "The stateful financial flow runs once in Chromium; shared UI suites cover WebKit.");
  const { tenantA } = fixture();
  await archiveAll(request, tenantA.token);
  // Chicken Adobo 25000 plus steamed rice 5000. The deal takes 40% of the dish alone, because it does not
  // include add-ons, so it leaves 20000 to pay, while the benefit leaves 21429: the deal is the cheaper
  // option and the recommendation, and keeping it is lawful. The diner chooses the benefit anyway.
  await publishDeal(request, tenantA.token, "E2E Choice Deal", 4_000);
  try {
    await page.goto(`${customerUrl}/t/${tenantA.scene}`);
    await page.getByRole("button", { name: /^Mains/ }).click();
    await page.getByRole("button", { name: "Choose options for Chicken Adobo" }).click();
    await page.getByLabel("Steamed rice").check();
    await page.getByRole("button", { name: /Add to order/ }).click();
    await page.getByRole("button", { name: "View order" }).click();
    await page.getByRole("link", { name: /Checkout/ }).click();

    await page.getByRole("button", { name: /Senior \/ PWD discount/ }).click();
    await page.getByRole("radio", { name: "Senior Citizen" }).check();
    await page.getByLabel("Full name on ID").fill("E2E Choosing Customer");
    await page.getByLabel("Senior Citizen ID number").fill("TEST-00005678");
    await page.getByRole("checkbox", { name: /agree to .* using my name and ID number/ }).check();
    await page.getByRole("button", { name: "Add discount" }).click();

    // Both options are priced before any order exists, which is what makes the choice informed.
    const compare = page.locator(".cm-payment__compare");
    await expect(compare).toContainText("With your Senior Citizen discount you pay ₱214.29.");
    await expect(compare).toContainText("With today’s restaurant deal you pay ₱200.00.");
    await expect(compare).toContainText("We will use today’s deal unless you choose your Senior Citizen discount.");

    await page.getByRole("button", { name: /Senior \/ PWD discount/ }).click();
    const choice = page.getByRole("radiogroup", { name: "Which discount to use" });
    await expect(choice).toBeVisible();
    await expect(choice.getByRole("radio", { name: /restaurant deal/ })).toBeChecked();
    await expect(choice.getByRole("radio", { name: /restaurant deal/ })).toBeEnabled();

    // V24: the choice control itself is covered by the accessibility run, while it is on screen.
    const choiceAccessibility = await new AxeBuilder({ page }).analyze();
    expect(choiceAccessibility.violations.filter((finding) => finding.impact === "critical")).toEqual([]);

    await choice.getByRole("radio", { name: /Senior Citizen discount/ }).check();
    await page.getByRole("button", { name: "Add discount" }).click();

    // The last statement about which discount applies before paying names the diner's own choice, not the
    // default they declined.
    await expect(compare).toContainText("You chose your Senior Citizen discount, so we will use it.");

    await page.getByRole("button", { name: /Submit for verification/ }).click();

    const breakdown = page.getByRole("region", { name: "Estimated price calculation" });
    await expect(breakdown).toBeVisible();
    await expect(breakdown).toContainText("You chose the Senior Citizen benefit (₱214.29) instead of today’s deal (₱200.00).");
    await expect(breakdown).toContainText("Deal not applied");
    await expect(breakdown).toContainText("₱100.00");
    await expect(breakdown).toContainText("₱214.29");
    await expect(page.locator(".cm-payment__provisional")).toContainText(
      "This is the amount if your Senior Citizen ID is accepted. If it is not, today’s deal applies instead and you will pay ₱200.00.",
    );

    const accessibility = await new AxeBuilder({ page }).analyze();
    expect(accessibility.violations.filter((finding) => finding.impact === "critical")).toEqual([]);
  } finally {
    await archiveAll(request, tenantA.token);
  }
});
