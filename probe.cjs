const { chromium } = require("@playwright/test");
const fs = require("fs");
(async () => {
  const b = await chromium.launch();
  const c = await b.newContext({ storageState: "e2e-live/.state/staff.json" });
  const p = await c.newPage();
  await p.goto("https://quickdish" + "hub.app/kitchen", { waitUntil: "networkidle" });
  await p.waitForTimeout(3000);
  const mine = p.locator("article.qk-ticket").filter({ hasText: /E2E DinerDish (mxw6466b|mxw6677h|mxw69e5p|mxw6bdry)/ });
  const n = await mine.count();
  for (let i = 0; i < n; i++) {
    await mine.first().getByRole("button", { name: /^Complete order / }).click();
    await p.waitForTimeout(8000);
    await p.reload({ waitUntil: "networkidle" });
    await p.waitForTimeout(2000);
  }
  const left = await p.locator("article.qk-ticket").allInnerTexts();
  fs.writeFileSync("probe.out", "completed " + n + " left " + left.length + "\n" + left.join("\n"));
  await b.close();
})().catch((e) => fs.writeFileSync("probe.out", "ERR " + e.message));
