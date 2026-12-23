// Replaces the vector placeholder photos on the local e2e fixture restaurant (tenantA)
// with the real photos in scripts/demo-assets/menu (credits: SOURCES.md there).
//
//   node scripts/marketing/use-real-menu-photos.mjs
//
// Matches products by name to the file names (Chicken Adobo -> chicken-adobo.png).
// Local e2e stack only. The Playwright global setup keeps an existing product image,
// so the replacement survives later e2e runs.
import { request } from "@playwright/test";
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";

const apiUrl = process.env.E2E_API_URL ?? "http://127.0.0.1:18080";
const photos = join(process.cwd(), "scripts", "demo-assets", "menu");
const tenant = JSON.parse(readFileSync(join(process.cwd(), "e2e", ".state", "fixture.json"), "utf8")).tenantA;

const api = await request.newContext({ baseURL: apiUrl });
const login = await api.post("/api/staff/v1/auth/login", {
  data: { restaurantSlug: tenant.slug, email: tenant.email, password: tenant.password },
});
if (!login.ok()) throw new Error(`Login failed: ${login.status()}`);
const headers = { Authorization: `Bearer ${(await login.json()).accessToken}` };

const list = await api.get("/api/staff/v1/products?size=100", { headers });
const { items } = await list.json();
let changed = 0;
for (const product of items) {
  const file = join(photos, `${product.name.toLowerCase().replace(/[^a-z0-9]+/g, "-")}.png`);
  if (!existsSync(file)) {
    console.log(`skip   ${product.name} (no ${file})`);
    continue;
  }
  const upload = await api.post("/api/staff/v1/product-images", {
    headers,
    multipart: { file: { name: file.split(/[\\/]/).pop(), mimeType: "image/png", buffer: readFileSync(file) } },
  });
  if (upload.status() !== 201) throw new Error(`Upload ${product.name} failed: ${upload.status()}`);
  const { id: imageId } = await upload.json();
  const { id, categoryId, name, description, priceCentavos, position, available, chefRecommended,
    taxTreatment, statutoryDiscountEligible, modifierGroups } = product;
  const saved = await api.put(`/api/staff/v1/products/${id}`, {
    headers,
    data: { categoryId, name, description, priceCentavos, position, available, chefRecommended,
      taxTreatment, statutoryDiscountEligible, imageId,
      modifierGroups: modifierGroups.map((g) => ({
        name: g.name, minSelections: g.minSelections, maxSelections: g.maxSelections, position: g.position,
        options: g.options.map((o) => ({
          name: o.name, priceDeltaCentavos: o.priceDeltaCentavos, position: o.position, available: o.available,
        })),
      })) },
  });
  if (saved.status() !== 200) throw new Error(`Update ${product.name} failed: ${saved.status()} ${await saved.text()}`);
  changed += 1;
  console.log(`photo  ${product.name}`);
}
console.log(`Updated ${changed} of ${items.length} products.`);
await api.dispose();
