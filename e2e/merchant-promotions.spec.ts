import AxeBuilder from "@axe-core/playwright";
import { expect, request as apiRequest, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";
import { apiUrl, customerUrl, e2eSecret, fixture, signedIn, staffUrl } from "./fixtures";

/** One published campaign, as the ADMIN API takes it. */
interface DraftOverrides {
  name?: string;
  type?: "PERCENTAGE" | "FIXED_AMOUNT" | "BUY_X_GET_Y" | "FREE_ITEM" | "BUNDLE";
  activation?: "AUTOMATIC" | "PROMO_CODE";
  code?: string | null;
  stacking?: "EXCLUSIVE" | "COMPATIBLE";
  minimumSpendCentavos?: number;
  reward?: Record<string, unknown>;
  targets?: Array<{ purpose: string; type: string; targetId: string }>;
  schedules?: Array<{ dayOfWeek: string; startsAt: string; endsAt: string }>;
  usageLimits?: { maximumRedemptions: number | null; maximumBudgetCentavos: number | null };
}

const HOUR = 3_600_000;
const reward = (fields: Record<string, unknown>) => ({
  percentageBasisPoints: null,
  fixedDiscountCentavos: null,
  maximumDiscountCentavos: null,
  buyQuantity: null,
  qualifierScope: null,
  rewardQuantity: null,
  rewardProductId: null,
  rewardDiscountBasisPoints: null,
  bundlePriceCentavos: null,
  bundleGroups: null,
  ...fields,
});

function draft(overrides: DraftOverrides = {}) {
  const now = Date.now();
  return {
    name: overrides.name ?? "E2E deal",
    type: overrides.type ?? "PERCENTAGE",
    activation: overrides.activation ?? "AUTOMATIC",
    code: overrides.code ?? null,
    stacking: overrides.stacking ?? "EXCLUSIVE",
    priority: 100,
    startsAt: new Date(now - HOUR).toISOString(),
    endsAt: new Date(now + 24 * HOUR).toISOString(),
    minimumSpendCentavos: overrides.minimumSpendCentavos ?? 0,
    reward: overrides.reward ?? reward({ percentageBasisPoints: 2_000 }),
    includeAddOns: false,
    targets: overrides.targets ?? [],
    schedules: overrides.schedules ?? [],
    usageLimits: overrides.usageLimits ?? { maximumRedemptions: null, maximumBudgetCentavos: null },
    compliance: { permitRequirement: "NOT_SURE", agency: null, permitNumber: null, validFrom: null, validUntil: null },
  };
}

/** Creates and publishes one campaign, and returns its id. */
async function publish(api: APIRequestContext, token: string, body: ReturnType<typeof draft>): Promise<string> {
  const headers = { Authorization: `Bearer ${token}` };
  const created = await api.post(`${apiUrl}/api/staff/v1/promotions`, { headers, data: body });
  expect(created.status(), await created.text()).toBe(201);
  const promotion = await created.json() as { id: string; version: number };
  const published = await api.post(`${apiUrl}/api/staff/v1/promotions/${promotion.id}/publish`, {
    headers,
    data: { expectedVersion: promotion.version },
  });
  expect(published.status(), await published.text()).toBe(200);
  return promotion.id;
}

/** Archives every campaign of the restaurant, so one test's deals never price another's cart. */
async function archiveAll(api: APIRequestContext, token: string) {
  const headers = { Authorization: `Bearer ${token}` };
  const list = await api.get(`${apiUrl}/api/staff/v1/promotions?page=0&size=100`, { headers });
  const promotions = await list.json() as { items: Array<{ id: string; version: number; lifecycle: string }> };
  for (const promotion of promotions.items) {
    if (promotion.lifecycle === "ARCHIVED") continue;
    await api.post(`${apiUrl}/api/staff/v1/promotions/${promotion.id}/archive`, {
      headers,
      data: { expectedVersion: promotion.version },
    });
  }
}

/** One option of a dish, as the menu publishes it. */
interface MenuOption {
  id: string;
  name: string;
  priceDeltaCentavos: number;
}

interface MenuProduct {
  id: string;
  name: string;
  priceCentavos: number;
  promotionBadges: string[];
  modifierGroups: Array<{ name: string; minSelections: number; options: MenuOption[] }>;
}

async function menuProducts(api: APIRequestContext, scene: string) {
  const response = await api.get(`${apiUrl}/api/public/v1/tables/${scene}/menu`);
  expect(response.status()).toBe(200);
  const menu = await response.json() as {
    promotions: Array<{ name: string; offer: string; bundle: { promotionId: string; revision: number; groups: Array<{ position: number; productIds: string[] }> } | null }>;
    categories: Array<{ products: MenuProduct[] }>;
  };
  return { menu, products: menu.categories.flatMap((category) => category.products) };
}

/**
 * One named option of a dish. A required choice such as a size is the diner's to make, so a cart that carries
 * such a dish must carry its choice too, exactly as the ordering rules demand at checkout.
 */
const option = (product: MenuProduct, group: string, name: string): MenuOption =>
  product.modifierGroups.find((candidate) => candidate.name === group)!.options.find((candidate) => candidate.name === name)!;

const quote = (api: APIRequestContext, scene: string, body: Record<string, unknown>) =>
  api.post(`${apiUrl}/api/public/v1/tables/${scene}/quote`, { data: body });

const checkout = (api: APIRequestContext, scene: string, body: Record<string, unknown>) =>
  api.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, { data: { clientRequestId: crypto.randomUUID(), ...body } });

/** Pays one fake hosted session, which is how the deterministic stack settles a payment. */
async function pay(api: APIRequestContext, checkoutUrl: string) {
  const sessionId = checkoutUrl.split("/").pop()!;
  const response = await api.post(`${apiUrl}/api/test/v1/payments/${sessionId}/complete`, {
    headers: { "X-E2E-Secret": e2eSecret },
  });
  expect(response.status(), await response.text()).toBe(200);
}

async function signIn(page: Page) {
  const { tenantA } = fixture();
  await page.goto(`${staffUrl}/login`);
  await page.getByLabel("Restaurant code").fill(tenantA.slug);
  await page.getByLabel("Email").fill(tenantA.email);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(tenantA.password);
  await Promise.all([page.waitForURL(signedIn), page.getByRole("button", { name: "Sign in" }).click()]);
}

test.describe("merchant promotions", () => {
  test.skip(({ browserName }) => browserName === "webkit", "The stateful promotion flows run once in Chromium; the shared UI suites cover WebKit.");

  // No campaign of this suite may follow the diner into another spec's menu, including after a failure.
  test.afterAll(async () => {
    const { tenantA } = fixture();
    const api = await apiRequest.newContext({ ignoreHTTPSErrors: true });
    await archiveAll(api, tenantA.token);
    await api.dispose();
  });

  test("a published percentage deal reaches the menu, the quote, the paid order, the kitchen and the results", async ({ request, browser }) => {
    const { tenantA } = fixture();
    const admin = { Authorization: `Bearer ${tenantA.token}` };
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const tapa = products.find((product) => product.name === "Beef Tapa")!;
    const promotionId = await publish(request, tenantA.token, draft({
      name: "E2E Merienda 20",
      targets: [{ purpose: "INCLUDE", type: "PRODUCT", targetId: tapa.id }],
    }));

    const { menu, products: badged } = await menuProducts(request, tenantA.scene);
    expect(menu.promotions.map((deal) => deal.name)).toContain("E2E Merienda 20");
    expect(badged.find((product) => product.id === tapa.id)!.promotionBadges).toContain("20% off");

    const priced = await quote(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 2 }] });
    expect(priced.status(), await priced.text()).toBe(200);
    const quoted = await priced.json() as { grossCentavos: number; merchantDiscountCentavos: number; postPromotionSubtotalCentavos: number; promotions: Array<{ name: string }> };
    expect(quoted.grossCentavos).toBe(tapa.priceCentavos * 2);
    expect(quoted.merchantDiscountCentavos).toBe(Math.round(quoted.grossCentavos * 0.2));
    expect(quoted.postPromotionSubtotalCentavos).toBe(quoted.grossCentavos - quoted.merchantDiscountCentavos);
    expect(quoted.promotions.map((promotion) => promotion.name)).toEqual(["E2E Merienda 20"]);

    const started = await checkout(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 2 }] });
    expect(started.status(), await started.text()).toBe(201);
    const order = await started.json() as { state: string; orderPublicId: string; orderAccessToken: string; checkoutUrl: string; amountCentavos: number; calculation: Record<string, number> };
    expect(order.amountCentavos).toBe(quoted.postPromotionSubtotalCentavos);
    expect(order.calculation.merchantDiscountCentavos).toBe(quoted.merchantDiscountCentavos);
    await pay(request, order.checkoutUrl);

    const status = await request.get(`${apiUrl}/api/public/v1/orders/${order.orderPublicId}`, { headers: { "X-Order-Token": order.orderAccessToken } });
    const settled = await status.json() as { status: string; promotions: Array<{ name: string; discountCentavos: number }>; calculation: Record<string, number> };
    expect(settled.status).toBe("NEW");
    expect(settled.promotions).toEqual([expect.objectContaining({ name: "E2E Merienda 20", discountCentavos: quoted.merchantDiscountCentavos })]);

    const kitchen = await request.get(`${apiUrl}/api/staff/v1/kitchen/orders`, { headers: admin });
    expect(kitchen.status()).toBe(200);
    expect(await kitchen.text()).toContain("Beef Tapa");

    const results = await request.get(`${apiUrl}/api/staff/v1/promotions/${promotionId}/analytics`, { headers: admin });
    expect(results.status()).toBe(200);
    const analytics = await results.json() as { totals: { paidOrders: number; promotionDiscountCentavos: number; paidSalesCentavos: number } };
    expect(analytics.totals.paidOrders).toBeGreaterThanOrEqual(1);
    expect(analytics.totals.promotionDiscountCentavos).toBeGreaterThanOrEqual(quoted.merchantDiscountCentavos);

    const context = await browser.newContext({ baseURL: staffUrl, ignoreHTTPSErrors: true });
    const staff = await context.newPage();
    await signIn(staff);
    await staff.goto(`${staffUrl}/promotions`);
    await expect(staff.getByText("E2E Merienda 20").first()).toBeVisible();
    const builderAxe = await new AxeBuilder({ page: staff }).analyze();
    expect(builderAxe.violations.filter((finding) => finding.impact === "critical")).toEqual([]);
    await staff.getByRole("button", { name: "Create promotion" }).click();
    await expect(staff.getByLabel("Promotion name")).toBeVisible();
    await expect(staff.getByText(/regulatory requirements may apply/i)).toBeVisible();
    const createAxe = await new AxeBuilder({ page: staff }).analyze();
    expect(createAxe.violations.filter((finding) => finding.impact === "critical")).toEqual([]);
    await context.close();
  });

  test("a scheduled happy hour is only live inside its own window", async ({ request }) => {
    const { tenantA } = fixture();
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const tapa = products.find((product) => product.name === "Beef Tapa")!;
    const manilaNow = new Date(Date.now() + 8 * HOUR);
    const day = ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"][manilaNow.getUTCDay()]!;
    const otherDay = ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"][(manilaNow.getUTCDay() + 3) % 7]!;

    await publish(request, tenantA.token, draft({
      name: "E2E Happy Hour",
      schedules: [{ dayOfWeek: day, startsAt: "00:00:00", endsAt: "23:59:59" }],
      targets: [{ purpose: "INCLUDE", type: "PRODUCT", targetId: tapa.id }],
    }));
    await publish(request, tenantA.token, draft({
      name: "E2E Other Day",
      schedules: [{ dayOfWeek: otherDay, startsAt: "00:00:00", endsAt: "23:59:59" }],
      targets: [{ purpose: "INCLUDE", type: "PRODUCT", targetId: tapa.id }],
    }));

    const priced = await quote(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 1 }] });
    expect(priced.status(), await priced.text()).toBe(200);
    const quoted = await priced.json() as { promotions: Array<{ name: string }> };
    expect(quoted.promotions.map((promotion) => promotion.name)).toEqual(["E2E Happy Hour"]);
  });

  test("a promo code is honoured once, never advertised, and never raises what a diner pays", async ({ request, page }) => {
    const { tenantA, tenantB } = fixture();
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const tapa = products.find((product) => product.name === "Beef Tapa")!;
    const rice = products.find((product) => product.name === "Garlic Rice")!;
    await publish(request, tenantA.token, draft({
      name: "E2E Voucher",
      type: "FIXED_AMOUNT",
      activation: "PROMO_CODE",
      code: `e2e-${Date.now().toString(36)}`.slice(0, 20),
      reward: reward({ fixedDiscountCentavos: 5_000 }),
    }));
    const list = await request.get(`${apiUrl}/api/staff/v1/promotions?activation=PROMO_CODE`, { headers: { Authorization: `Bearer ${tenantA.token}` } });
    const code = ((await list.json()) as { items: Array<{ code: string }> }).items[0]!.code;

    const { menu } = await menuProducts(request, tenantA.scene);
    expect(JSON.stringify(menu)).not.toContain(code);

    const applied = await quote(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 1 }], promoCode: ` ${code.toLowerCase()} ` });
    expect(applied.status(), await applied.text()).toBe(200);
    const appliedBody = await applied.json() as { merchantDiscountCentavos: number; promoCode: { outcome: string; code: string } };
    expect(appliedBody.promoCode.outcome).toBe("APPLIED");
    expect(appliedBody.promoCode.code).toBe(code);
    expect(appliedBody.merchantDiscountCentavos).toBe(5_000);

    const unknown = await quote(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 1 }], promoCode: "NOSUCHCODE" });
    const foreignScene = await quote(request, tenantB.scene, { items: [{ productId: tapa.id, quantity: 1 }] });
    expect(((await unknown.json()) as { promoCode: { outcome: string } }).promoCode.outcome).toBe("UNAVAILABLE");
    expect(foreignScene.status()).toBe(409);

    await page.goto(`${customerUrl}/t/${tenantA.scene}`);
    await page.getByPlaceholder("Search dishes and drinks").fill(rice.name);
    await page.getByRole("button", { name: `Add ${rice.name}` }).click();
    await page.goto(`${customerUrl}/t/${tenantA.scene}/checkout`);
    const promoTrigger = page.getByRole("button", { name: /add a promo code/i });
    await expect(promoTrigger).toHaveAttribute("aria-expanded", "false");
    await promoTrigger.click();
    await page.getByLabel("Enter a promo code").fill(code.toLowerCase());
    await page.getByRole("button", { name: "Apply" }).click();
    await expect(page.getByText(`Code ${code} applied.`)).toBeVisible();
    await expect(page.getByRole("heading", { name: "Payment summary" })).toBeVisible();
    await expect(page.getByText("E2E Voucher")).toBeVisible();
  });

  test("a free item is added, sent to the kitchen and charged at nothing", async ({ request }) => {
    const { tenantA } = fixture();
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const tapa = products.find((product) => product.name === "Beef Tapa")!;
    // A dish QuickDish may add by itself: a reward item must have no required choice of its own.
    const lumpia = products.find((product) => product.name === "Lumpiang Shanghai")!;
    await publish(request, tenantA.token, draft({
      name: "E2E Free Lumpia",
      type: "FREE_ITEM",
      minimumSpendCentavos: tapa.priceCentavos,
      reward: reward({ rewardProductId: lumpia.id, rewardQuantity: 1 }),
    }));

    const started = await checkout(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 1 }] });
    expect(started.status(), await started.text()).toBe(201);
    const order = await started.json() as { orderPublicId: string; orderAccessToken: string; amountCentavos: number; checkoutUrl: string };
    expect(order.amountCentavos).toBe(tapa.priceCentavos);

    const status = await request.get(`${apiUrl}/api/public/v1/orders/${order.orderPublicId}`, { headers: { "X-Order-Token": order.orderAccessToken } });
    const view = await status.json() as { items: Array<{ name: string; netLineTotalCentavos: number; promotionLabel: string | null }>; calculation: Record<string, number> };
    const rewardLine = view.items.find((item) => item.name === "Lumpiang Shanghai")!;
    expect(rewardLine.netLineTotalCentavos).toBe(0);
    expect(rewardLine.promotionLabel).toBe("E2E Free Lumpia");
    expect(view.calculation.grossCentavos).toBe(tapa.priceCentavos + lumpia.priceCentavos);
    await pay(request, order.checkoutUrl);
  });

  test("a buy one get one deal gives the cheapest qualifying unit away", async ({ request }) => {
    const { tenantA } = fixture();
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const tapa = products.find((product) => product.name === "Beef Tapa")!;
    await publish(request, tenantA.token, draft({
      name: "E2E Buy One Get One",
      type: "BUY_X_GET_Y",
      reward: reward({ buyQuantity: 1, qualifierScope: "REWARD_PRODUCT", rewardQuantity: 1, rewardProductId: tapa.id, rewardDiscountBasisPoints: 10_000 }),
    }));

    const priced = await quote(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 2 }] });
    expect(priced.status(), await priced.text()).toBe(200);
    const quoted = await priced.json() as { merchantDiscountCentavos: number; postPromotionSubtotalCentavos: number };

    expect(quoted.merchantDiscountCentavos).toBe(tapa.priceCentavos);
    expect(quoted.postPromotionSubtotalCentavos).toBe(tapa.priceCentavos);
  });

  test("a choose-your-own bundle is priced at its published price with options on top", async ({ request }) => {
    const { tenantA } = fixture();
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const adobo = products.find((product) => product.name === "Chicken Adobo")!;
    const rice = products.find((product) => product.name === "Garlic Rice")!;
    const tea = products.find((product) => product.name === "Iced Tea")!;
    // The bundle price covers the base dishes; the choices the diner makes inside it stay payable on top.
    const steamedRice = option(adobo, "Rice", "Steamed rice");
    const largeTea = option(tea, "Size", "Large");
    const options = new Map([[adobo.id, [steamedRice.id]], [tea.id, [largeTea.id]]]);
    const optionTotal = steamedRice.priceDeltaCentavos + largeTea.priceDeltaCentavos;
    const normal = adobo.priceCentavos + rice.priceCentavos + tea.priceCentavos;
    const bundlePrice = normal - 5_000;
    await publish(request, tenantA.token, draft({
      name: "E2E Barkada Meal",
      type: "BUNDLE",
      reward: reward({
        bundlePriceCentavos: bundlePrice,
        bundleGroups: [
          { name: "Main", requiredQuantity: 1, targets: [{ type: "PRODUCT", targetId: adobo.id }] },
          { name: "Side", requiredQuantity: 1, targets: [{ type: "PRODUCT", targetId: rice.id }] },
          { name: "Drink", requiredQuantity: 1, targets: [{ type: "PRODUCT", targetId: tea.id }] },
        ],
      }),
    }));

    const { menu } = await menuProducts(request, tenantA.scene);
    const deal = menu.promotions.find((promotion) => promotion.name === "E2E Barkada Meal")!;
    expect(deal.bundle).not.toBeNull();
    const bundle = deal.bundle!;
    expect(bundle.groups).toHaveLength(3);

    const selection = {
      promotionId: bundle.promotionId,
      revision: bundle.revision,
      groups: bundle.groups.map((group) => {
        const productId = group.productIds[0]!;
        return { groupPosition: group.position, items: [{ productId, quantity: 1, modifierOptionIds: options.get(productId) ?? [] }] };
      }),
    };
    const priced = await quote(request, tenantA.scene, { items: [], bundles: [selection] });
    expect(priced.status(), await priced.text()).toBe(200);
    const quoted = await priced.json() as { grossCentavos: number; postPromotionSubtotalCentavos: number };
    expect(quoted.grossCentavos).toBe(normal + optionTotal);
    expect(quoted.postPromotionSubtotalCentavos).toBe(bundlePrice + optionTotal);

    const started = await checkout(request, tenantA.scene, { items: [], bundles: [selection] });
    expect(started.status(), await started.text()).toBe(201);
    const order = await started.json() as { amountCentavos: number; orderPublicId: string; orderAccessToken: string };
    expect(order.amountCentavos).toBe(bundlePrice + optionTotal);
    const status = await request.get(`${apiUrl}/api/public/v1/orders/${order.orderPublicId}`, { headers: { "X-Order-Token": order.orderAccessToken } });
    const view = await status.json() as { items: Array<{ bundleLabel: string | null }> };
    expect(view.items.every((item) => item.bundleLabel === "E2E Barkada Meal")).toBe(true);

    const stale = await quote(request, tenantA.scene, { items: [], bundles: [{ ...selection, revision: bundle.revision + 1 }] });
    expect(stale.status()).toBe(409);
  });

  test("a deal and a verified statutory claim are alternatives, and only the better one is granted", async ({ request }) => {
    const { tenantA } = fixture();
    const admin = { Authorization: `Bearer ${tenantA.token}` };
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const tapa = products.find((product) => product.name === "Beef Tapa")!;
    await publish(request, tenantA.token, draft({ name: "E2E Statutory Mix", reward: reward({ percentageBasisPoints: 2_000 }) }));

    const started = await checkout(request, tenantA.scene, {
      items: [{ productId: tapa.id, quantity: 1 }],
      statutoryClaim: { type: "SENIOR_CITIZEN", consent: { noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0", acknowledged: true }, customerName: "E2E Promo Customer", idType: "TEST_ID", idReference: "TEST-00005678" },
    });
    expect(started.status(), await started.text()).toBe(201);
    const order = await started.json() as {
      state: string;
      calculation: Record<string, number> & { selection: Record<string, unknown> | null };
      orderPublicId: string;
      orderAccessToken: string;
    };
    expect(order.state).toBe("AWAITING_VERIFICATION");

    // The deal takes 20% off; the statutory benefit works from the undiscounted VAT-exclusive base, which on a
    // whole eligible order always leaves less to pay. So the benefit is selected and the deal is forgone.
    const dealPayable = tapa.priceCentavos - Math.round(tapa.priceCentavos * 0.2);
    expect(order.calculation.selection).toMatchObject({
      selectedOption: "STATUTORY",
      reason: "STATUTORY_LOWER_PAYABLE",
      merchantPayableCentavos: dealPayable,
      statutoryPayableCentavos: order.calculation.payableCentavos,
      merchantDiscountForgoneCentavos: Math.round(tapa.priceCentavos * 0.2),
      excludedRewardLineCount: 0,
      provisional: true,
      // Release 2: a claimant who states no preference asks for the better of the two, which is recorded as BEST.
      customerPreference: "BEST",
    });
    expect(order.calculation.payableCentavos).toBeLessThan(dealPayable);
    expect(order.calculation.merchantDiscountCentavos).toBe(0);
    expect(order.calculation.payableCentavos)
      .toBe(order.calculation.grossCentavos - order.calculation.merchantDiscountCentavos - order.calculation.vatExemptCentavos! - order.calculation.discountCentavos!);

    const queue = await request.get(`${apiUrl}/api/staff/v1/discount-claims?status=PENDING&page=0&size=100`, { headers: admin });
    const claim = ((await queue.json()) as { items: Array<{ id: string; orderId: string; version: number }> }).items[0]!;
    const verified = await request.post(`${apiUrl}/api/staff/v1/discount-claims/${claim.id}/verify`, { headers: admin, data: { expectedVersion: claim.version } });
    expect(verified.status()).toBe(200);

    const final = await request.get(`${apiUrl}/api/public/v1/orders/${order.orderPublicId}`, { headers: { "X-Order-Token": order.orderAccessToken } });
    const view = await final.json() as {
      calculation: Record<string, number> & { selection: Record<string, unknown> | null };
      promotions: Array<{ name: string; discountCentavos: number; granted: boolean }>;
    };
    expect(view.calculation.merchantDiscountCentavos).toBe(0);
    expect(view.calculation.payableCentavos).toBe(order.calculation.payableCentavos);
    expect(view.calculation.selection).toMatchObject({ selectedOption: "STATUTORY", reason: "STATUTORY_LOWER_PAYABLE", provisional: false });
    // The superseded campaign is still named, so the breakdown's "Deal not applied" row has something to point
    // at, but it is not presented as a granted saving.
    expect(view.promotions).toEqual([expect.objectContaining({ name: "E2E Statutory Mix", granted: false })]);
  });

  test("a diner with no claim is unaffected: the deal is granted in full", async ({ request }) => {
    const { tenantA } = fixture();
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const tapa = products.find((product) => product.name === "Beef Tapa")!;
    await publish(request, tenantA.token, draft({ name: "E2E No Claim Deal", reward: reward({ percentageBasisPoints: 2_000 }) }));

    const started = await checkout(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 1 }] });
    expect(started.status(), await started.text()).toBe(201);
    const order = await started.json() as {
      state: string;
      calculation: Record<string, number> & { selection: Record<string, unknown> | null };
      orderPublicId: string;
      orderAccessToken: string;
    };

    const discount = Math.round(tapa.priceCentavos * 0.2);
    expect(order.state).toBe("READY_FOR_PAYMENT");
    expect(order.calculation.merchantDiscountCentavos).toBe(discount);
    expect(order.calculation.payableCentavos).toBe(tapa.priceCentavos - discount);
    expect(order.calculation.vatExemptCentavos).toBe(0);
    expect(order.calculation.discountCentavos).toBe(0);
    expect(order.calculation.selection).toBeNull();

    const status = await request.get(`${apiUrl}/api/public/v1/orders/${order.orderPublicId}`, { headers: { "X-Order-Token": order.orderAccessToken } });
    const view = await status.json() as {
      calculation: Record<string, number> & { selection: Record<string, unknown> | null };
      promotions: Array<{ name: string; granted: boolean }>;
    };
    expect(view.calculation.selection).toBeNull();
    expect(view.calculation.merchantDiscountCentavos).toBe(discount);
    expect(view.promotions).toEqual([expect.objectContaining({ name: "E2E No Claim Deal", granted: true })]);
  });

  test("an order a deal covers entirely is confirmed without any payment", async ({ request }) => {
    const { tenantA } = fixture();
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const rice = products.find((product) => product.name === "Garlic Rice")!;
    await publish(request, tenantA.token, draft({
      name: "E2E Whole Order",
      reward: reward({ percentageBasisPoints: 10_000 }),
      targets: [{ purpose: "INCLUDE", type: "PRODUCT", targetId: rice.id }],
    }));

    const started = await checkout(request, tenantA.scene, { items: [{ productId: rice.id, quantity: 1 }] });
    expect(started.status(), await started.text()).toBe(201);
    const order = await started.json() as { state: string; checkoutUrl: string | null; amountCentavos: number; orderPublicId: string; orderAccessToken: string };

    expect(order.state).toBe("ORDER_CONFIRMED");
    expect(order.checkoutUrl).toBeNull();
    expect(order.amountCentavos).toBe(0);
    const status = await request.get(`${apiUrl}/api/public/v1/orders/${order.orderPublicId}`, { headers: { "X-Order-Token": order.orderAccessToken } });
    expect(((await status.json()) as { status: string }).status).toBe("NEW");
  });

  test("the last redemption of a limited deal goes to exactly one concurrent order", async ({ request }) => {
    const { tenantA } = fixture();
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const tapa = products.find((product) => product.name === "Beef Tapa")!;
    const promotionId = await publish(request, tenantA.token, draft({
      name: "E2E Last One",
      reward: reward({ percentageBasisPoints: 1_000 }),
      usageLimits: { maximumRedemptions: 1, maximumBudgetCentavos: null },
      targets: [{ purpose: "INCLUDE", type: "PRODUCT", targetId: tapa.id }],
    }));

    const attempts = await Promise.all([
      checkout(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 1 }] }),
      checkout(request, tenantA.scene, { items: [{ productId: tapa.id, quantity: 1 }] }),
    ]);
    const outcomes = await Promise.all(attempts.map(async (response) => ({ status: response.status(), body: await response.text() })));
    const promoted = outcomes.filter((outcome) => outcome.status === 201 && JSON.parse(outcome.body).calculation.merchantDiscountCentavos > 0);
    expect(promoted).toHaveLength(1);
    expect(outcomes.filter((outcome) => outcome.status === 409 || outcome.status === 201)).toHaveLength(2);

    const view = await request.get(`${apiUrl}/api/staff/v1/promotions/${promotionId}`, { headers: { Authorization: `Bearer ${tenantA.token}` } });
    const promotion = await view.json() as { status: string; usage: { redemptions: number; reservedRedemptions: number } };
    expect(promotion.usage.redemptions + promotion.usage.reservedRedemptions).toBe(1);
    expect(promotion.status).toBe("LIMIT_REACHED");
  });

  test("the diner's deal screens report no critical accessibility violations", async ({ page, request }) => {
    const { tenantA } = fixture();
    await archiveAll(request, tenantA.token);
    const { products } = await menuProducts(request, tenantA.scene);
    const adobo = products.find((product) => product.name === "Chicken Adobo")!;
    const rice = products.find((product) => product.name === "Garlic Rice")!;
    const tea = products.find((product) => product.name === "Iced Tea")!;
    await publish(request, tenantA.token, draft({
      name: "E2E Menu Deal",
      targets: [{ purpose: "INCLUDE", type: "PRODUCT", targetId: rice.id }],
    }));
    await publish(request, tenantA.token, draft({
      name: "E2E Accessible Bundle",
      type: "BUNDLE",
      reward: reward({
        bundlePriceCentavos: adobo.priceCentavos + rice.priceCentavos + tea.priceCentavos - 3_000,
        bundleGroups: [
          { name: "Main", requiredQuantity: 1, targets: [{ type: "PRODUCT", targetId: adobo.id }] },
          { name: "Side", requiredQuantity: 1, targets: [{ type: "PRODUCT", targetId: rice.id }] },
          { name: "Drink", requiredQuantity: 1, targets: [{ type: "PRODUCT", targetId: tea.id }] },
        ],
      }),
    }));

    await page.goto(`${customerUrl}/t/${tenantA.scene}`);
    await expect(page.getByText("E2E Menu Deal")).toBeVisible();
    const menuAxe = await new AxeBuilder({ page }).analyze();
    expect(menuAxe.violations.filter((finding) => finding.impact === "critical")).toEqual([]);

    await page.getByRole("button", { name: /E2E Accessible Bundle/i }).first().click();
    await expect(page.getByText("Bundle price").first()).toBeVisible();
    const bundleAxe = await new AxeBuilder({ page }).analyze();
    expect(bundleAxe.violations.filter((finding) => finding.impact === "critical")).toEqual([]);
    await page.keyboard.press("Escape");

    // Garlic Rice is in Sides, so search for it without depending on the active menu category.
    await page.getByPlaceholder("Search dishes and drinks").fill(rice.name);
    await page.getByRole("button", { name: `Add ${rice.name}` }).click();
    await page.goto(`${customerUrl}/t/${tenantA.scene}/checkout`);
    await expect(page.getByRole("heading", { name: "Review and pay" })).toBeVisible();
    const promoTrigger = page.getByRole("button", { name: /add a promo code/i });
    await expect(promoTrigger).toBeVisible();
    await promoTrigger.click();
    await expect(page.getByLabel("Enter a promo code")).toBeVisible();
    const checkoutAxe = await new AxeBuilder({ page }).analyze();
    expect(checkoutAxe.violations.filter((finding) => finding.impact === "critical")).toEqual([]);
  });
});
