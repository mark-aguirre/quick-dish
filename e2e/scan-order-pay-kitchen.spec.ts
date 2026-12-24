import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import { apiUrl, customerUrl, e2eSecret, fixture, secretCanaries, signedIn, staffUrl } from "./fixtures";

async function addAndPay(page: import("@playwright/test").Page) {
  const { tenantA } = fixture();
  await page.goto(`${customerUrl}/t/${tenantA.scene}`);
  await expect(page.getByText("Table 12 · Chair 01", { exact: false }).first()).toBeVisible();
  const accessibility = await new AxeBuilder({ page }).analyze();
  expect(accessibility.violations.filter((item) => item.impact === "critical")).toEqual([]);
  // Chicken Adobo belongs to Mains; which dishes lead Most ordered depends on what diners ordered before.
  await page.getByRole("button", { name: /^Mains/ }).click();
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
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(tenantA.password);
  await expect(page.getByLabel("Restaurant code")).toHaveValue(tenantA.slug);
  await expect(page.getByLabel("Email")).toHaveValue(tenantA.email);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

test("the seeded demo menu has four categories, eight products and local images", async ({ request }) => {
  const { tenantA } = fixture();
  const response = await request.get(`${apiUrl}/api/public/v1/tables/${tenantA.scene}/menu`);
  expect(response.status()).toBe(200);
  const menu = await response.json() as {
    table: { label: string };
    chair: { label: string };
    categories: Array<{ name: string; products: Array<{ name: string; imageUrl: string | null }> }>;
  };

  expect(menu.table.label).toBe("Table 12");
  expect(menu.chair.label).toBe("Chair 01");
  expect(menu.categories.map((category) => category.name)).toEqual(["Mains", "Noodles", "Sides", "Drinks"]);
  const products = menu.categories.flatMap((category) => category.products);
  expect(products.map((product) => product.name)).toEqual([
    "Chicken Adobo", "Beef Tapa", "Pork Sisig", "Pancit Canton",
    "Lumpiang Shanghai", "Garlic Rice", "Calamansi Juice", "Iced Tea",
  ]);

  for (const product of products) {
    expect(product.imageUrl, `${product.name} image URL`).toMatch(/^\/api\/public\/v1\/tables\/[^/]+\/product-images\/[0-9a-f-]+$/);
    const image = await request.get(`${apiUrl}${product.imageUrl}`);
    expect(image.status(), `${product.name} image status`).toBe(200);
    expect(image.headers()["content-type"], `${product.name} image type`).toBe("image/png");
    expect((await image.body()).byteLength, `${product.name} image bytes`).toBeGreaterThan(100);
  }
});

test("chair QR identities resolve independently and retain order provenance", async ({ request, browserName }) => {
  test.skip(browserName === "webkit", "Stateful API identity checks run once; WebKit UI coverage runs in the remaining scenarios.");
  const { tenantA } = fixture();
  expect(new Set(tenantA.chairs.map((chair) => chair.scene)).size).toBe(4);
  const headers = { Authorization: `Bearer ${tenantA.token}` };
  const fixtureHeaders = { ...headers, "X-E2E-Secret": e2eSecret };

  for (const chair of tenantA.chairs) {
    const response = await request.get(`${apiUrl}/api/public/v1/tables/${chair.scene}/menu`);
    expect(response.status()).toBe(200);
    const context = await response.json() as { table: { label: string }; chair: { label: string } };
    expect(context).toMatchObject({ table: { label: "Table 12" }, chair: { label: chair.label } });
  }

  const menuResponse = await request.get(`${apiUrl}/api/public/v1/tables/${tenantA.chairs[0]!.scene}/menu`);
  const menu = await menuResponse.json() as { categories: Array<{ products: Array<{ id: string; name: string; modifierGroups: Array<{ options: Array<{ id: string; name: string }> }> }> }> };
  const adobo = menu.categories.flatMap((category) => category.products).find((product) => product.name === "Chicken Adobo")!;
  const rice = adobo.modifierGroups.flatMap((group) => group.options).find((option) => option.name === "Steamed rice")!;
  async function start(scene: string) {
    const response = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
      data: { clientRequestId: crypto.randomUUID(), items: [{ productId: adobo.id, quantity: 1, modifierOptionIds: [rice.id] }] },
    });
    expect(response.status()).toBe(201);
    return (await response.json() as { orderPublicId: string }).orderPublicId;
  }
  const orderIds = [
    await start(tenantA.chairs[0]!.scene),
    await start(tenantA.chairs[0]!.scene),
    await start(tenantA.chairs[3]!.scene),
  ];
  expect(new Set(orderIds).size).toBe(3);

  const blocked = await request.post(`${apiUrl}/api/staff/v1/tables/${tenantA.tableId}/chairs/archive`, {
    headers,
    data: { chairIds: [tenantA.chairs[0]!.id] },
  });
  expect(blocked.status()).toBe(409);

  const chairTwo = tenantA.chairs[1]!;
  const regenerated = await request.post(`${apiUrl}/api/staff/v1/tables/${tenantA.tableId}/chairs/${chairTwo.id}/regenerate-token`, { headers, data: {} });
  expect(regenerated.status()).toBe(200);
  expect((await request.get(`${apiUrl}/api/public/v1/tables/${chairTwo.scene}/menu`)).status()).toBe(404);
  const newSceneResponse = await request.get(`${apiUrl}/api/test/v1/fixtures/tables/${tenantA.tableId}/chairs/${chairTwo.id}/scene`, { headers: fixtureHeaders });
  const newScene = (await newSceneResponse.json() as { scene: string }).scene;
  expect(newScene).not.toBe(chairTwo.scene);
  expect((await request.get(`${apiUrl}/api/public/v1/tables/${newScene}/menu`)).status()).toBe(200);
  expect((await request.get(`${apiUrl}/api/public/v1/tables/${tenantA.chairs[0]!.scene}/menu`)).status()).toBe(200);

  const chairThree = tenantA.chairs[2]!;
  const disabled = await request.patch(`${apiUrl}/api/staff/v1/tables/${tenantA.tableId}/chairs/${chairThree.id}`, { headers, data: { orderingEnabled: false } });
  expect(disabled.status()).toBe(200);
  const unavailable = await request.get(`${apiUrl}/api/public/v1/tables/${chairThree.scene}/menu`);
  expect(unavailable.status()).toBe(423);
  expect(await unavailable.json()).toMatchObject({ tableLabel: "Table 12", chairLabel: "Chair 03" });
  expect((await request.get(`${apiUrl}/api/public/v1/tables/${tenantA.chairs[3]!.scene}/menu`)).status()).toBe(200);
  await request.patch(`${apiUrl}/api/staff/v1/tables/${tenantA.tableId}/chairs/${chairThree.id}`, { headers, data: { orderingEnabled: true } });

  await request.patch(`${apiUrl}/api/staff/v1/tables/${tenantA.tableId}`, { headers, data: { label: "Patio 12" } });
  await request.patch(`${apiUrl}/api/staff/v1/tables/${tenantA.tableId}/chairs/${chairThree.id}`, { headers, data: { label: "Window Seat" } });
  const renamed = await request.get(`${apiUrl}/api/public/v1/tables/${chairThree.scene}/menu`);
  expect(await renamed.json()).toMatchObject({ table: { label: "Patio 12" }, chair: { label: "Window Seat" } });
  await request.patch(`${apiUrl}/api/staff/v1/tables/${tenantA.tableId}/chairs/${chairThree.id}`, { headers, data: { label: "Chair 03" } });
  await request.patch(`${apiUrl}/api/staff/v1/tables/${tenantA.tableId}`, { headers, data: { label: "Table 12" } });
});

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
  const orderNumber = orderLabel?.replace(/^Order /, "");
  const ticket = staff.getByRole("article", { name: `Order #${orderNumber}` });
  await expect(ticket).toBeVisible();
  await expect(page.getByText("Order received").first()).toBeVisible();
  const startResponse = staff.waitForResponse((response) => {
    if (!response.url().includes("/api/kitchen/orders/") || !response.url().endsWith("/transitions")) return false;
    try {
      return (response.request().postDataJSON() as { targetStatus?: string }).targetStatus === "PREPARING";
    } catch {
      return false;
    }
  });
  await ticket.getByRole("button", { name: /Start order/ }).click();
  expect((await startResponse).ok()).toBe(true);
  await expect(ticket.getByRole("button", { name: /Complete order/ })).toBeVisible();
  await expect(ticket.getByRole("button", { name: /Start order/ })).toHaveCount(0);
  await page.reload();
  await expect(page.getByText("Being prepared").first()).toBeVisible();
  await expect(page.getByText("Order completed")).toHaveCount(0);
  const completionResponse = staff.waitForResponse((response) => {
    if (!response.url().includes("/api/kitchen/orders/") || !response.url().endsWith("/transitions")) return false;
    try {
      return (response.request().postDataJSON() as { targetStatus?: string }).targetStatus === "COMPLETED";
    } catch {
      return false;
    }
  });
  await ticket.getByRole("button", { name: /Complete order/ }).click();
  await expect(ticket).toHaveCount(0);
  expect((await completionResponse).ok()).toBe(true);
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

test("the orders page updates a paid order without reloading", async ({ page, browser }) => {
  await addAndPay(page);
  const staff = await browser.newPage({ baseURL: staffUrl, ignoreHTTPSErrors: true });
  await signIn(staff);
  await staff.goto(`${staffUrl}/orders`);

  const pendingRow = staff.getByRole("row").filter({ hasText: "Awaiting payment" }).first();
  await expect(pendingRow).toBeVisible();
  const orderNumber = (await pendingRow.getByRole("cell").first().textContent())?.trim();
  expect(orderNumber).toMatch(/^\d{8}-\d{4}$/);

  await page.getByRole("button", { name: "Complete payment" }).click();
  const updatedRow = staff.getByRole("row").filter({ hasText: orderNumber! });
  await expect(updatedRow).toContainText("New");
  await staff.close();
});
