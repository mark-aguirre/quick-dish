import AxeBuilder from "@axe-core/playwright";
import { expect, test, type Page, type TestInfo } from "@playwright/test";
import { fixture, staffUrl } from "./fixtures";
import { linkFromMail, mailFor, tokenIn } from "./mail";

const FIRST_PASSWORD = "Cook-First-Password-123!";
const SECOND_PASSWORD = "Cook-Second-Password-456!";

/** A fresh address per project run, so Chromium and WebKit never share a member. */
function newMemberEmail(testInfo: TestInfo): string {
  return `cook-${testInfo.project.name}-${Date.now().toString(36)}@quickdish.test`;
}

async function signIn(page: Page, code: string, email: string, password: string, landsOn: string) {
  await page.goto(`${staffUrl}/login`);
  await page.waitForLoadState("networkidle");
  await expect(async () => {
    await page.getByLabel("Restaurant code").fill(code);
    await page.getByLabel("Email").fill(email);
    await page.getByRole("textbox", { name: "Password", exact: true }).fill(password);
    await expect(page.getByLabel("Restaurant code")).toHaveValue(code);
    await expect(page.getByLabel("Email")).toHaveValue(email);
  }).toPass({ timeout: 10_000 });
  await Promise.all([
    page.waitForURL(`${staffUrl}${landsOn}`, { waitUntil: "domcontentloaded" }),
    page.getByRole("button", { name: "Sign in" }).click(),
  ]);
}

const signInAsAdmin = (page: Page) => {
  const { tenantA } = fixture();
  return signIn(page, tenantA.slug, tenantA.email, tenantA.password, "/order-entry");
};

function rowFor(page: Page, name: string) {
  return page.getByRole("listitem").filter({ has: page.getByText(name, { exact: true }) });
}

/**
 * Navigates until the console shows the sign-in form. The console renders a page from its own sealed session
 * cookie and learns that the session is over from the first call it makes for data: that call clears the
 * cookies, and the navigation after it lands on the sign-in page.
 */
async function landsOnSignIn(page: Page, path: string) {
  await expect(async () => {
    await page.goto(`${staffUrl}${path}`);
    await expect(page.getByRole("button", { name: "Sign in" })).toBeVisible({ timeout: 5_000 });
  }).toPass({ timeout: 40_000 });
}

async function noCriticalAxeViolations(page: Page, label: string) {
  const result = await new AxeBuilder({ page }).analyze();
  const serious = result.violations.filter((item) => item.impact === "critical" || item.impact === "serious");
  expect(serious.map((item) => `${label}: ${item.id}`)).toEqual([]);
}

test("an administrator invites a cook, who joins, is promoted, resets their password and loses access",
  async ({ page, browser, request }, testInfo) => {
    // One journey through seven steps, two browser contexts and four accessibility passes: the default
    // per-test budget is for one screen, not for a member's whole life in the console.
    testInfo.setTimeout(240_000);
    const { tenantA } = fixture();
    const email = newMemberEmail(testInfo);
    const name = `Cook ${testInfo.project.name}`;

    // 1. The administrator opens Staff and invites a kitchen member.
    await signInAsAdmin(page);
    await page.getByRole("link", { name: "Staff" }).click();
    await page.waitForURL(`${staffUrl}/staff`);
    await expect(page.getByRole("heading", { level: 1, name: "Staff" })).toBeVisible();
    await expect(rowFor(page, tenantA.email)).toBeVisible();
    await noCriticalAxeViolations(page, "staff list");

    await page.getByRole("button", { name: "Invite staff" }).click();
    const invite = page.getByRole("dialog");
    await expect(invite.getByRole("heading", { level: 2, name: "Invite staff" })).toBeVisible();
    await expect(invite.getByLabel("Email")).toBeFocused();
    await noCriticalAxeViolations(page, "invite dialog");
    await invite.getByLabel("Email").fill(email);
    await invite.getByLabel("Name").fill(name);
    await invite.getByRole("button", { name: "Send invite" }).click();

    await expect(page.getByRole("status")).toHaveText(`Invite sent to ${email}.`);
    await expect(rowFor(page, name).getByText("Invited", { exact: true })).toBeVisible();
    await expect(rowFor(page, name).getByText(/The link expires on/)).toBeVisible();

    // 2. The captured invitation is opened in a fresh context, where a password is set.
    const inviteLink = await linkFromMail(request, email, "STAFF_INVITE");
    expect(inviteLink).toContain(`${staffUrl}/invite?code=${tenantA.slug}`);
    const joining = await browser.newContext({ ignoreHTTPSErrors: true });
    const joiningPage = await joining.newPage();
    await joiningPage.goto(inviteLink);
    await expect(joiningPage.getByRole("heading", { level: 1, name: "Set your password" })).toBeVisible();
    // The token is taken out of the address bar before the person types anything.
    await expect.poll(() => joiningPage.url()).not.toContain("token=");
    await noCriticalAxeViolations(joiningPage, "invite page");
    await joiningPage.getByLabel("New password").fill(FIRST_PASSWORD);
    await joiningPage.getByLabel("Confirm password").fill(FIRST_PASSWORD);
    await Promise.all([
      joiningPage.waitForURL(/\/login\?/, { waitUntil: "domcontentloaded" }),
      joiningPage.getByRole("button", { name: "Set password" }).click(),
    ]);
    await expect(joiningPage.getByRole("button", { name: "Sign in" })).toBeVisible();

    // 3. The new member signs in and sees the Kitchen only.
    await signIn(joiningPage, tenantA.slug, email, FIRST_PASSWORD, "/kitchen");
    await expect(joiningPage.getByRole("link", { name: "Kitchen" })).toBeVisible();
    for (const area of ["Menu", "Settings", "Staff"]) {
      await expect(joiningPage.getByRole("link", { name: area })).toHaveCount(0);
    }
    const forbidden = await joiningPage.goto(`${staffUrl}/staff`);
    expect(forbidden?.status()).toBe(403);
    await expect(joiningPage.getByRole("heading", { level: 1 }))
      .toHaveText("You don't have access to this page");

    // 4. The administrator makes them an administrator; their next navigation shows the new areas.
    await page.reload();
    await rowFor(page, name).getByRole("button", { name: "Change roles" }).click();
    const roles = page.getByRole("dialog");
    await roles.getByRole("checkbox", { name: /Administrator/ }).check();
    await roles.getByRole("checkbox", { name: /Kitchen staff/ }).uncheck();
    await roles.getByRole("button", { name: "Save roles" }).click();
    await expect(page.getByRole("status")).toHaveText("Roles updated.");
    await expect(rowFor(page, name).getByText("Administrator", { exact: true })).toBeVisible();

    // The role change revoked their session, so the console sends them back to the sign-in page.
    await landsOnSignIn(joiningPage, "/kitchen");
    await signIn(joiningPage, tenantA.slug, email, FIRST_PASSWORD, "/order-entry");
    await expect(joiningPage.getByRole("link", { name: "Staff" })).toBeVisible();
    await expect(joiningPage.getByRole("link", { name: "Settings" })).toBeVisible();

    // 5. The member signs out and resets their own password from the sign-in page.
    const invitesBefore = (await mailFor(request, email)).filter((mail) => mail.kind === "STAFF_INVITE").length;
    await joiningPage.getByRole("button", { name: `Open settings for ${name}` }).click();
    await Promise.all([
      joiningPage.waitForURL(`${staffUrl}/login`, { waitUntil: "domcontentloaded" }),
      joiningPage.getByRole("button", { name: "Sign out" }).click(),
    ]);
    await joiningPage.getByLabel("Restaurant code").fill(tenantA.slug);
    await joiningPage.getByRole("link", { name: "Forgot password?" }).click();
    await joiningPage.waitForURL(/\/forgot-password\?code=/);
    await expect(joiningPage.getByLabel("Restaurant code")).toHaveValue(tenantA.slug);
    await noCriticalAxeViolations(joiningPage, "forgot password page");
    await joiningPage.getByLabel("Email").fill(email);
    await joiningPage.getByRole("button", { name: "Send reset link" }).click();
    await expect(joiningPage.getByRole("status"))
      .toHaveText("If that account exists, we've sent a reset link. Check your email.");

    const resetLink = await linkFromMail(request, email, "STAFF_PASSWORD_RESET");
    expect(resetLink).toContain(`${staffUrl}/reset-password?code=${tenantA.slug}`);
    await joiningPage.goto(resetLink);
    await expect(joiningPage.getByRole("heading", { level: 1, name: "Choose a new password" })).toBeVisible();
    await expect.poll(() => joiningPage.url()).not.toContain("token=");
    await noCriticalAxeViolations(joiningPage, "reset password page");
    await joiningPage.getByLabel("New password").fill(SECOND_PASSWORD);
    await joiningPage.getByLabel("Confirm password").fill(SECOND_PASSWORD);
    await Promise.all([
      joiningPage.waitForURL(/\/login\?/, { waitUntil: "domcontentloaded" }),
      joiningPage.getByRole("button", { name: "Save password" }).click(),
    ]);

    // The old password no longer signs them in; the new one does.
    await joiningPage.getByLabel("Restaurant code").fill(tenantA.slug);
    await joiningPage.getByLabel("Email").fill(email);
    await joiningPage.getByRole("textbox", { name: "Password", exact: true }).fill(FIRST_PASSWORD);
    await joiningPage.getByRole("button", { name: "Sign in" }).click();
    await expect(joiningPage.getByRole("alert").filter({ hasText: "We couldn't sign you in" })).toBeVisible();
    await signIn(joiningPage, tenantA.slug, email, SECOND_PASSWORD, "/order-entry");
    expect((await mailFor(request, email)).filter((mail) => mail.kind === "STAFF_INVITE").length)
      .toBe(invitesBefore);

    // 6. The administrator deactivates them while their browser is on the kitchen board.
    await joiningPage.goto(`${staffUrl}/kitchen`);
    await expect(joiningPage.getByRole("heading", { level: 1 })).toBeVisible();
    await page.reload();
    await rowFor(page, name).getByRole("button", { name: "Deactivate" }).click();
    const confirm = page.getByRole("dialog");
    await expect(confirm.getByRole("heading", { level: 2 })).toHaveText(`Deactivate ${name}?`);
    await confirm.getByRole("button", { name: "Deactivate" }).click();
    await expect(page.getByRole("status")).toHaveText(`${name} can no longer sign in.`);
    await expect(rowFor(page, name).getByText("Deactivated", { exact: true })).toBeVisible();

    await landsOnSignIn(joiningPage, "/kitchen");
    await joiningPage.getByLabel("Restaurant code").fill(tenantA.slug);
    await joiningPage.getByLabel("Email").fill(email);
    await joiningPage.getByRole("textbox", { name: "Password", exact: true }).fill(SECOND_PASSWORD);
    await joiningPage.getByRole("button", { name: "Sign in" }).click();
    await expect(joiningPage.getByRole("alert").filter({ hasText: "We couldn't sign you in" })).toBeVisible();

    // 7. The administrator cannot remove their own access, and the first invitation link is spent.
    const ownRow = rowFor(page, tenantA.email);
    await expect(ownRow.getByRole("button", { name: "Deactivate" })).toBeDisabled();
    await expect(ownRow.getByText("You can't change your own access")).toBeVisible();

    // The page cannot know a well-formed link is spent until it offers it, so the refusal arrives on submit.
    await joiningPage.goto(inviteLink);
    await expect(joiningPage.getByRole("heading", { level: 1, name: "Set your password" })).toBeVisible();
    await joiningPage.getByLabel("New password").fill("Cook-Third-Password-789!");
    await joiningPage.getByLabel("Confirm password").fill("Cook-Third-Password-789!");
    await joiningPage.getByRole("button", { name: "Set password" }).click();
    await expect(joiningPage.getByRole("alert").filter({ hasText: "This invitation link is invalid" }))
      .toBeVisible();
    await expect(joiningPage.getByLabel("New password")).toBeDisabled();
    await expect(joiningPage.getByRole("button", { name: "Set password" })).toBeDisabled();

    // The token from the mail never reaches a page or an API answer once the page has loaded.
    const token = tokenIn(inviteLink);
    const html = await joiningPage.content();
    expect(html).not.toContain(token);
    await joining.close();
  });


