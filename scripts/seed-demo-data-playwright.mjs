#!/usr/bin/env node
// @ts-check
/*
 * Seeds a QuickDish demo restaurant and a browsable catalog by driving the PUBLIC staff console
 * with Playwright. It signs up (or signs in) through the console's own BFF and then creates
 * categories, products (with images), tables (with chairs/QR) and two promotions by calling the
 * same `/api/catalog`, `/api/tables` and `/api/promotions` endpoints the browser UI uses — as
 * in-page `fetch` calls, so the session cookies, same-origin and CSRF checks are satisfied exactly
 * like the real app.
 *
 * Because it drives the public console, it needs NO operator key and NO server-side maintenance
 * proxy: point it straight at the live site.
 *
 * Every write is matched by name/label first, so re-running updates nothing and creates no
 * duplicates. The demo data is namespaced by the restaurant slug (default "demo") and the
 * tables/promotions carry a "Demo" prefix, so it is identifiable and removable later.
 *
 * Usage (local e2e, verified):
 *   node scripts/seed-demo-data-playwright.mjs
 *
 * Usage (production — drives the public console, no operator key needed):
 *   node scripts/seed-demo-data-playwright.mjs `
 *     --staff-url=https://quickdishhub.app --customer-url=https://order.quickdishhub.app `
 *     --slug=demo --email=demo-admin@quickdish.test
 *   (the runner must be on a host that can resolve the public domain)
 *
 * Options (flag or environment variable):
 *   --staff-url     E2E_STAFF_URL        default https://app.localtest.me:8443
 *   --customer-url  E2E_CUSTOMER_URL     default https://order.localtest.me:8443
 *   --slug          QUICKDISH_DEMO_SLUG  default demo
 *   --name          QUICKDISH_DEMO_NAME  default "QuickDish Demo"
 *   --email         QUICKDISH_DEMO_EMAIL default demo-admin@quickdish.test
 *   --display-name  QUICKDISH_DEMO_ADMIN_NAME default "QuickDish Demo Admin"
 *   --password      QUICKDISH_DEMO_ADMIN_PASSWORD default "Demo-Password-123!"
 *   --headed        run with a visible browser (default headless)
 *   --with-activity also seed orders, cash, kitchen transitions, one cancellation, one refund and an X-read
 *
 * NOTE on the "Explore demo" feature: this seeder cannot create the public read-only demo visitor. That account
 * is minted only by the operator-only PUT /api/internal/v1/restaurants/{id}/demo-visitor route, and this script
 * deliberately holds no operator key. Run scripts/seed-demo-data.ps1 with a visitor password once per
 * environment for that one step; everything else here works without it.
 *
 * NOTE on the variable names: QUICKDISH_DEMO_EMAIL and QUICKDISH_DEMO_ADMIN_PASSWORD above are the demo
 * ADMINISTRATOR's. The public visitor has its own pair, QUICKDISH_DEMO_VISITOR_EMAIL and
 * QUICKDISH_DEMO_VISITOR_PASSWORD, which are different secrets and are never used here.
 */

import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { createHash, randomUUID } from "node:crypto";

const require = createRequire(import.meta.url);
/** @type {{ chromium: import("playwright-core").BrowserType }} */
const { chromium } = require("@playwright/test");

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = join(here, "..");
// Real food photographs, one file per product; see scripts/demo-assets/menu/SOURCES.md for the licences.
// This seeder only creates products it cannot find, so it never replaces an image a product already has:
// run scripts/seed-demo-data.ps1 -ReplaceImages for that.
const imageDir = join(repoRoot, "scripts", "demo-assets", "menu");

function option(flag, envName, fallback) {
  const hit = process.argv.find((a) => a.startsWith(`--${flag}=`));
  if (hit) return hit.slice(flag.length + 3);
  const env = process.env[envName];
  return env !== undefined && env !== "" ? env : fallback;
}

const config = {
  staffUrl: option("staff-url", "E2E_STAFF_URL", "https://app.localtest.me:8443").replace(/\/+$/, ""),
  customerUrl: option("customer-url", "E2E_CUSTOMER_URL", "https://order.localtest.me:8443").replace(/\/+$/, ""),
  slug: option("slug", "QUICKDISH_DEMO_SLUG", "demo").trim().toLowerCase(),
  name: option("name", "QUICKDISH_DEMO_NAME", "QuickDish Demo"),
  email: option("email", "QUICKDISH_DEMO_EMAIL", "demo-admin@quickdish.test"),
  displayName: option("display-name", "QUICKDISH_DEMO_ADMIN_NAME", "QuickDish Demo Admin"),
  headed: process.argv.includes("--headed"),
  withActivity: process.argv.includes("--with-activity"),
};

// Only localhost may fall back to a well-known dev password. A real target must supply its own,
// so the demo admin on a live site never has a password that is published in this repo.
const isLocalTarget = /localtest\.me|localhost|127\.0\.0\.1/.test(config.staffUrl);
config.password = option("password", "QUICKDISH_DEMO_ADMIN_PASSWORD", isLocalTarget ? "Demo-Password-123!" : null);
if (!config.password) {
  console.error("ERROR: pass --password=... or set QUICKDISH_DEMO_ADMIN_PASSWORD (min 12 chars) for a non-local target.");
  process.exit(2);
}

const CATEGORIES = [
  { name: "Mains", position: 1 },
  { name: "Noodles", position: 2 },
  { name: "Sides", position: 3 },
  { name: "Drinks", position: 4 },
];

const sizeOptions = (largePriceCentavos) => [{
  name: "Size", minSelections: 1, maxSelections: 1, position: 1,
  options: [
    { name: "Regular", priceDeltaCentavos: 0, position: 1, available: true },
    { name: "Large", priceDeltaCentavos: largePriceCentavos, position: 2, available: true },
  ],
}];

const PRODUCTS = [
  { category: "Mains", name: "Chicken Adobo", description: "Classic chicken braised in soy sauce, vinegar and garlic.", priceCentavos: 25000, position: 1, imageFile: "chicken-adobo.png",
    modifierGroups: [{ name: "Rice", minSelections: 1, maxSelections: 1, position: 1, options: [{ name: "Steamed rice", priceDeltaCentavos: 5000, position: 1, available: true }] }] },
  { category: "Mains", name: "Beef Tapa", description: "Sweet-savory marinated beef served with garlic rice.", priceCentavos: 28000, position: 2, imageFile: "beef-tapa.png",
    modifierGroups: [{ name: "Egg", minSelections: 0, maxSelections: 1, position: 1, options: [{ name: "Fried egg", priceDeltaCentavos: 3500, position: 1, available: true }] }] },
  { category: "Mains", name: "Pork Sisig", description: "Sizzling chopped pork with calamansi, onions and chilies.", priceCentavos: 29500, position: 3, imageFile: "pork-sisig.png",
    modifierGroups: [{ name: "Heat", minSelections: 0, maxSelections: 1, position: 1, options: [
      { name: "Mild", priceDeltaCentavos: 0, position: 1, available: true },
      { name: "Spicy", priceDeltaCentavos: 0, position: 2, available: true },
      { name: "Extra spicy", priceDeltaCentavos: 0, position: 3, available: true },
    ] }] },
  { category: "Noodles", name: "Pancit Canton", description: "Stir-fried noodles with vegetables and savory sauce.", priceCentavos: 22000, position: 1, imageFile: "pancit-canton.png", modifierGroups: sizeOptions(7000) },
  { category: "Sides", name: "Lumpiang Shanghai", description: "Crisp pork spring rolls with sweet chili dip.", priceCentavos: 16000, position: 1, imageFile: "lumpiang-shanghai.png", modifierGroups: [] },
  { category: "Sides", name: "Garlic Rice", description: "Fragrant rice tossed with toasted garlic.", priceCentavos: 6000, position: 2, imageFile: "garlic-rice.png", modifierGroups: [] },
  { category: "Drinks", name: "Calamansi Juice", description: "A bright Philippine citrus cooler served over ice.", priceCentavos: 9000, position: 1, imageFile: "calamansi-juice.png", modifierGroups: sizeOptions(3000) },
  { category: "Drinks", name: "Iced Tea", description: "Chilled black tea with lemon.", priceCentavos: 8000, position: 2, imageFile: "iced-tea.png", modifierGroups: sizeOptions(3000) },
];

const TABLES = Array.from({ length: 6 }, (_, i) => ({
  label: `Demo Table ${String(i + 1).padStart(2, "0")}`,
  chairLabels: ["Chair 01", "Chair 02", "Chair 03", "Chair 04"],
}));

const PROMOTIONS = [
  { name: "Demo 10% Off", type: "PERCENTAGE", minimumSpendCentavos: 0, reward: { percentageBasisPoints: 1000 } },
  { name: "Demo PHP 50 Off", type: "FIXED_AMOUNT", minimumSpendCentavos: 50000, reward: { fixedDiscountCentavos: 5000 } },
];

/** Runs fetch inside the page so cookies, Origin and CSRF match the real console. */
async function api(page, method, path, body) {
  const result = await page.evaluate(async ({ method, path, body }) => {
    const init = { method, headers: { Accept: "application/json" } };
    if (body !== undefined) {
      init.headers["Content-Type"] = "application/json";
      init.body = JSON.stringify(body);
    }
    const res = await fetch(path, init);
    const text = await res.text();
    let json = null;
    if (text) { try { json = JSON.parse(text); } catch { json = { _raw: text.slice(0, 300) }; } }
    return { status: res.status, json };
  }, { method, path, body });
  return result;
}

async function uploadImage(page, path, base64, filename) {
  return await page.evaluate(async ({ path, base64, filename }) => {
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    const form = new FormData();
    form.append("file", new Blob([bytes], { type: "image/png" }), filename);
    const res = await fetch(path, { method: "POST", body: form, headers: { Accept: "application/json" } });
    const text = await res.text();
    return { status: res.status, json: text ? JSON.parse(text) : null };
  }, { path, base64, filename });
}

function die(message, detail) {
  console.error(`\nERROR: ${message}`);
  if (detail !== undefined) console.error(typeof detail === "string" ? detail : JSON.stringify(detail));
  process.exitCode = 1;
  throw new Error(message);
}

async function authenticate(page) {
  const signup = await api(page, "POST", "/api/auth/signup", {
    restaurantName: config.name,
    restaurantSlug: config.slug,
    displayName: config.displayName,
    email: config.email,
    password: config.password,
    idempotencyKey: randomUUID(),
  });
  if (signup.status === 204) {
    console.log(`  signed up new restaurant "${config.slug}"`);
    return;
  }
  if (signup.status === 409) {
    console.log(`  restaurant "${config.slug}" already exists; signing in`);
    const login = await api(page, "POST", "/api/auth/login", {
      restaurantSlug: config.slug, email: config.email, password: config.password,
    });
    if (login.status !== 204 && login.status !== 200) {
      die(`sign-in failed (${login.status}). Check the email/password for "${config.slug}".`, login.json);
    }
    return;
  }
  die(`signup failed with status ${signup.status}`, signup.json);
}

async function listItems(page, path) {
  const res = await api(page, "GET", path);
  if (res.status !== 200) die(`could not read ${path} (status ${res.status}). Session not established?`, res.json);
  return Array.isArray(res.json?.items) ? res.json.items : [];
}

async function seedCategories(page) {
  const existing = await listItems(page, "/api/catalog/categories?size=100");
  const ids = new Map();
  let created = 0;
  for (const cat of CATEGORIES) {
    const current = existing.find((i) => i.name === cat.name);
    if (current) { ids.set(cat.name, current.id); continue; }
    const res = await api(page, "POST", "/api/catalog/categories", { name: cat.name, position: cat.position, available: true });
    if (res.status !== 201) die(`create category "${cat.name}" failed (${res.status})`, res.json);
    ids.set(cat.name, res.json.id);
    created++;
  }
  console.log(`  categories: ${created} created, ${CATEGORIES.length - created} already present`);
  return ids;
}

async function seedProducts(page, categoryIds) {
  const existing = await listItems(page, "/api/catalog/products?size=100");
  let created = 0;
  let images = 0;
  for (const product of PRODUCTS) {
    if (existing.some((i) => i.name === product.name)) continue;
    const base64 = readFileSync(join(imageDir, product.imageFile)).toString("base64");
    const upload = await uploadImage(page, "/api/catalog/product-images", base64, product.imageFile);
    if (upload.status !== 201) die(`image upload for "${product.name}" failed (${upload.status})`, upload.json);
    images++;
    const res = await api(page, "POST", "/api/catalog/products", {
      categoryId: categoryIds.get(product.category),
      name: product.name,
      description: product.description,
      priceCentavos: product.priceCentavos,
      position: product.position,
      available: true,
      chefRecommended: false,
      taxTreatment: "VATABLE",
      statutoryDiscountEligible: true,
      imageId: upload.json.id,
      modifierGroups: product.modifierGroups,
    });
    if (res.status !== 201) die(`create product "${product.name}" failed (${res.status})`, res.json);
    created++;
  }
  console.log(`  products: ${created} created (${images} images uploaded), ${PRODUCTS.length - created} already present`);
}

async function seedTables(page) {
  const existing = await listItems(page, "/api/tables/list?size=100");
  let created = 0;
  let firstTable = existing.find((t) => t.label === TABLES[0].label) ?? existing[0];
  for (const table of TABLES) {
    const current = existing.find((t) => t.label === table.label);
    if (current) { if (!firstTable) firstTable = current; continue; }
    const res = await api(page, "POST", "/api/tables/create", { label: table.label, chairLabels: table.chairLabels, tokenExpiresAt: null });
    if (res.status !== 201) die(`create table "${table.label}" failed (${res.status})`, res.json);
    if (!firstTable || firstTable.label !== TABLES[0].label) firstTable = res.json;
    created++;
  }
  console.log(`  tables: ${created} created, ${TABLES.length - created} already present`);
  return firstTable;
}

async function seedPromotions(page) {
  const existing = await listItems(page, "/api/promotions/list?page=0&size=100");
  const startsAt = new Date(Date.now() - 3600_000).toISOString().replace(/\.\d{3}Z$/, "Z");
  const endsAt = new Date(Date.now() + 365 * 24 * 3600_000).toISOString().replace(/\.\d{3}Z$/, "Z");
  let created = 0;
  for (const promo of PROMOTIONS) {
    if (existing.some((p) => p.name === promo.name && p.lifecycle !== "ARCHIVED")) continue;
    const reward = {
      percentageBasisPoints: null, fixedDiscountCentavos: null, maximumDiscountCentavos: null,
      buyQuantity: null, qualifierScope: null, rewardQuantity: null, rewardProductId: null,
      rewardDiscountBasisPoints: null, bundlePriceCentavos: null, bundleGroups: null, ...promo.reward,
    };
    const draft = await api(page, "POST", "/api/promotions/create", {
      name: promo.name, type: promo.type, activation: "AUTOMATIC", code: null, stacking: "EXCLUSIVE",
      priority: 100, startsAt, endsAt, minimumSpendCentavos: promo.minimumSpendCentavos, reward,
      includeAddOns: false, targets: [], schedules: [],
      usageLimits: { maximumRedemptions: null, maximumBudgetCentavos: null },
      compliance: { permitRequirement: "NOT_SURE", agency: null, permitNumber: null, validFrom: null, validUntil: null },
    });
    if (draft.status !== 201) die(`create promotion "${promo.name}" failed (${draft.status})`, draft.json);
    const publish = await api(page, "POST", `/api/promotions/${draft.json.id}/publish`, { expectedVersion: draft.json.version });
    if (publish.status !== 200) die(`publish promotion "${promo.name}" failed (${publish.status})`, publish.json);
    created++;
  }
  console.log(`  promotions: ${created} published, ${PROMOTIONS.length - created} already present`);
}

/* ------------------------------------------------------------------ activity stage (--with-activity) -----
 *
 * Makes every console area look populated by driving the same console endpoints a real restaurant uses, signed
 * in as the demo ADMINISTRATOR. Cash only, so no payment-provider credential is ever needed or stored.
 *
 * It cannot create the read-only demo visitor: that account is minted by the operator-only
 * PUT /api/internal/v1/restaurants/{id}/demo-visitor route, and this seeder deliberately holds no operator key.
 * Run scripts/seed-demo-data.ps1 once per environment for that one step.
 */

/** What the stage sells, as a fixed list so the ordinals - and therefore the request keys - never move. */
const ACTIVITY = [
  { index: 1, channel: "TAKEOUT", product: "Chicken Adobo", quantity: 2, target: "NEW" },
  { index: 2, channel: "TAKEOUT", product: "Beef Tapa", quantity: 1, target: "ACCEPTED" },
  { index: 3, channel: "DINE_IN_STAFF", product: "Pork Sisig", quantity: 2, target: "PREPARING" },
  { index: 4, channel: "DINE_IN_STAFF", product: "Pancit Canton", quantity: 3, target: "READY" },
  { index: 5, channel: "TAKEOUT", product: "Lumpiang Shanghai", quantity: 4, target: "COMPLETED" },
  { index: 6, channel: "TAKEOUT", product: "Calamansi Juice", quantity: 2, target: "PREPARING" },
  { index: 7, channel: "DINE_IN_STAFF", product: "Garlic Rice", quantity: 2, target: "READY" },
  { index: 8, channel: "TAKEOUT", product: "Iced Tea", quantity: 1, target: "CANCELLED" },
  { index: 9, channel: "TAKEOUT", product: "Chicken Adobo", quantity: 1, target: "REFUNDED" },
];

/** The statuses the kitchen board shows, in order. COMPLETED is past the board on purpose: it is not one. */
const LADDER = ["NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED"];

/**
 * A deterministic request key for one seeded write. There is no marker to count — a staff order carries no
 * order-level note and the order list cannot search item notes — so convergence rests on the idempotency the
 * endpoints already implement: a repeat of the same clientRequestId and content is answered 200 "replayed".
 */
function seedRequestId(kind, index = 0) {
  const digest = createHash("sha256").update(`quickdish-demo-seed:${config.slug}:${kind}:${index}`).digest();
  const bytes = Uint8Array.prototype.slice.call(digest, 0, 16);
  // RFC 4122 version 5 and the IETF variant, so the value is a well-formed UUID the API and the console's own
  // route guards both accept.
  bytes[6] = (bytes[6] & 0x0f) | 0x50;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Buffer.from(bytes).toString("hex");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/**
 * The guard that makes every write below safe: the stage refuses to run unless the restaurant it is signed in
 * to really is the one that was asked for, so a mistyped --staff-url that happens to accept the same
 * credentials can never put demo orders, cancellations and refunds into a live tenant.
 */
async function assertDemoTenant(page) {
  const res = await api(page, "GET", "/api/settings/current");
  if (res.status !== 200 || !res.json) die(`could not read the settings to confirm the tenant (${res.status})`, res.json);
  if (res.json.slug !== config.slug || res.json.name !== config.name) {
    die(`refusing to seed activity: signed in to "${res.json.name}" (${res.json.slug}), not "${config.name}" (${config.slug})`);
  }
  console.log(`  tenant guard: slug and name both match "${config.slug}"`);
}

async function openShift(page) {
  const current = await api(page, "GET", "/api/shifts/current");
  if (current.status === 200 && current.json?.shift?.id) {
    console.log("  shift: already open");
    return current.json.shift.id;
  }
  const opened = await api(page, "POST", "/api/shifts", {
    clientRequestId: seedRequestId("shift-open"),
    openingFloatCentavos: 200000,
  });
  if (opened.status !== 201 && opened.status !== 200) {
    // 409 shift-already-open or business-day-locked. Neither is an error for a seed, and the order steps below
    // do not need an open shift.
    console.log(`  shift: not opened (${opened.status}); continuing`);
    return null;
  }
  console.log("  shift: opened with a PHP 2,000.00 float");
  return opened.json?.id ?? null;
}

async function seedActivity(page, firstTable) {
  await assertDemoTenant(page);
  const shiftId = await openShift(page);

  const products = new Map((await listItems(page, "/api/catalog/products?size=100")).map((p) => [p.name, p.id]));
  const tableId = firstTable?.id ?? null;
  const placed = [];
  let created = 0;
  let replayed = 0;
  let cancelledAlready = 0;

  for (const plan of ACTIVITY) {
    const productId = products.get(plan.product);
    if (!productId) die(`no product id for "${plan.product}" — run the catalog stage first`);
    const channel = plan.channel === "DINE_IN_STAFF" && !tableId ? "TAKEOUT" : plan.channel;
    const res = await api(page, "POST", "/api/orders/create", {
      clientRequestId: seedRequestId("order", plan.index),
      channel,
      tableId: channel === "DINE_IN_STAFF" ? tableId : null,
      items: [{ productId, quantity: plan.quantity, note: null, modifierOptionIds: [] }],
      bundles: [],
      promoCode: null,
      statutoryClaim: null,
    });
    if (res.status === 409) {
      // The one carve-out a replay cannot cover: replaying the key of an order the restaurant cancelled is
      // refused, because the caller would be handed an order nobody is making. That is the cancelled order from
      // an earlier run, which is the state the demo wants, so it is left alone.
      cancelledAlready++;
      continue;
    }
    if (res.status !== 201 && res.status !== 200) die(`order ${plan.index} failed (${res.status})`, res.json);
    if (res.json.replayed) replayed++;
    else created++;
    placed.push({ plan, order: res.json });
  }
  console.log(`  orders: ${created} created, ${replayed} replayed, ${cancelledAlready} already cancelled`);

  let collected = 0;
  for (const { plan, order } of placed) {
    if (plan.target === "CANCELLED") continue;
    const due = order.amountDueCentavos;
    if (!due || due <= 0) continue;
    const tendered = Math.ceil(due / 10000) * 10000;
    const paid = await api(page, "POST", `/api/orders/${order.orderId}/cash-payment`, {
      clientRequestId: seedRequestId("cash", plan.index),
      tenderedCentavos: tendered,
      expectedAmountDueCentavos: due,
    });
    if (paid.status === 201) collected++;
  }
  console.log(`  cash taken: ${collected} collected (the rest were already paid)`);

  let moved = 0;
  for (const { plan, order } of placed) {
    const want = LADDER.indexOf(plan.target);
    if (want < 0) continue;
    for (let guard = 0; guard < LADDER.length; guard++) {
      const view = await api(page, "GET", `/api/kitchen/orders/${order.orderId}`);
      if (view.status !== 200) break;
      const at = LADDER.indexOf(view.json.status);
      if (at < 0 || at >= want) break;
      const step = await api(page, "POST", `/api/kitchen/orders/${order.orderId}/transitions`, {
        expectedVersion: view.json.version,
        stationId: view.json.tickets?.[0]?.stationId ?? null,
        targetStatus: LADDER[at + 1],
      });
      if (step.status !== 200) break;
      moved++;
    }
  }
  console.log(`  kitchen board: ${moved} transitions applied`);

  await actOnOrder(page, placed, "CANCELLED", "cancel", (detail, plan) => ({
    clientRequestId: seedRequestId("cancel", plan.index),
    expectedVersion: detail.version,
    reasonCode: "CUSTOMER_CANCELLED",
    note: "Demo data: cancelled so the trail shows one.",
    managerOverrideToken: null,
  }));
  await actOnOrder(page, placed, "REFUNDED", "refunds", (detail, plan) => ({
    clientRequestId: seedRequestId("refund", plan.index),
    expectedVersion: detail.version,
    reasonCode: "WRONG_ORDER",
    note: "Demo data: refunded so Transactions shows one.",
    mode: "FULL",
    amountCentavos: null,
    lines: [],
    managerOverrideToken: null,
  }));

  if (shiftId) {
    // An X-read stores nothing, so re-running it is free and needs no request key.
    const read = await api(page, "POST", `/api/shifts/${shiftId}/x-reads`, {});
    console.log(`  X-read: ${read.status === 201 ? "taken" : `skipped (${read.status})`}`);
  }
}

/** Cancels or refunds the one order the plan reserved for it, and says so when an earlier run already did. */
async function actOnOrder(page, placed, target, action, body) {
  const entry = placed.find((p) => p.plan.target === target);
  if (!entry) {
    console.log(`  ${action}: already present from an earlier run`);
    return;
  }
  const detail = await api(page, "GET", `/api/orders/${entry.order.orderId}`);
  if (detail.status !== 200) return;
  if (target === "CANCELLED" && detail.json.status === "CANCELLED") {
    console.log("  cancel: already cancelled");
    return;
  }
  if (target === "REFUNDED" && (detail.json.refunds ?? []).length > 0) {
    console.log("  refunds: already refunded");
    return;
  }
  const res = await api(page, "POST", `/api/orders/${entry.order.orderId}/${action}`, body(detail.json, entry.plan));
  console.log(`  ${action}: ${res.status < 300 ? "done" : `skipped (${res.status})`}`);
}

async function orderingLink(page, table) {
  if (!table?.id || !Array.isArray(table.chairs) || table.chairs.length === 0) return null;
  const chairId = table.chairs[0].id;
  const res = await api(page, "GET", `/api/tables/${table.id}/chairs/${chairId}/ordering-link`);
  if (res.status !== 200 || !res.json) return null;
  return res.json.url ?? res.json.orderingLink ?? res.json.link ?? JSON.stringify(res.json);
}

async function main() {
  console.log("QuickDish demo data seeder (Playwright, drives the public staff console)");
  console.log(`  staff console : ${config.staffUrl}`);
  console.log(`  restaurant    : ${config.name} (${config.slug})`);
  const browser = await chromium.launch({ headless: !config.headed });
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  try {
    await page.goto(`${config.staffUrl}/login`, { waitUntil: "domcontentloaded" });
    await authenticate(page);
    const categoryIds = await seedCategories(page);
    await seedProducts(page, categoryIds);
    const firstTable = await seedTables(page);
    await seedPromotions(page);
    if (config.withActivity) {
      console.log("  --- activity stage (orders, cash, kitchen, cancellation, refund, X-read) ---");
      await seedActivity(page, firstTable);
    }
    const link = await orderingLink(page, firstTable);

    console.log("\nDone.");
    console.log(`  Staff console    : ${config.staffUrl}/login`);
    console.log(`  Admin sign-in    : ${config.email} / restaurant code "${config.slug}"`);
    console.log(`  Customer app     : ${config.customerUrl}`);
    if (link) console.log(`  Sample QR link   : ${link}`);
  } finally {
    await context.close();
    await browser.close();
  }
}

main().catch((error) => {
  if (process.exitCode === undefined || process.exitCode === 0) process.exitCode = 1;
  console.error(error?.message ?? error);
});
