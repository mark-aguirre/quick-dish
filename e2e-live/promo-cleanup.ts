import { expect, test, type Browser, type Page } from "@playwright/test";
import { openPage } from "./helpers";

export const filterButton = (page: Page, name: string) =>
  page.getByRole("group", { name: "Filter promotions" }).getByRole("button", { name });
/**
 * Selects a status filter and waits until it is applied. A click made before the page hydrates is lost
 * (the list stays on Active), so re-click until the button reports pressed and the list has finished loading.
 */
export async function showStatus(page: Page, name: string) {
  await expect(async () => {
    const button = filterButton(page, name);
    if ((await button.getAttribute("aria-pressed")) !== "true") await button.click();
    await expect(button).toHaveAttribute("aria-pressed", "true", { timeout: 2_000 });
  }).toPass({ timeout: 30_000 });
  await expect(page.getByText(/^Loading promotions/)).toHaveCount(0, { timeout: 30_000 });
}

/**
 * Archives every promotion whose name starts with "E2E " (any status), so no E2E promotion can reach a diner.
 * The product has no hard delete: an archived published promotion moves to Ended, and an archived draft stays
 * listed under Draft with the label "Archived" and no actions left.
 */
export async function archiveE2EPromotions(browser: Browser, baseURL: string | undefined): Promise<void> {
  const ctx = await browser.newContext({ storageState: "e2e-live/.state/staff.json", baseURL });
  const page = await ctx.newPage();
  test.setTimeout(600_000);
  try {
    await openPage(page, "/promotions", /^promotions$/i);
    for (const status of ["Draft", "Scheduled", "Paused", "Active"]) {
      await filterButton(page, status).click();
      for (let i = 0; i < 60; i++) {
        // The list shows "Loading promotions..." after a filter change; wait for it to finish before looking.
        await expect(page.getByText(/^Loading promotions/)).toHaveCount(0, { timeout: 30_000 });
        await page.waitForTimeout(800);
        const archive = page.getByRole("button", { name: /^Archive E2E / }).first();
        if (!(await archive.isVisible().catch(() => false))) break;
        const label = await archive.getAttribute("aria-label");
        await archive.click();
        await page.getByRole("dialog", { name: /^Archive / }).getByRole("button", { name: "Archive promotion" }).click();
        await expect(page.getByRole("dialog", { name: /^Archive / })).toHaveCount(0);
        await expect(page.getByRole("button", { name: label!, exact: true })).toHaveCount(0, { timeout: 30_000 });
      }
    }
  } finally {
    await ctx.close();
  }
}

/**
 * Returns the row for `name` once it is on screen, clicking "Load more promotions" as needed.
 * Archived E2E drafts stay listed under Draft, so the paginated list may hold the row on a later page.
 */
export async function revealPromotion(page: Page, name: string) {
  const row = page.getByText(name, { exact: true }).first();
  const more = page.getByRole("button", { name: "Load more promotions" });
  await expect(async () => {
    if (!(await row.isVisible()) && (await more.isVisible())) await more.click();
    await expect(row).toBeVisible({ timeout: 2_000 });
  }).toPass({ timeout: 60_000 });
  return row;
}
