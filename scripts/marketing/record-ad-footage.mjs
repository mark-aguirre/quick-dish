// Records QuickDish video-ad footage against the local e2e stack.
//
//   node scripts/marketing/record-ad-footage.mjs
//
// Prerequisites: local stack up (compose profile `e2e`) and `e2e/.state/fixture.json` present
// (created by Playwright global setup). Output: marketing-footage/<timestamp>/*.webm and *.png.
//
// Payment step:
//  - Real PayMongo TEST (QUICKDISH_PAYMENT_GATEWAY=paymongo, see docs/runbooks/paymongo-chrome-testing.md):
//    the script picks E-Wallets > GCash (or Maya with AD_WALLET=maya) and clicks "Authorize Test Payment".
//    The authorize page is PayMongo's sandbox screen, not the real wallet app.
//  - Fake gateway (default e2e stack): the script clicks "Complete payment" on the local test page.
//
// Env: E2E_CUSTOMER_URL, E2E_STAFF_URL, AD_WALLET (gcash|maya, default gcash), AD_SLOWMO (ms, default 350),
//      AD_CUSTOMER_BASE (optional; use the same host PayMongo returns to, e.g. the Tailscale URL).
import { chromium } from "@playwright/test";
import { mkdirSync, readFileSync } from "node:fs";
import { join } from "node:path";

const root = process.cwd();
const customerUrl = process.env.AD_CUSTOMER_BASE ?? process.env.E2E_CUSTOMER_URL ?? "https://order.localtest.me:8443";
const staffUrl = process.env.E2E_STAFF_URL ?? "https://app.localtest.me:8443";
const wallet = (process.env.AD_WALLET ?? "gcash").toLowerCase();
const slowMo = Number(process.env.AD_SLOWMO ?? 350);
const stamp = new Date().toISOString().replace(/[:.]/g, "-");
const out = join(root, "marketing-footage", stamp);
mkdirSync(out, { recursive: true });

const fixture = JSON.parse(readFileSync(join(root, "e2e", ".state", "fixture.json"), "utf8"));
const tenant = fixture.tenantA;
const pause = (page, ms = 1200) => page.waitForTimeout(ms);

const browser = await chromium.launch({ channel: process.env.AD_CHROME_CHANNEL || undefined, slowMo });
try {
  // Scene 1: diner on a phone (portrait 9:16).
  const phone = await browser.newContext({
    viewport: { width: 390, height: 844 },
    deviceScaleFactor: 2,
    isMobile: true,
    hasTouch: true,
    ignoreHTTPSErrors: true,
    recordVideo: { dir: join(out, "diner"), size: { width: 390, height: 844 } },
  });
  const diner = await phone.newPage();
  diner.setDefaultTimeout(30_000);

  console.log("Diner: open the table menu");
  await diner.goto(`${customerUrl}/t/${tenant.scene}`, { waitUntil: "domcontentloaded" });
  await diner.getByText("Table 12", { exact: false }).first().waitFor();
  await pause(diner, 2000);
  await diner.screenshot({ path: join(out, "01-menu.png") });

  await diner.getByRole("button", { name: /^Mains/ }).click();
  await pause(diner);
  await diner.getByRole("button", { name: "Choose options for Chicken Adobo" }).click();
  await diner.getByLabel("Steamed rice").check();
  await diner.getByRole("button", { name: /Add to order/ }).click();
  await diner.getByRole("button", { name: "View order" }).click();
  await pause(diner);
  await diner.getByRole("link", { name: /Checkout/ }).click();
  await pause(diner);
  await diner.screenshot({ path: join(out, "02-checkout.png") });
  await diner.getByRole("button", { name: /Pay/ }).click();

  console.log("Diner: pay");
  await diner.waitForURL(/checkout\.paymongo\.com|\/test-payments\/cs_fake_/, { timeout: 45_000 });
  if (/checkout\.paymongo\.com/.test(diner.url())) {
    await diner.getByRole("button", { name: "E-Wallets" }).click();
    await pause(diner);
    await diner.screenshot({ path: join(out, "03-payment-methods.png") });
    await diner.getByText(wallet === "maya" ? /Maya|PayMaya/ : "GCash", { exact: wallet !== "maya" }).first().click();
    await diner.getByRole("button", { name: "continue" }).click();
    await diner.getByLabel("Name", { exact: true }).fill("Maria Santos");
    await diner.getByLabel("Email", { exact: true }).fill("maria@example.com");
    const before = diner.url();
    await diner.getByRole("button", { name: /Pay ₱/ }).click();
    await diner.waitForURL((url) => url.toString() !== before, { timeout: 45_000 });
    await pause(diner);
    await diner.screenshot({ path: join(out, "04-wallet-authorize-TEST.png") });
    const authUrl = diner.url();
    await diner.getByRole("button", { name: "Authorize Test Payment" }).click();
    await diner.waitForURL((url) => url.toString() !== authUrl, { timeout: 60_000 });
    const back = diner.getByRole("link", { name: "Return to Merchant" });
    if (await back.isVisible().catch(() => false)) await back.click();
  } else {
    await pause(diner);
    await diner.getByRole("button", { name: "Complete payment" }).click();
  }
  await diner.getByText(/Order /).first().waitFor({ timeout: 60_000 });
  await pause(diner, 2000);
  await diner.screenshot({ path: join(out, "05-order-confirmed.png") });

  // Scene 2: staff on a desktop (landscape).
  const desk = await browser.newContext({
    viewport: { width: 1280, height: 720 },
    ignoreHTTPSErrors: true,
    recordVideo: { dir: join(out, "staff"), size: { width: 1280, height: 720 } },
  });
  const staff = await desk.newPage();
  staff.setDefaultTimeout(30_000);

  console.log("Staff: sign in and open the kitchen board");
  await staff.goto(`${staffUrl}/login`, { waitUntil: "domcontentloaded" });
  await staff.getByLabel("Restaurant code").fill(tenant.slug);
  await staff.getByLabel("Email").fill(tenant.email);
  await staff.getByLabel("Password").fill(tenant.password);
  await Promise.all([
    staff.waitForURL((url) => !url.pathname.startsWith("/login"), { waitUntil: "domcontentloaded" }),
    staff.getByRole("button", { name: "Sign in" }).click(),
  ]);
  await staff.goto(`${staffUrl}/kitchen`, { waitUntil: "domcontentloaded" });
  const start = staff.getByRole("button", { name: /Start order/ }).first();
  await start.waitFor({ timeout: 60_000 });
  await pause(staff, 2000);
  await staff.screenshot({ path: join(out, "06-kitchen-new.png") });

  console.log("Staff: two taps");
  await start.click();
  const complete = staff.getByRole("button", { name: /Complete order/ }).first();
  await complete.waitFor();
  await pause(staff, 1500);
  await staff.screenshot({ path: join(out, "07-kitchen-preparing.png") });
  await complete.click();
  await pause(staff, 1500);

  console.log("Staff: sales report");
  await staff.goto(`${staffUrl}/reports`, { waitUntil: "domcontentloaded" });
  await pause(staff, 3000);
  await staff.screenshot({ path: join(out, "08-reports.png") });

  await phone.close();
  await desk.close();
  console.log(`Done. Footage and screenshots: ${out}`);
} finally {
  await browser.close();
}
