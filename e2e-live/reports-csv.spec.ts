import { expect, test, type Page } from "@playwright/test";
import { openPage } from "./helpers";

// Read-only: each report export starts a CSV download whose first line is the expected header.
test.use({ storageState: "e2e-live/.state/staff.json", acceptDownloads: true });

const exports: { button: string; file: RegExp; header: RegExp }[] = [
  { button: "Download sales CSV", file: /^quickdish-sales-.*\.csv$/, header: /^Date,Paid orders,Gross sales,/ },
  { button: "Download breakdown CSV", file: /^quickdish-sales-by-.*\.csv$/, header: /^Item,Paid orders,Quantity,/ },
  { button: "Download payments CSV", file: /^quickdish-payments-.*\.csv$/, header: /^Section,Key,Count,Amount,/ },
  { button: "Download statutory CSV", file: /^quickdish-statutory-discounts-.*\.csv$/, header: /^Section,Claim type,Status,Claims,/ },
];

async function downloadText(page: Page, button: string) {
  const control = page.getByRole("link", { name: button }).or(page.getByRole("button", { name: button })).first();
  const [download] = await Promise.all([page.waitForEvent("download", { timeout: 45_000 }), control.click()]);
  let text = "";
  for await (const chunk of await download.createReadStream()) text += chunk;
  return { name: download.suggestedFilename(), text: text.replace(/^\uFEFF/, "") };
}

test.describe("reports CSV downloads", () => {
  for (const e of exports) {
    test(`${e.button} starts a download with a CSV header`, async ({ page }) => {
      await openPage(page, "/reports", /your reports/i);
      await page.getByRole("button", { name: "Last 7 days", exact: true }).click();
      await expect(page.getByRole("heading", { name: "Daily sales" })).toBeVisible();
      const { name, text } = await downloadText(page, e.button);
      expect(name).toMatch(e.file);
      expect(text.split(/\r?\n/)[0]).toMatch(e.header);
    });
  }

  test("the export link follows the selected range", async ({ page }) => {
    await openPage(page, "/reports", /your reports/i);
    await page.getByRole("button", { name: "Today", exact: true }).click();
    const link = page.getByRole("link", { name: "Download sales CSV" });
    const today = await link.getAttribute("href");
    expect(today).toMatch(/\/api\/reports\/sales\/export\.csv\?from=\d{4}-\d{2}-\d{2}&to=\d{4}-\d{2}-\d{2}/);
    await page.getByRole("button", { name: "Last 7 days", exact: true }).click();
    await expect(link).not.toHaveAttribute("href", today!);
  });
});
