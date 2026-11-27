// Temporary design harness: screenshots the wrapped Categories DOM for review.
import { chromium } from "file:///C:/code_area/Playground/QuickDish/node_modules/.pnpm/playwright@1.65.1/node_modules/playwright/index.mjs";
import { pathToFileURL } from "node:url";
import { resolve } from "node:path";

const here = resolve(import.meta.dirname);
const shots = [
  ["categories-live.view.html", "categories-desktop.png", 1536, 1024],
  ["categories-live.view.html", "categories-tablet.png", 900, 1200],
  ["categories-live.view.html", "categories-mobile.png", 430, 1250],
  ["categories-reorder.view.html", "categories-reorder.png", 900, 520],
  ["categories-form.view.html", "categories-form.png", 900, 760],
];

const browser = await chromium.launch();
for (const [file, out, width, height] of shots) {
  const page = await browser.newPage({ viewport: { width, height }, deviceScaleFactor: 2 });
  await page.goto(pathToFileURL(resolve(here, file)).href);
  await page.waitForTimeout(400);
  await page.screenshot({ path: resolve(here, out) });
  await page.close();
}
await browser.close();
console.log("screenshots written");
