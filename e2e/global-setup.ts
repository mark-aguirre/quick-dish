import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { request, type APIRequestContext } from "@playwright/test";
import type { E2eFixture, TenantFixture } from "./fixtures";

const apiUrl = process.env.E2E_API_URL ?? "http://127.0.0.1:18080";
const operatorKey = process.env.QUICKDISH_OPERATOR_KEY ?? "e2e-operator-key-at-least-32-characters";

export default async function globalSetup() {
  const api = await request.newContext({ baseURL: apiUrl });
  const runId = Date.now().toString(36);
  try {
    const tenantA = await provision(api, `e2e-a-${runId}`, "QuickDish E2E A", `admin-a-${runId}@quickdish.test`, "Table 12");
    const tenantB = await provision(api, `e2e-b-${runId}`, "QuickDish E2E B", `admin-b-${runId}@quickdish.test`, "Table 99");
    const state: E2eFixture = { tenantA, tenantB };
    mkdirSync(join(process.cwd(), "e2e", ".state"), { recursive: true });
    writeFileSync(join(process.cwd(), "e2e", ".state", "fixture.json"), JSON.stringify(state), { mode: 0o600 });
  } finally {
    await api.dispose();
  }
}

async function provision(api: APIRequestContext, slug: string, name: string, email: string, tableLabel: string): Promise<TenantFixture> {
  const password = "E2e-Password-Only-123!";
  const provision = await api.post("/api/internal/v1/restaurants", {
    headers: { "X-Operator-Key": operatorKey, "Idempotency-Key": `quickdish-${slug}-fixture-v1` },
    data: { slug, name, admin: { email, displayName: "E2E Admin", password } },
  });
  if (![200, 201].includes(provision.status())) throw new Error(`Provision ${slug} failed: ${provision.status()}`);
  const restaurant = await provision.json() as { id: string };
  const login = await api.post("/api/staff/v1/auth/login", { data: { restaurantSlug: slug, email, password } });
  if (!login.ok()) throw new Error(`Login ${slug} failed: ${login.status()}`);
  const session = await login.json() as { accessToken: string };
  const headers = { Authorization: `Bearer ${session.accessToken}` };
  const categoryList = await api.get("/api/staff/v1/categories?size=100", { headers });
  const categories = await categoryList.json() as { items: Array<{ id: string; name: string }> };
  let category = categories.items.find((item) => item.name === "Mains");
  if (!category) {
    const response = await api.post("/api/staff/v1/categories", {
      headers, data: { name: "Mains", position: 1, available: true },
    });
    if (response.status() !== 201) throw new Error(`Category ${slug} failed: ${response.status()}`);
    category = await response.json() as { id: string; name: string };
  }
  const productList = await api.get("/api/staff/v1/products?size=100", { headers });
  const products = await productList.json() as { items: Array<{ id: string; name: string }> };
  let product = products.items.find((item) => item.name === "Chicken Adobo");
  if (!product) {
    const response = await api.post("/api/staff/v1/products", {
      headers,
      data: {
        categoryId: category.id, name: "Chicken Adobo", description: "Classic Filipino adobo", priceCentavos: 25000,
        position: 1, available: true, imageId: null,
        modifierGroups: [{ name: "Rice", minSelections: 1, maxSelections: 1, position: 1,
          options: [{ name: "Steamed rice", priceDeltaCentavos: 5000, position: 1, available: true }] }],
      },
    });
    if (response.status() !== 201) throw new Error(`Product ${slug} failed: ${response.status()}`);
    product = await response.json() as { id: string; name: string };
  }
  const tableList = await api.get("/api/staff/v1/tables?size=100", { headers });
  const tables = await tableList.json() as { items: Array<{ id: string; label: string }> };
  let table = tables.items.find((item) => item.label === tableLabel);
  if (!table) {
    const response = await api.post("/api/staff/v1/tables", { headers, data: { label: tableLabel, tokenExpiresAt: null } });
    if (response.status() !== 201) throw new Error(`Table ${slug} failed: ${response.status()}`);
    table = await response.json() as { id: string; label: string };
  }
  const sceneResponse = await api.get(`/api/test/v1/fixtures/tables/${table.id}/scene`, {
    headers: { ...headers, "X-E2E-Secret": process.env.QUICKDISH_E2E_SERVER_SECRET ?? "e2e-server-secret-at-least-24-characters" },
  });
  if (!sceneResponse.ok()) throw new Error(`Could not read scene for ${slug}: ${sceneResponse.status()}`);
  const scene = await sceneResponse.json() as { scene: string };
  return { slug, email, password, token: session.accessToken, restaurantId: restaurant.id,
    categoryId: category.id, productId: product.id, tableId: table.id, scene: scene.scene };
}
