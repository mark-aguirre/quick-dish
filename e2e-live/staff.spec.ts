import { expect, test, type Page } from "@playwright/test";
import { openPage } from "./helpers";

// Read-only. Inviting staff, sending a password reset, changing roles and deactivating all send real email,
// so by user decision those actions are never triggered here: the invite dialog is opened and cancelled.
test.use({ storageState: "e2e-live/.state/staff.json" });

const openStaff = (page: Page) => openPage(page, "/staff", /^staff$/i);

test.describe("staff (read-only)", () => {
  test("lists the signed-in administrator with roles, status and actions", async ({ page }) => {
    await openStaff(page);
    await expect(page.getByText(/Invite your team/)).toBeVisible();
    const me = page.getByRole("main").getByRole("listitem").filter({ hasText: process.env.LIVE_EMAIL ?? "" });
    await expect(me).toContainText("Administrator");
    await expect(me).toContainText("Active");
    // Own-account role change and deactivation are disabled; nothing here is clicked (they would send email).
    await expect(me.getByRole("button", { name: "Change roles" })).toBeDisabled();
    await expect(me.getByRole("button", { name: "Deactivate" })).toBeDisabled();
    await expect(me.getByRole("button", { name: "Send password reset" })).toBeVisible();
    await expect(me).toContainText("You can't change your own access");
  });

  test("invite dialog shows email, name and role fields, and Cancel closes it without sending", async ({ page }) => {
    await openStaff(page);
    await page.getByRole("button", { name: "Invite staff" }).click();
    const dialog = page.getByRole("dialog", { name: "Invite staff" });
    await expect(dialog).toBeVisible();
    await expect(dialog.getByText(/email with a link to set their own password/)).toBeVisible();
    await expect(dialog.getByRole("textbox", { name: "Email" })).toBeVisible();
    await expect(dialog.getByRole("textbox", { name: "Name" })).toBeVisible();
    await expect(dialog.getByRole("checkbox", { name: /^Administrator/ })).toBeVisible();
    await expect(dialog.getByRole("checkbox", { name: /^Kitchen staff/ })).toBeVisible();
    await expect(dialog.getByRole("button", { name: "Send invite" })).toBeVisible();
    await dialog.getByRole("textbox", { name: "Email" }).fill("e2e-never-sent@example.invalid");
    await dialog.getByRole("checkbox", { name: /^Kitchen staff/ }).check();
    await dialog.getByRole("button", { name: "Cancel" }).click();
    await expect(dialog).toBeHidden();
    await expect(page.getByText("e2e-never-sent@example.invalid")).toHaveCount(0);
  });
});
