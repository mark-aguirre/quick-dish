import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { request, type APIRequestContext } from "@playwright/test";
import type { E2eFixture, TenantFixture } from "./fixtures";
import { MENU_CATEGORIES, MENU_PRODUCTS, type MenuProductFixture } from "./menu-fixtures";

const apiUrl = process.env.E2E_API_URL ?? "http://127.0.0.1:18080";
const operatorKey = process.env.QUICKDISH_OPERATOR_KEY ?? "e2e-operator-key-at-least-32-characters";
const imageDirectory = join(process.cwd(), "e2e", "assets", "menu");
/** Comfortably inside the API's fifteen-minute access-token lifetime, and longer than any single test. */
const TOKEN_REFRESH_INTERVAL_MS = 5 * 60_000;

interface CategoryView {
  id: string;
  name: string;
  position: number;
  available: boolean;
}

interface ProductView {
  id: string;
  name: string;
  imageId: string | null;
  chefRecommended: boolean;
  taxTreatment: "VATABLE" | "VAT_EXEMPT" | "ZERO_RATED";
  statutoryDiscountEligible: boolean;
}

export default async function globalSetup() {
  const api = await request.newContext({ baseURL: apiUrl });
  const runId = Date.now().toString(36);
  try {
    const tenantA = await provision(api, `e2e-a-${runId}`, "QuickDish E2E A", `admin-a-${runId}@quickdish.test`, "Table 12");
    const tenantB = await provision(api, `e2e-b-${runId}`, "QuickDish E2E B", `admin-b-${runId}@quickdish.test`, "Table 99");
    const state: E2eFixture = { tenantA, tenantB };
    writeState(state);
    keepTokensFresh(state);
  } finally {
    await api.dispose();
  }
}

/** The fixture file every spec reads. Written through a temporary name so a spec never reads half of it. */
function writeState(state: E2eFixture): void {
  const directory = join(process.cwd(), "e2e", ".state");
  const file = join(directory, "fixture.json");
  const pending = `${file}.pending`;
  mkdirSync(directory, { recursive: true });
  writeFileSync(pending, JSON.stringify(state), { mode: 0o600 });
  renameSync(pending, file);
}

/**
 * Re-mints both administrators' access tokens for as long as the run lasts. The API issues a token that lives
 * fifteen minutes, which is shorter than a whole run of this suite, so the token minted here would be refused
 * by the API before the last specs reach it, and every assertion on a status code would read 401 instead of
 * what it is about. The timer is unreferenced, so it never holds the runner open by itself, and a failure to
 * refresh is reported rather than swallowed: the next spec would fail on the stale token.
 */
function keepTokensFresh(state: E2eFixture): void {
  setInterval(() => {
    void refreshTokens(state).catch((error: unknown) => {
      console.error("[e2e] the fixture tokens could not be refreshed", error);
    });
  }, TOKEN_REFRESH_INTERVAL_MS).unref();
}

async function refreshTokens(state: E2eFixture): Promise<void> {
  const api = await request.newContext({ baseURL: apiUrl });
  try {
    for (const tenant of [state.tenantA, state.tenantB]) {
      const login = await api.post("/api/staff/v1/auth/login", {
        data: { restaurantSlug: tenant.slug, email: tenant.email, password: tenant.password },
      });
      if (!login.ok()) throw new Error(`Token refresh for ${tenant.slug} failed: ${login.status()}`);
      tenant.token = ((await login.json()) as { accessToken: string }).accessToken;
    }
    writeState(state);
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

  const categories = await seedCategories(api, headers, slug);
  const products = await seedProducts(api, headers, categories, slug);
  const categoryId = requiredId(categories, "Mains", "category", slug);
  const productId = requiredId(products, "Chicken Adobo", "product", slug);

  const tableList = await api.get("/api/staff/v1/tables?size=100", { headers });
  const tables = await tableList.json() as { items: Array<{ id: string; label: string; chairs: Array<{ id: string; label: string }> }> };
  let table = tables.items.find((item) => item.label === tableLabel);
  if (!table) {
    const response = await api.post("/api/staff/v1/tables", { headers, data: {
      label: tableLabel,
      chairLabels: ["Chair 01", "Chair 02", "Chair 03", "Chair 04"],
      tokenExpiresAt: null,
    } });
    if (response.status() !== 201) throw new Error(`Table ${slug} failed: ${response.status()}`);
    table = await response.json() as { id: string; label: string; chairs: Array<{ id: string; label: string }> };
  }
  const fixtureHeaders = { ...headers, "X-E2E-Secret": process.env.QUICKDISH_E2E_SERVER_SECRET ?? "e2e-server-secret-at-least-24-characters" };
  const chairs = [] as Array<{ id: string; label: string; scene: string }>;
  for (const chair of table.chairs) {
    const response = await api.get(`/api/test/v1/fixtures/tables/${table.id}/chairs/${chair.id}/scene`, { headers: fixtureHeaders });
    if (!response.ok()) throw new Error(`Could not read chair scene for ${slug}: ${response.status()}`);
    chairs.push({ ...chair, scene: ((await response.json()) as { scene: string }).scene });
  }
  if (chairs.length !== 4) throw new Error(`Expected four chairs for ${slug}, got ${chairs.length}`);
  const cashier = await seedColleague(api, headers, slug, `cashier-${slug}@quickdish.test`, "E2E Cashier", ["CASHIER"]);
  const manager = await seedColleague(api, headers, slug, `manager-${slug}@quickdish.test`, "E2E Manager", ["MANAGER"]);
  return { slug, email, password, cashier, manager, token: session.accessToken, restaurantId: restaurant.id,
    categoryId, productId, tableId: table.id, scene: chairs[0]!.scene, chairs };
}

/**
 * One colleague of the restaurant, invited and signed up the way a real one is: the administrator invites them,
 * the server mails a single-use link, and the link sets their password. There is no shortcut, because the only
 * way to give a member a usable credential is the credential flow itself.
 *
 * <p>It is additive. The administrator this fixture already seeds keeps their own email and password, so every
 * spec that signs in as them is untouched.
 */
async function seedColleague(
  api: APIRequestContext,
  headers: Record<string, string>,
  slug: string,
  email: string,
  displayName: string,
  roles: string[],
): Promise<{ email: string; password: string }> {
  const password = "E2e-Colleague-Only-123!";
  const invited = await api.post("/api/staff/v1/staff", { headers, data: { email, displayName, roles } });
  if (invited.status() !== 201) throw new Error(`Invite ${email} failed: ${invited.status()} ${await invited.text()}`);
  const token = await invitationToken(api, headers, email);
  const accepted = await api.post("/api/staff/v1/auth/invitation/accept", {
    data: { restaurantSlug: slug, token, password },
  });
  if (!accepted.ok()) throw new Error(`Accept ${email} failed: ${accepted.status()} ${await accepted.text()}`);
  return { email, password };
}

/** The token in the invitation mail. It is delivered after the commit, so this polls for it. */
async function invitationToken(
  api: APIRequestContext,
  headers: Record<string, string>,
  email: string,
): Promise<string> {
  const mailHeaders = {
    ...headers,
    "X-E2E-Secret": process.env.QUICKDISH_E2E_SERVER_SECRET ?? "e2e-server-secret-at-least-24-characters",
  };
  const deadline = Date.now() + 20_000;
  while (Date.now() < deadline) {
    const response = await api.get("/api/test/v1/mail", { params: { to: email }, headers: mailHeaders });
    if (response.ok()) {
      const messages = await response.json() as Array<{ kind: string; link: string | null }>;
      const invite = messages.find((message) => message.kind === "STAFF_INVITE" && message.link);
      if (invite) {
        const token = new URL(invite.link!).searchParams.get("token");
        if (token) return token;
      }
    }
    await new Promise((resolve) => setTimeout(resolve, 500));
  }
  throw new Error(`No invitation mail arrived for ${email}`);
}

async function seedCategories(api: APIRequestContext, headers: Record<string, string>, slug: string): Promise<Map<string, string>> {
  const response = await api.get("/api/staff/v1/categories?size=100", { headers });
  if (!response.ok()) throw new Error(`Category list ${slug} failed: ${response.status()}`);
  const existing = await response.json() as { items: CategoryView[] };
  const ids = new Map<string, string>();

  for (const fixture of MENU_CATEGORIES) {
    const current = existing.items.find((item) => item.name === fixture.name);
    const payload = { name: fixture.name, position: fixture.position, available: true };
    const saved = current
      ? await api.put(`/api/staff/v1/categories/${current.id}`, { headers, data: payload })
      : await api.post("/api/staff/v1/categories", { headers, data: payload });
    const expectedStatus = current ? 200 : 201;
    if (saved.status() !== expectedStatus) throw new Error(`Category ${fixture.name} for ${slug} failed: ${saved.status()}`);
    ids.set(fixture.name, ((await saved.json()) as CategoryView).id);
  }
  return ids;
}

async function seedProducts(
  api: APIRequestContext,
  headers: Record<string, string>,
  categoryIds: ReadonlyMap<string, string>,
  slug: string,
): Promise<Map<string, string>> {
  const response = await api.get("/api/staff/v1/products?size=100", { headers });
  if (!response.ok()) throw new Error(`Product list ${slug} failed: ${response.status()}`);
  const existing = await response.json() as { items: ProductView[] };
  const ids = new Map<string, string>();

  for (const fixture of MENU_PRODUCTS) {
    const current = existing.items.find((item) => item.name === fixture.name);
    const imageId = current?.imageId ?? await uploadImage(api, headers, fixture, slug);
    const categoryId = requiredId(categoryIds, fixture.category, "category", slug);
    const payload = {
      categoryId,
      name: fixture.name,
      description: fixture.description,
      priceCentavos: fixture.priceCentavos,
      position: fixture.position,
      available: true,
      chefRecommended: current?.chefRecommended ?? false,
      taxTreatment: current?.taxTreatment ?? "VATABLE",
      statutoryDiscountEligible: current?.statutoryDiscountEligible ?? true,
      imageId,
      modifierGroups: fixture.modifierGroups,
    };
    const saved = current
      ? await api.put(`/api/staff/v1/products/${current.id}`, { headers, data: payload })
      : await api.post("/api/staff/v1/products", { headers, data: payload });
    const expectedStatus = current ? 200 : 201;
    if (saved.status() !== expectedStatus) throw new Error(`Product ${fixture.name} for ${slug} failed: ${saved.status()}`);
    ids.set(fixture.name, ((await saved.json()) as ProductView).id);
  }
  return ids;
}

async function uploadImage(
  api: APIRequestContext,
  headers: Record<string, string>,
  fixture: MenuProductFixture,
  slug: string,
): Promise<string> {
  const response = await api.post("/api/staff/v1/product-images", {
    headers,
    multipart: {
      file: {
        name: fixture.imageFile,
        mimeType: "image/png",
        buffer: readFileSync(join(imageDirectory, fixture.imageFile)),
      },
    },
  });
  if (response.status() !== 201) throw new Error(`Image ${fixture.name} for ${slug} failed: ${response.status()}`);
  return ((await response.json()) as { id: string }).id;
}

function requiredId(ids: ReadonlyMap<string, string>, name: string, kind: string, slug: string): string {
  const id = ids.get(name);
  if (!id) throw new Error(`Seeded ${kind} ${name} for ${slug} has no id`);
  return id;
}
