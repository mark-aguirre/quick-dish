import { expect, test } from "@playwright/test";
import { openPage } from "./helpers";

// Read-only checks of the Data Privacy Act register in the staff console. Recording, verifying and answering a
// request are not driven here: a register row can never be deleted (it is a legal record), so those flows would
// leave permanent data on the production account. The intake form is opened and its client-side validation is
// exercised, but nothing is ever submitted.
test.use({ storageState: "e2e-live/.state/staff.json" });

test.describe("privacy register", () => {
  test.beforeEach(async ({ page }) => {
    await openPage(page, "/privacy", /^privacy$/i);
  });

  test("shows the register with its state and subject filters", async ({ page }) => {
    await expect(page.getByRole("button", { name: "Record a request" })).toBeVisible();
    const options = (name: string) => page.getByRole("combobox", { name, exact: true }).locator("option").allInnerTexts();
    expect(await options("State")).toEqual(["Every state", "Received", "Identity verified", "Fulfilled", "Refused", "Withdrawn"]);
    expect(await options("About")).toEqual(["Anyone", "Diner", "Team member"]);
  });

  test("the intake form lists what can be recorded and can be cancelled", async ({ page }) => {
    await page.getByRole("button", { name: "Record a request" }).click();
    await expect(page.getByRole("heading", { name: "Record a request", level: 2 })).toBeVisible();
    await expect(page.getByLabel("What they asked for")).toBeVisible();
    await expect(page.getByLabel("How it arrived")).toBeVisible();
    await expect(page.getByLabel("Name they gave")).toBeVisible();
    await expect(page.getByLabel(/Where to send the answer/)).toBeVisible();
    await expect(page.getByLabel("What they asked, in your words")).toBeVisible();
    await page.getByRole("button", { name: "Cancel" }).click();
    await expect(page.getByRole("heading", { name: "Record a request", level: 2 })).toHaveCount(0);
  });

  test("the intake form refuses an unusable contact before anything is sent", async ({ page }) => {
    let sent = 0;
    page.on("request", (request) => {
      if (request.method() === "POST" && request.url().includes("/privacy/requests")) sent += 1;
    });
    await page.getByRole("button", { name: "Record a request" }).click();
    await page.getByLabel("Name they gave").fill("E2E validation only");
    await page.getByLabel(/Where to send the answer/).fill("not a contact");
    await page.getByRole("button", { name: "Record the request" }).click();
    await expect(page.locator(".qpv-error")).toBeVisible();
    expect(sent).toBe(0);
    await page.getByRole("button", { name: "Cancel" }).click();
  });
});
