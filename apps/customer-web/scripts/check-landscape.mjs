// Repeatable browser check of the customer menu layout in short (landscape) and portrait viewports.
//
// Run `pnpm --filter @quickdish/customer-web build` first, then `pnpm --filter @quickdish/customer-web check:landscape`.
// It starts a throwaway fake API, runs `next start` against it (so dish photos go through the real
// same-origin image route), drives a headless Edge/Chrome over the DevTools protocol, and fails when a
// viewport leaves too little dish list, hides the restaurant, table or search, or overflows sideways.
// Set CHROME_PATH to use a specific browser.
import { spawn, spawnSync } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import { createRequire } from "node:module";
import { tmpdir } from "node:os";
import { join } from "node:path";

const appDir = join(import.meta.dirname, "..");
const SCENE = "Ab1_-".repeat(6) + "Ab";
const uuid = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const IMAGE_ID = uuid(900);
const ETAG = '"7-0a1b2c3d"';
const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==", "base64");

const dish = (n, withImage) => ({
  id: uuid(n),
  name: `Dish number ${n}`,
  description: "Grilled over charcoal and served with a bright dipping sauce.",
  priceCentavos: 12500 + n * 100,
  currency: "PHP",
  imageUrl: withImage ? `/api/public/v1/tables/${SCENE}/product-images/${IMAGE_ID}` : null,
  modifierGroups: [],
});
const menu = {
  restaurant: { name: "Mang Tomas Grill", slug: "mang-tomas-grill" },
  table: { label: "Table 12" },
  menuVersion: 7,
  categories: ["Best sellers", "Grilled", "Soups", "Drinks"].map((name, c) => ({
    id: uuid(100 + c),
    name,
    products: Array.from({ length: 8 }, (_, i) => dish(c * 10 + i + 1, i % 2 === 0)),
  })),
};

/** [width, height, minimum dish-list height in px, whether the compact header applies] */
const VIEWPORTS = [
  [844, 390, 200, true],
  [667, 375, 190, true],
  [568, 320, 150, true],
  [430, 320, 120, true],
  [390, 844, 400, false],
];

const failures = [];
const check = (condition, message) => {
  if (!condition) failures.push(message);
};

function startFakeApi() {
  const server = createServer((request, response) => {
    if (request.url === `/api/public/v1/tables/${SCENE}/menu`) {
      response.writeHead(200, { "Content-Type": "application/json", ETag: ETAG });
      response.end(JSON.stringify(menu));
    } else if (request.url === `/api/public/v1/tables/${SCENE}/product-images/${IMAGE_ID}`) {
      response.writeHead(200, { "Content-Type": "image/png", "Cache-Control": "public,max-age=31536000,immutable", "X-Content-Type-Options": "nosniff" });
      response.end(PNG);
    } else {
      response.writeHead(404, { "Content-Type": "application/problem+json" });
      response.end("{}");
    }
  });
  return new Promise((resolve) => server.listen(0, "127.0.0.1", () => resolve(server)));
}

function freePort() {
  return new Promise((resolve) => {
    const probe = createServer();
    probe.listen(0, "127.0.0.1", () => {
      const { port } = probe.address();
      probe.close(() => resolve(port));
    });
  });
}

function findBrowser() {
  const candidates = [
    process.env.CHROME_PATH,
    "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
    "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
    "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
    "/usr/bin/google-chrome",
    "/usr/bin/chromium",
    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
  ];
  const found = candidates.find((path) => path && existsSync(path));
  if (!found) throw new Error("No Edge or Chrome found. Set CHROME_PATH.");
  return found;
}

function killTree(child) {
  if (!child || child.exitCode !== null) return;
  if (process.platform === "win32") spawnSync("taskkill", ["/pid", String(child.pid), "/T", "/F"], { stdio: "ignore" });
  else child.kill("SIGKILL");
}

async function waitFor(probe, what, timeoutMs = 30000) {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    try {
      const value = await probe();
      if (value) return value;
    } catch {
      // not ready yet
    }
    if (Date.now() > deadline) throw new Error(`Timed out waiting for ${what}.`);
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
}

class Cdp {
  constructor(socket) {
    this.socket = socket;
    this.nextId = 1;
    this.pending = new Map();
    socket.addEventListener("message", (event) => {
      const message = JSON.parse(event.data);
      const entry = this.pending.get(message.id);
      if (!entry) return;
      this.pending.delete(message.id);
      if (message.error) entry.reject(new Error(message.error.message));
      else entry.resolve(message.result);
    });
  }
  send(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.socket.send(JSON.stringify({ id, method, params }));
    });
  }
  async evaluate(expression) {
    const result = await this.send("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true });
    if (result.exceptionDetails) throw new Error(result.exceptionDetails.exception?.description ?? "Evaluation failed");
    return result.result.value;
  }
}

// Runs in the page and returns plain measurements.
const MEASURE = `(async () => {
  const rect = (el) => { if (!el) return null; const r = el.getBoundingClientRect(); return { top: r.top, bottom: r.bottom, left: r.left, right: r.right, width: r.width, height: r.height }; };
  const visible = (el) => !!el && getComputedStyle(el).display !== "none" && getComputedStyle(el).visibility !== "hidden" && el.getBoundingClientRect().width > 0 && el.getBoundingClientRect().height > 0;
  const list = document.querySelector(".cm-menu__list");
  const before = list.scrollTop;
  list.scrollTop = 150;
  const scrolledTo = list.scrollTop;
  list.scrollTop = before;
  const image = document.querySelector(".cm-dish__image");
  const imageResponse = await fetch(image.getAttribute("src"));
  const offenders = [...document.querySelectorAll(".cm-app *")].filter((el) => { const r = el.getBoundingClientRect(); return r.width > 0 && (r.right > innerWidth + 1 || r.left < -1) && !el.closest(".cm-menu__list, .cm-rail"); }).map((el) => el.className || el.tagName);
  const h1 = document.querySelector("h1");
  const table = document.querySelector(".cm-table");
  const search = document.querySelector(".cm-search__input");
  return {
    innerWidth, innerHeight,
    scrollWidth: document.documentElement.scrollWidth,
    header: rect(document.querySelector(".cm-header")),
    dock: rect(document.querySelector(".cm-dock")),
    list: { ...rect(list), clientHeight: list.clientHeight, scrollHeight: list.scrollHeight, scrolledTo },
    h1: { visible: visible(h1), text: h1.textContent, rect: rect(h1) },
    table: { visible: visible(table), text: table.textContent, rect: rect(table) },
    search: { visible: visible(search), rect: rect(search) },
    context: visible(document.querySelector(".cm-header__context")),
    imageLoaded: image.complete && image.naturalWidth > 0,
    imageStatus: imageResponse.status,
    imageType: imageResponse.headers.get("content-type"),
    imageCache: imageResponse.headers.get("cache-control"),
    imageNosniff: imageResponse.headers.get("x-content-type-options"),
    offenders,
  };
})()`;

async function measure(cdp, width, height) {
  await cdp.send("Emulation.setDeviceMetricsOverride", { width, height, deviceScaleFactor: 2, mobile: true });
  await cdp.send("Page.navigate", { url: pageUrl });
  await waitFor(() => cdp.evaluate(`document.querySelector(".cm-menu__list") !== null && [...document.images].every((i) => i.complete)`), "the menu");
  return cdp.evaluate(MEASURE);
}

let pageUrl = "";

async function main() {
  if (!existsSync(join(appDir, ".next", "BUILD_ID"))) throw new Error("Run `pnpm --filter @quickdish/customer-web build` first.");
  const api = await startFakeApi();
  const appPort = await freePort();
  const profile = mkdtempSync(join(tmpdir(), "qd-landscape-"));
  const nextBin = createRequire(join(appDir, "package.json")).resolve("next/dist/bin/next");
  let app;
  let browser;
  try {
    app = spawn(process.execPath, [nextBin, "start", "-p", String(appPort), "-H", "127.0.0.1"], {
      cwd: appDir,
      env: { ...process.env, NODE_ENV: "production", QUICKDISH_API_BASE_URL: `http://127.0.0.1:${api.address().port}` },
      stdio: "ignore",
    });
    await waitFor(async () => (await fetch(`http://127.0.0.1:${appPort}/manifest.webmanifest`)).ok, "next start");
    pageUrl = `http://127.0.0.1:${appPort}/t/${SCENE}`;

    browser = spawn(findBrowser(), ["--headless=new", "--disable-gpu", "--no-first-run", "--no-default-browser-check", "--remote-debugging-port=0", `--user-data-dir=${profile}`, "about:blank"], { stdio: "ignore" });
    const portFile = join(profile, "DevToolsActivePort");
    const debugPort = await waitFor(() => existsSync(portFile) && readFileSync(portFile, "utf8").split("\n")[0], "the browser");
    const target = await waitFor(async () => {
      const targets = await (await fetch(`http://127.0.0.1:${debugPort}/json/list`)).json();
      return targets.find((entry) => entry.type === "page");
    }, "a page target");
    const socket = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      socket.addEventListener("open", resolve, { once: true });
      socket.addEventListener("error", reject, { once: true });
    });
    const cdp = new Cdp(socket);
    await cdp.send("Page.enable");

    for (const [width, height, minList, compact] of VIEWPORTS) {
      const m = await measure(cdp, width, height);
      const name = `${width}x${height}`;
      console.log(`${name}: header ${Math.round(m.header.height)}px, dock ${Math.round(m.dock.height)}px, dish list ${m.list.clientHeight}px of ${m.list.scrollHeight}px`);
      check(m.scrollWidth <= m.innerWidth, `${name}: page scrolls sideways (${m.scrollWidth} > ${m.innerWidth}).`);
      check(m.offenders.length === 0, `${name}: elements outside the viewport: ${m.offenders.join(", ")}.`);
      check(m.list.clientHeight >= minList, `${name}: dish list is ${m.list.clientHeight}px, expected at least ${minList}px.`);
      check(m.list.scrollHeight > m.list.clientHeight * 1.5, `${name}: dish list does not hold enough rows to scroll (${m.list.scrollHeight} vs ${m.list.clientHeight}).`);
      check(m.list.scrolledTo > 0, `${name}: dish list does not scroll.`);
      check(m.h1.visible && m.h1.text === "Mang Tomas Grill" && m.h1.rect.right <= m.innerWidth, `${name}: restaurant name is not visible.`);
      check(m.table.visible && m.table.text.includes("Table 12") && m.table.rect.right <= m.innerWidth, `${name}: table label is not visible.`);
      check(m.search.visible && m.search.rect.height >= 44 && m.search.rect.bottom <= m.header.bottom + 1, `${name}: search is not visible at 44px or taller.`);
      check(m.dock.bottom <= m.innerHeight + 1 && m.dock.top >= m.header.bottom, `${name}: dock is not inside the viewport below the header.`);
      check(m.header.height + m.dock.height <= (compact ? m.innerHeight * 0.55 : m.innerHeight), `${name}: header and dock take too much height.`);
      check(m.context === !compact, `${name}: "Dine-in menu" line should be ${compact ? "hidden" : "shown"}.`);
      check(m.imageLoaded, `${name}: dish photo did not load through the same-origin image route.`);
      check(m.imageStatus === 200 && m.imageType === "image/png" && m.imageCache === "public,max-age=31536000,immutable" && m.imageNosniff === "nosniff", `${name}: image route headers are wrong.`);
    }
    socket.close();
  } finally {
    killTree(browser);
    killTree(app);
    api.close();
    await new Promise((resolve) => setTimeout(resolve, 500));
    rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
  }
}

try {
  await main();
} catch (error) {
  failures.push(error instanceof Error ? error.message : String(error));
}
if (failures.length > 0) {
  console.error(`Landscape check failed:\n- ${failures.join("\n- ")}`);
  process.exit(1);
}
console.log("Landscape check passed.");
