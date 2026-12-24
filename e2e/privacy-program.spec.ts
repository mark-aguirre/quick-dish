import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import type { APIRequestContext, APIResponse, Page } from "@playwright/test";
import { apiUrl, customerUrl, fixture, signedIn, staffUrl } from "./fixtures";
import type { StaffFixture, TenantFixture } from "./fixtures";

/**
 * The Data Privacy Act program, end to end: the staff register of data-subject requests (record, verify, link a
 * claim, answer with the access pack, withdraw), the diner's notice and its consent box, the role and tenant
 * gates request by request, and publication of the notice.
 *
 * <p>Every request, claim and name carries a per-run suffix, because the register and the claim queue live in a
 * Postgres volume that outlives the run. Nothing here depends on the register being empty.
 */
const NOTICE_VERSION = "QUICKDISH_PRIVACY_NOTICE_1.0";
const RUN = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 6)}`;
const PROBLEM = "urn:quickdish:problem:";

async function signIn(page: Page, tenant: TenantFixture) {
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await page.getByLabel("Restaurant code").fill(tenant.slug);
  await page.getByLabel("Email").fill(tenant.email);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(tenant.password);
  await Promise.all([
    page.waitForURL(signedIn, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

async function noCriticalAxeViolations(page: Page, label: string) {
  const result = await new AxeBuilder({ page }).analyze();
  expect(result.violations.filter((item) => item.impact === "critical").map((item) => `${label}: ${item.id}`))
    .toEqual([]);
}

/** A fresh access token, because the one in the fixture file expires after fifteen minutes. */
async function tokenFor(request: APIRequestContext, slug: string, member: StaffFixture): Promise<string> {
  const login = await request.post(`${apiUrl}/api/staff/v1/auth/login`, {
    data: { restaurantSlug: slug, email: member.email, password: member.password },
  });
  expect(login.status(), await login.text()).toBe(200);
  return ((await login.json()) as { accessToken: string }).accessToken;
}

const bearer = (token: string) => ({ Authorization: `Bearer ${token}` });

async function problemOf(response: APIResponse): Promise<string> {
  return ((await response.json()) as { type: string }).type;
}

/** One diner's Senior Citizen claim, made through the public checkout, so the register has a claim to link. */
async function makeClaim(request: APIRequestContext, scene: string, name: string, idReference: string) {
  const menu = await request.get(`${apiUrl}/api/public/v1/tables/${scene}/menu`);
  const body = await menu.json() as { categories: Array<{ products: Array<{ id: string; name: string }> }> };
  const product = body.categories.flatMap((category) => category.products).find((item) => item.name === "Garlic Rice")!;
  const response = await request.post(`${apiUrl}/api/public/v1/tables/${scene}/checkout`, {
    data: {
      clientRequestId: crypto.randomUUID(),
      items: [{ productId: product.id, quantity: 1 }],
      statutoryClaim: {
        type: "SENIOR_CITIZEN",
        consent: { noticeVersion: NOTICE_VERSION, acknowledged: true },
        customerName: name, idType: "NCSC", idReference,
      },
    },
  });
  expect(response.status(), await response.text()).toBe(201);
  return product;
}

/**
 * The privacy block the tests rely on, stored through the settings replace: a Data Protection Officer, so the
 * notice can be published, and a consent cutoff in the past, so a claim without an acknowledgement is refused.
 * A restaurant created less than a week ago accepts one, by design, and the cutoff is the lever the product
 * gives an administrator. Both values are fixed, so storing them again is a no-op.
 */
async function configurePrivacy(request: APIRequestContext, token: string) {
  const headers = bearer(token);
  const current = await request.get(`${apiUrl}/api/staff/v1/settings`, { headers });
  expect(current.status()).toBe(200);
  const settings = await current.json() as {
    name: string; logoImageId: string | null; orderingMode: string; openingHours: unknown; serviceChargeRateBasisPoints: number;
    paymentMethods: { selected: string[] };
    tax: Record<string, unknown> & { registeredName: string | null };
    privacy: { claimEvidenceRetentionDays: number; staffChangeRetentionDays: number; dsrRecordRetentionDays: number };
  };
  const replace = await request.put(`${apiUrl}/api/staff/v1/settings`, {
    headers,
    data: {
      name: settings.name, logoImageId: settings.logoImageId, orderingMode: settings.orderingMode,
      openingHours: settings.openingHours, paymentMethods: settings.paymentMethods.selected,
      serviceChargeRateBasisPoints: settings.serviceChargeRateBasisPoints,
      tax: {
        vatRegistration: settings.tax.vatRegistration, registeredName: settings.tax.registeredName ?? settings.name,
        tin: settings.tax.tin, businessAddress: settings.tax.businessAddress, branchCode: settings.tax.branchCode,
        birPermit: settings.tax.birPermit, invoiceSeries: settings.tax.invoiceSeries,
      },
      privacy: {
        claimEvidenceRetentionDays: settings.privacy.claimEvidenceRetentionDays,
        staffChangeRetentionDays: settings.privacy.staffChangeRetentionDays,
        dsrRecordRetentionDays: settings.privacy.dsrRecordRetentionDays,
        dpoName: "E2E Data Protection Officer", dpoEmail: "dpo@e2e.quickdish.test", dpoPhone: null,
        npcRegistrationNumber: null, consentRequiredFrom: "2026-01-01T00:00:00Z",
      },
    },
  });
  expect(replace.status(), await replace.text()).toBe(200);
}
/** A diner's request recorded through the API, for the cases that are about the gates and not the form. */
async function recordRequest(request: APIRequestContext, token: string, name: string): Promise<{ id: string; state: string }> {
  const response = await request.post(`${apiUrl}/api/staff/v1/privacy/requests`, {
    headers: bearer(token),
    data: {
      clientRequestId: crypto.randomUUID(), subjectKind: "DINER", requestKind: "ACCESS", channel: "IN_PERSON",
      requesterName: name, requesterContact: `gate-${RUN}@example.test`,
    },
  });
  expect(response.status(), await response.text()).toBe(201);
  return await response.json() as { id: string; state: string };
}

test.beforeEach(async ({ page, browserName }) => {
  test.skip(browserName === "webkit", "The stateful privacy flow runs once in Chromium; the shared UI suites cover WebKit.");
  await page.addInitScript(() => { window.print = () => {}; });
});

test("an administrator records a request, verifies the requester, links a claim and answers with the access pack", async ({ page, request }, testInfo) => {
  testInfo.setTimeout(180_000);
  const { tenantA } = fixture();
  const requester = `E2E Requester ${RUN}`;
  const claimant = `E2E Claimant ${RUN}`;
  const contact = `diner.${RUN}@example.test`;
  // Four digits the search can match as a suffix of the stored mask; the claim is linked by that suffix.
  const digits = String(Math.floor(1000 + Math.random() * 9000));
  await makeClaim(request, tenantA.scene, claimant, `E2E-${RUN}-${digits}`);

  await signIn(page, tenantA);
  await page.goto(`${staffUrl}/privacy`);
  await expect(page.getByRole("heading", { name: "Privacy", level: 1 })).toBeVisible({ timeout: 20_000 });
  await noCriticalAxeViolations(page, "privacy register");

  // 1. Intake. The form refuses an unusable contact before anything is sent.
  await page.getByRole("button", { name: "Record a request" }).click();
  await expect(page.getByRole("heading", { name: "Record a request", level: 2 })).toBeVisible();
  await noCriticalAxeViolations(page, "privacy intake form");
  await page.getByLabel("Name they gave").fill(requester);
  await page.getByLabel(/Where to send the answer/).fill("not a contact");
  await page.getByRole("button", { name: "Record the request" }).click();
  await expect(page.locator(".qpv-error")).toBeVisible();
  await page.getByLabel(/Where to send the answer/).fill(contact);
  await page.getByLabel("What they asked, in your words").fill(`E2E access request ${RUN}`);
  await page.getByRole("button", { name: "Record the request" }).click();
  await expect(page.getByText("The request is in the register.")).toBeVisible({ timeout: 20_000 });

  // 2. The register shows it as received, and never shows the contact in clear.
  const row = page.getByRole("button", { name: new RegExp(requester) });
  await expect(row).toBeVisible();
  const registerRow = page.getByRole("row").filter({ hasText: requester });
  await expect(registerRow).toContainText("Received");
  await expect(registerRow).not.toContainText(contact);
  await expect(page.locator("body")).not.toContainText(contact);

  // 3. Nothing can be answered before the identity check.
  await row.click();
  await expect(page.getByRole("heading", { name: requester, level: 2 })).toBeVisible();
  await expect(page.getByRole("heading", { name: "Answer the request" })).toHaveCount(0);
  await expect(page.getByRole("heading", { name: "Verify who is asking" })).toBeVisible();
  await noCriticalAxeViolations(page, "privacy request detail");
  await page.getByRole("button", { name: "Record the check" }).click();
  await expect(page.locator(".qpv-error")).toContainText("Say what you checked");
  await page.getByLabel("How you checked").selectOption({ label: "Card shown at the counter" });
  await page.getByLabel("What you checked").fill(`Senior Citizen card shown, E2E ${RUN}`);
  await page.getByRole("button", { name: "Record the check" }).click();
  await expect(page.getByText("The identity check is recorded.")).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("heading", { name: "Answer the request" })).toBeVisible();
  await expect(page.getByRole("row").filter({ hasText: requester })).toContainText("Identity verified");

  // 4. Linking a claim found by the last digits of the card. The search shows masks and never a name.
  await page.getByLabel("Last digits of the ID").fill(digits);
  await page.getByRole("button", { name: "Search claims" }).click();
  const results = page.locator(".qpv-results li");
  await expect(results.first()).toBeVisible({ timeout: 20_000 });
  await expect(page.locator(".qpv-results")).not.toContainText(claimant);
  await expect(page.locator(".qpv-results")).not.toContainText(`E2E-${RUN}-${digits}`);
  const found = await results.count();
  for (let index = 0; index < found; index += 1) await results.nth(index).getByRole("checkbox").check();
  await page.getByRole("button", { name: /^Link \d+ claims?$/ }).click();
  await expect(page.getByText(/The claims? (is|are) linked to this request\./)).toBeVisible({ timeout: 20_000 });
  await expect(results.first().getByRole("checkbox")).toBeDisabled();

  // 5. The answer. The pack is the one place the stored name and the full number are shown.
  await page.getByLabel("What you are doing").selectOption({ label: "Print the access pack" });
  await page.getByRole("button", { name: "Print the access pack" }).click();
  await expect(page.getByRole("heading", { name: "What we hold about you", level: 2 })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByText(claimant)).toBeVisible();
  await expect(page.getByText(`E2E-${RUN}-${digits}`)).toBeVisible();
  await noCriticalAxeViolations(page, "privacy access pack");
  await page.getByRole("button", { name: "Print" }).click();
  await page.getByRole("button", { name: "Close", exact: true }).click();

  // 6. Back in the register the request is closed as fulfilled, with nothing left to answer.
  await expect(page.getByText("The pack is ready to print and hand over.")).toBeVisible();
  await expect(page.getByRole("row").filter({ hasText: requester })).toContainText("Fulfilled");
  await expect(page.getByRole("button", { name: new RegExp(requester) })).toBeVisible();
  await page.getByRole("button", { name: new RegExp(requester) }).click();
  await expect(page.getByRole("heading", { name: "Answer the request" })).toHaveCount(0);
  await expect(page.locator(".qpv-detail__closed")).toContainText("Fulfilled");

  // 7. The server agrees, and the contact is still only a mask.
  const token = await tokenFor(request, tenantA.slug, tenantA);
  const list = await request.get(`${apiUrl}/api/staff/v1/privacy/requests?page=0&size=100`, { headers: bearer(token) });
  expect(list.status()).toBe(200);
  const text = await list.text();
  expect(text).not.toContain(contact);
  const mine = (JSON.parse(text) as { items: Array<{ requesterName: string; state: string; requesterContactMasked: string }> })
    .items.find((item) => item.requesterName === requester);
  expect(mine).toMatchObject({ state: "FULFILLED" });
  expect(mine!.requesterContactMasked).toContain("***");
});

test("a request the person withdraws is closed as withdrawn and cannot be answered again", async ({ page, request }) => {
  const { tenantA } = fixture();
  const requester = `E2E Withdrawn ${RUN}`;
  await signIn(page, tenantA);
  await page.goto(`${staffUrl}/privacy`);
  await expect(page.getByRole("heading", { name: "Privacy", level: 1 })).toBeVisible({ timeout: 20_000 });
  await page.getByRole("button", { name: "Record a request" }).click();
  await page.getByLabel("What they asked for").selectOption({ label: "Delete what you hold" });
  await page.getByLabel("How it arrived").selectOption({ label: "Phone" });
  await page.getByLabel("Name they gave").fill(requester);
  await page.getByLabel(/Where to send the answer/).fill("+639171234567");
  await page.getByRole("button", { name: "Record the request" }).click();
  await expect(page.getByText("The request is in the register.")).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("row").filter({ hasText: requester })).not.toContainText("+639171234567");

  await page.getByRole("button", { name: new RegExp(requester) }).click();
  await page.getByLabel("How you checked").selectOption({ label: "Card shown at the counter" });
  await page.getByLabel("What you checked").fill(`Card shown, E2E ${RUN}`);
  await page.getByRole("button", { name: "Record the check" }).click();
  await expect(page.getByRole("heading", { name: "Answer the request" })).toBeVisible({ timeout: 20_000 });
  await page.getByLabel("Note for the register").first().fill(`Changed their mind ${RUN}`);
  await page.getByRole("button", { name: "They withdrew it" }).click();
  await expect(page.getByText("The withdrawal is recorded.")).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("row").filter({ hasText: requester })).toContainText("Withdrawn");

  const token = await tokenFor(request, tenantA.slug, tenantA);
  const list = await request.get(`${apiUrl}/api/staff/v1/privacy/requests?state=WITHDRAWN&page=0&size=100`, { headers: bearer(token) });
  const mine = (await list.json() as { items: Array<{ id: string; requesterName: string }> }).items
    .find((item) => item.requesterName === requester)!;
  expect(mine).toBeTruthy();
  const again = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${mine.id}/closure`, {
    headers: bearer(token), data: { outcome: "WITHDRAWN" },
  });
  expect(again.status()).toBe(409);
  expect(await problemOf(again)).toBe(`${PROBLEM}dsr-state-invalid`);
});

test("the diner reads the notice, and a claim needs the consent box and the current notice version", async ({ page, request }) => {
  const { tenantA } = fixture();

  // 1. The notice page loads, names its version and has no critical accessibility finding.
  const response = await page.goto(`${customerUrl}/t/${tenantA.scene}/privacy`);
  expect(response?.status()).toBe(200);
  await expect(page.getByRole("heading", { name: "Privacy notice", level: 1 })).toBeVisible();
  await expect(page.locator(".cm-policy__meta")).toContainText(`Version ${NOTICE_VERSION}`);
  await expect(page.getByRole("heading", { name: "Who to contact", level: 2 })).toBeVisible();
  await noCriticalAxeViolations(page, "customer privacy notice");
  await expect(page.locator("head meta[name='robots']")).toHaveAttribute("content", /noindex/);

  // 2. The checkout form cannot add a discount until the consent box is ticked, and links to this notice.
  await page.goto(`${customerUrl}/t/${tenantA.scene}`);
  await page.getByRole("button", { name: /^Mains/ }).click();
  await page.getByRole("button", { name: "Choose options for Chicken Adobo" }).click();
  await page.getByLabel("Steamed rice").check();
  await page.getByRole("button", { name: /Add to order/ }).click();
  await page.getByRole("button", { name: "View order" }).click();
  await page.getByRole("link", { name: /Checkout/ }).click();
  await page.getByRole("button", { name: /Senior \/ PWD discount/ }).click();
  await page.getByRole("radio", { name: "Senior Citizen" }).check();
  await page.getByLabel("Full name on ID").fill(`E2E Consent ${RUN}`);
  await page.getByLabel("Senior Citizen ID number").fill(`E2E-C-${RUN}`);
  const add = page.getByRole("button", { name: "Add discount" });
  const consent = page.getByRole("checkbox", { name: /agree to .* using my name and ID number/ });
  await expect(consent).not.toBeChecked();
  await expect(add).toBeDisabled();
  await expect(page.getByRole("link", { name: "Read the privacy notice" }))
    .toHaveAttribute("href", `/t/${tenantA.scene}/privacy`);
  await noCriticalAxeViolations(page, "checkout consent form");
  await consent.check();
  await expect(add).toBeEnabled();
  await consent.uncheck();
  await expect(add).toBeDisabled();

  // 3. With the consent cutoff passed, the API refuses a claim with no acknowledgement and one whose version is malformed.
  await configurePrivacy(request, await tokenFor(request, tenantA.slug, tenantA));
  const menu = await request.get(`${apiUrl}/api/public/v1/tables/${tenantA.scene}/menu`);
  const body = await menu.json() as { privacy: { noticeVersion: string }; categories: Array<{ products: Array<{ id: string; name: string }> }> };
  expect(body.privacy.noticeVersion).toBe(NOTICE_VERSION);
  const product = body.categories.flatMap((category) => category.products).find((item) => item.name === "Garlic Rice")!;
  const claim = { type: "SENIOR_CITIZEN", customerName: `E2E Refused ${RUN}`, idType: "NCSC", idReference: `E2E-R-${RUN}` };
  const attempt = (extra: Record<string, unknown>) => request.post(`${apiUrl}/api/public/v1/tables/${tenantA.scene}/checkout`, {
    data: { clientRequestId: crypto.randomUUID(), items: [{ productId: product.id, quantity: 1 }], statutoryClaim: { ...claim, ...extra } },
  });
  const none = await attempt({});
  expect(none.status(), await none.text()).toBe(400);
  const unticked = await attempt({ consent: { noticeVersion: NOTICE_VERSION, acknowledged: false } });
  expect(unticked.status(), await unticked.text()).toBe(400);
  // The version is a record of what the diner was shown: a shape the API cannot store is refused, and a stale
  // but well-formed version is kept as sent, because a cached page is not something a diner can fix.
  const malformed = await attempt({ consent: { noticeVersion: "not a version!", acknowledged: true } });
  expect(malformed.status(), await malformed.text()).toBe(400);
  const stale = await attempt({ consent: { noticeVersion: "QUICKDISH_PRIVACY_NOTICE_0.0", acknowledged: true } });
  expect(stale.status(), await stale.text()).toBe(201);  const accepted = await attempt({ consent: { noticeVersion: NOTICE_VERSION, acknowledged: true } });
  expect(accepted.status(), await accepted.text()).toBe(201);
});

test("the privacy routes obey the role gates and the tenant wall, and the state machine refuses out-of-order answers", async ({ request }) => {
  const { tenantA, tenantB } = fixture();
  const admin = await tokenFor(request, tenantA.slug, tenantA);
  const cashier = await tokenFor(request, tenantA.slug, tenantA.cashier);
  const manager = await tokenFor(request, tenantA.slug, tenantA.manager);
  const otherAdmin = await tokenFor(request, tenantB.slug, tenantB);
  const placeholder = "00000000-0000-4000-8000-000000000000";

  // Every privacy route is ADMIN only: a cashier and a manager are refused, and nothing is created.
  for (const [role, token] of [["cashier", cashier], ["manager", manager]] as const) {
    const label = `${role} reading the register`;
    expect((await request.get(`${apiUrl}/api/staff/v1/privacy/requests`, { headers: bearer(token) })).status(), label).toBe(403);
    expect((await request.get(`${apiUrl}/api/staff/v1/privacy/notice`, { headers: bearer(token) })).status(), `${role} notice`).toBe(403);
    expect((await request.post(`${apiUrl}/api/staff/v1/privacy/notice/publish`, { headers: bearer(token) })).status(), `${role} publish`).toBe(403);
    expect((await request.get(`${apiUrl}/api/staff/v1/privacy/claim-search?from=2026-01-01&to=2026-12-31`, { headers: bearer(token) })).status(), `${role} search`).toBe(403);
    const record = await request.post(`${apiUrl}/api/staff/v1/privacy/requests`, {
      headers: bearer(token),
      data: {
        clientRequestId: crypto.randomUUID(), subjectKind: "DINER", requestKind: "ACCESS", channel: "EMAIL",
        requesterName: `E2E Forbidden ${RUN}`, requesterContact: `forbidden-${RUN}@example.test`,
      },
    });
    expect(record.status(), `${role} recording`).toBe(403);
    expect((await request.get(`${apiUrl}/api/staff/v1/privacy/requests/${placeholder}/access-pack`, { headers: bearer(token) })).status(), `${role} pack`).toBe(403);
  }
  expect((await request.get(`${apiUrl}/api/staff/v1/privacy/requests`)).status()).toBe(401);

  // The administrator sees the request, another restaurant's administrator gets the same 404 as for an unknown id.
  const created = await recordRequest(request, admin, `E2E Gate ${RUN}`);
  expect(created.state).toBe("RECEIVED");
  const own = await request.get(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}`, { headers: bearer(admin) });
  expect(own.status()).toBe(200);
  expect(own.headers()["cache-control"]).toContain("no-store");
  const foreign = await request.get(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}`, { headers: bearer(otherAdmin) });
  const unknown = await request.get(`${apiUrl}/api/staff/v1/privacy/requests/${placeholder}`, { headers: bearer(otherAdmin) });
  expect(foreign.status()).toBe(404);
  expect(unknown.status()).toBe(404);
  expect(await foreign.json()).toMatchObject({ type: (await unknown.json() as { type: string }).type });
  const foreignRegister = await request.get(`${apiUrl}/api/staff/v1/privacy/requests?page=0&size=100`, { headers: bearer(otherAdmin) });
  expect(await foreignRegister.text()).not.toContain(created.id);
  const attempts: Record<string, unknown> = {
    identity: { verificationMethod: "ID_PRESENTED", note: "E2E cross-tenant" },
    closure: { outcome: "WITHDRAWN" },
    fulfilment: { clientRequestId: crypto.randomUUID(), action: "DINER_ACCESS_PACK" },
    claims: { claimIds: [placeholder] },
  };
  for (const [path, data] of Object.entries(attempts)) {
    const response = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/${path}`, { headers: bearer(otherAdmin), data });
    expect([403, 404], `${path} from another restaurant`).toContain(response.status());
    expect(response.status(), `${path} from another restaurant`).not.toBe(200);
  }
  expect((await request.get(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/access-pack`, { headers: bearer(otherAdmin) })).status()).toBe(404);

  // Until the identity is verified: no access pack, no fulfilment.
  const pack = await request.get(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/access-pack`, { headers: bearer(admin) });
  expect(pack.status()).toBe(409);
  expect(await problemOf(pack)).toBe(`${PROBLEM}dsr-identity-unverified`);
  const early = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/fulfilment`, {
    headers: bearer(admin), data: { clientRequestId: crypto.randomUUID(), action: "DINER_ACCESS_PACK" },
  });
  expect(early.status()).toBe(409);
  expect(await problemOf(early)).toBe(`${PROBLEM}dsr-identity-unverified`);
  const still = await request.get(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}`, { headers: bearer(admin) });
  expect(await still.json()).toMatchObject({ state: "RECEIVED" });

  // A verification needs an account of what was checked, and can happen once.
  const bare = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/identity`, {
    headers: bearer(admin), data: { verificationMethod: "ID_PRESENTED", note: "" },
  });
  expect(bare.status()).toBe(400);
  const verify = () => request.post(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/identity`, {
    headers: bearer(admin), data: { verificationMethod: "ID_PRESENTED", note: `E2E check ${RUN}` },
  });
  expect((await verify()).status()).toBe(200);
  const twice = await verify();
  expect(twice.status()).toBe(409);
  expect(await problemOf(twice)).toBe(`${PROBLEM}dsr-state-invalid`);

  // A refusal is a closed row: it cannot be answered, verified or closed again afterwards.
  const refuse = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/closure`, {
    headers: bearer(admin), data: { outcome: "REFUSED" },
  });
  expect(refuse.status(), "a refusal names its reason").toBe(400);
  const refused = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/closure`, {
    headers: bearer(admin), data: { outcome: "REFUSED", reasonCode: "NOT_THE_DATA_SUBJECT", note: `E2E ${RUN}` },
  });
  expect(refused.status(), await refused.text()).toBe(200);
  expect(await refused.json()).toMatchObject({ state: "REFUSED", reasonCode: "NOT_THE_DATA_SUBJECT" });
  const reclose = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/closure`, {
    headers: bearer(admin), data: { outcome: "WITHDRAWN" },
  });
  expect(reclose.status()).toBe(409);
  const late = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${created.id}/fulfilment`, {
    headers: bearer(admin), data: { clientRequestId: crypto.randomUUID(), action: "DINER_ACCESS_PACK" },
  });
  expect(late.status()).toBe(409);
  expect((await verify()).status()).toBe(409);

  // A claim from another restaurant cannot be linked, and a single unknown id fails the whole call.
  const open = await recordRequest(request, admin, `E2E Link ${RUN}`);
  const link = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${open.id}/claims`, {
    headers: bearer(admin), data: { claimIds: [placeholder] },
  });
  expect(link.status()).toBe(404);
  const empty = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${open.id}/claims`, {
    headers: bearer(admin), data: { claimIds: [] },
  });
  expect(empty.status()).toBe(400);
});

test("a purge inside the statutory retention period is refused, and the notice is published by the administrator", async ({ page, request }) => {
  const { tenantA } = fixture();
  const admin = await tokenFor(request, tenantA.slug, tenantA);
  const headers = bearer(admin);

  // 1. Deleting claim evidence the tax law still requires is a 409 that names the day it goes automatically.
  const claimant = `E2E Retained ${RUN}`;
  const digits = String(Math.floor(1000 + Math.random() * 9000));
  await makeClaim(request, tenantA.scene, claimant, `E2E-K-${RUN}-${digits}`);
  const today = new Date().toLocaleDateString("en-CA", { timeZone: "Asia/Manila" });
  const search = await request.get(
    `${apiUrl}/api/staff/v1/privacy/claim-search?from=${today}&to=${today}&claimType=SENIOR_CITIZEN&maskedReference=${digits}&page=0&size=100`,
    { headers },
  );
  expect(search.status(), await search.text()).toBe(200);
  const found = (await search.json() as { items: Array<{ claimId: string; idReferenceMasked: string }> }).items;
  expect(found.length).toBeGreaterThan(0);
  expect(JSON.stringify(found)).not.toContain(claimant);
  const deletion = await request.post(`${apiUrl}/api/staff/v1/privacy/requests`, {
    headers,
    data: {
      clientRequestId: crypto.randomUUID(), subjectKind: "DINER", requestKind: "DELETION", channel: "LETTER",
      requesterName: `E2E Deleter ${RUN}`, requesterContact: "+639181234567",
    },
  });
  expect(deletion.status()).toBe(201);
  const requestId = (await deletion.json() as { id: string }).id;
  expect((await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${requestId}/identity`, {
    headers, data: { verificationMethod: "ID_ON_FILE_MATCHED", note: `E2E ${RUN}` },
  })).status()).toBe(200);
  const linked = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${requestId}/claims`, {
    headers, data: { claimIds: found.map((item) => item.claimId) },
  });
  expect(linked.status(), await linked.text()).toBe(200);
  expect((await linked.json() as { linkedClaims: unknown[] }).linkedClaims).toHaveLength(found.length);
  // A claim still waiting for a decision has no retention period yet, so a purge says to decide it first.
  const pendingPurge = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${requestId}/fulfilment`, {
    headers, data: { clientRequestId: crypto.randomUUID(), action: "DINER_EVIDENCE_PURGE" },
  });
  expect(pendingPurge.status(), await pendingPurge.text()).toBe(409);
  expect(await problemOf(pendingPurge)).toBe(`${PROBLEM}dsr-not-purgeable`);
  // Once the claim is decided its evidence has a date, and that date is what the refusal names.
  for (const item of found) {
    const read = await request.get(`${apiUrl}/api/staff/v1/discount-claims/${item.claimId}`, { headers });
    expect(read.status(), await read.text()).toBe(200);
    const verified = await request.post(`${apiUrl}/api/staff/v1/discount-claims/${item.claimId}/verify`, {
      headers, data: { expectedVersion: (await read.json() as { version: number }).version },
    });
    expect(verified.status(), await verified.text()).toBe(200);
  }
  const purge = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${requestId}/fulfilment`, {
    headers, data: { clientRequestId: crypto.randomUUID(), action: "DINER_EVIDENCE_PURGE" },
  });
  expect(purge.status(), await purge.text()).toBe(409);
  expect(await problemOf(purge)).toBe(`${PROBLEM}dsr-not-purgeable`);
  const refusal = await request.post(`${apiUrl}/api/staff/v1/privacy/requests/${requestId}/closure`, {
    headers, data: { outcome: "REFUSED", reasonCode: "STATUTORY_RETENTION", note: `E2E ${RUN}` },
  });
  expect(refusal.status(), await refusal.text()).toBe(200);
  const refused = await refusal.json() as { state: string; eligibleAt: string | null };
  expect(refused.state).toBe("REFUSED");
  expect(refused.eligibleAt, "a retention refusal names the day the evidence goes").not.toBeNull();

  // 2. Publication. It needs a Data Protection Officer first, so the contact is stored with the settings replace.
  await configurePrivacy(request, admin);

  const before = await request.get(`${apiUrl}/api/staff/v1/privacy/notice`, { headers });
  expect(before.status()).toBe(200);
  expect(before.headers()["cache-control"]).toContain("no-store");
  expect(await before.json()).toMatchObject({ noticeVersion: NOTICE_VERSION, dpoContactPresent: true });

  const published = await request.post(`${apiUrl}/api/staff/v1/privacy/notice/publish`, { headers });
  expect(published.status(), await published.text()).toBe(200);
  const state = await published.json() as { noticeVersion: string; publishedVersion: string; publishedAt: string };
  expect(state.publishedVersion).toBe(NOTICE_VERSION);
  expect(state.publishedAt).toBeTruthy();
  const again = await request.post(`${apiUrl}/api/staff/v1/privacy/notice/publish`, { headers });
  expect(again.status()).toBe(200);
  expect((await again.json() as { publishedAt: string }).publishedAt).toBe(state.publishedAt);

  // 3. The diner's menu and notice page show the published version and the officer, and the consent still names it.
  const menu = await request.get(`${apiUrl}/api/public/v1/tables/${tenantA.scene}/menu`);
  const privacy = (await menu.json() as { privacy: { noticeVersion: string; publishedAt: string | null; dpo: { name: string; email: string } | null } }).privacy;
  expect(privacy.noticeVersion).toBe(NOTICE_VERSION);
  expect(privacy.publishedAt).not.toBeNull();
  expect(privacy.dpo).toMatchObject({ name: "E2E Data Protection Officer", email: "dpo@e2e.quickdish.test" });
  await page.goto(`${customerUrl}/t/${tenantA.scene}/privacy`);
  await expect(page.locator(".cm-policy__meta")).toContainText("published");
  await expect(page.locator(".cm-policy__meta")).not.toContainText("not yet published");
  await expect(page.getByText("E2E Data Protection Officer, Data Protection Officer")).toBeVisible();
  await expect(page.getByText("dpo@e2e.quickdish.test", { exact: true })).toBeVisible();
  await noCriticalAxeViolations(page, "published customer privacy notice");
});
