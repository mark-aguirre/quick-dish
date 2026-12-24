// @vitest-environment node
import { readdirSync, readFileSync } from "node:fs";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

const SRC = join(dirname(fileURLToPath(import.meta.url)), "..");
const SERVER_ONLY = ["lib/backend-proxy", "lib/staff-session", "lib/staff-auth", "lib/staff-env", "lib/staff-guard", "lib/session-refresh", "lib/request-guards", "lib/staff-demo", "lib/demo-throttle"];

/**
 * The one approved use of browser storage. Kitchen preferences (sound, volume, auto-print, paper size, the
 * station filter) and the printed-ticket list are facts about a single tablet, not session or tenant data:
 * nothing identifying is written, nothing read from here is trusted by the server, and a cleared store only
 * costs the device its defaults. Everything else still fails this check, so the next use needs its own review.
 *
 * The owner onboarding tour stores one "done" flag per staff user id (an opaque UUID, no name, email or token).
 * The server never reads it, and a cleared store only shows the tour once more.
 */
const BROWSER_STORAGE_ALLOWED = [
  "features/kitchen/kitchen-prefs.ts",
  "features/onboarding/owner-tour.ts",
  // The locked flag is the string "true" under one key, so a reload at a locked terminal comes back locked. The
  // session itself stays in the sealed cookie, the server never reads this flag, and clearing it only shows an
  // unlocked screen that the next request still has to authenticate.
  "features/home/LockScreenButton.tsx",
  // The counter's cart, in sessionStorage so a tab that crashed mid-order comes back with the lines the cashier
  // keyed rather than an empty screen. It holds product ids, quantities and notes — no name, no token, no price
  // the server honours: every cart is re-priced by the API, which is where an order's amounts come from.
  "features/order-entry/order-entry-view.ts",
  "features/order-entry/OrderEntryWorkspace.tsx",
  // The queued offline acts live in IndexedDB, not in either web storage; this file names the two only to say so.
  "features/offline/offline-store.ts",
  // The roll width this browser's printer takes, so a paired device keeps printing 58 mm after a reload. It is a
  // device preference, read only when building bytes for that device.
  "features/printing/device-transport.ts",
];

function sourceFiles(directory: string): string[] {
  return readdirSync(directory, { withFileTypes: true }).flatMap((entry) => {
    const path = join(directory, entry.name);
    if (entry.isDirectory()) return sourceFiles(path);
    return /\.(ts|tsx)$/.test(entry.name) && !/\.test\.(ts|tsx)$/.test(entry.name) ? [path] : [];
  });
}

const files = sourceFiles(SRC).map((path) => ({ name: relative(SRC, path).replaceAll("\\", "/"), text: readFileSync(path, "utf8") }));
const isClient = (text: string) => /^\s*(?:\/\*[\s\S]*?\*\/\s*|\/\/.*\n\s*)*["']use client["']/.test(text);

describe("server-only code stays out of the browser bundle", () => {
  it("finds the client components this check protects", () => {
    expect(files.filter((file) => isClient(file.text)).map((file) => file.name)).toEqual(expect.arrayContaining(["components/LoginForm.tsx", "components/UserMenu.tsx", "components/PrimaryNav.tsx"]));
  });

  it("keeps client components from importing session, proxy, auth, environment or generated API client code", () => {
    for (const file of files.filter((candidate) => isClient(candidate.text))) {
      const imports = [...file.text.matchAll(/import\s+(type\s+)?[\s\S]*?from\s+["']([^"']+)["']/g)].map((match) => ({ typeOnly: Boolean(match[1]), specifier: match[2] }));
      for (const { typeOnly, specifier } of imports) {
        expect(SERVER_ONLY.some((name) => specifier.includes(name)), `${file.name} imports ${specifier}`).toBe(false);
        if (!typeOnly) expect(specifier.startsWith("@quickdish/api-client"), `${file.name} imports ${specifier}`).toBe(false);
        expect(specifier, `${file.name} imports ${specifier}`).not.toBe("next/headers");
        expect(specifier, `${file.name} imports ${specifier}`).not.toMatch(/^node:/);
      }
    }
  });

  it("imports the generated API client only from server modules", () => {
    // `[^;]` keeps the match inside one statement, so an earlier value import cannot be read together with a
    // later type-only import of the generated client.
    const importers = files.filter((file) => /^import\s+(?!type\b)[^;]*?from\s+["']@quickdish\/api-client/m.test(file.text)).map((file) => file.name);
    expect(importers.sort()).toEqual(["lib/backend-proxy.ts", "lib/request-guards.ts", "lib/staff-auth.ts"]);
  });

  it("exposes no secret through NEXT_PUBLIC_ variables", () => {
    for (const file of files) expect(file.text, file.name).not.toMatch(/NEXT_PUBLIC_/);
  });

  it("decodes no JWT in application code", () => {
    for (const file of files) {
      expect(file.text, file.name).not.toMatch(/atob\(|jwt-decode|jose|split\(["']\.["']\)\[1\]/);
    }
  });

  it("never persists anything in browser storage", () => {
    for (const file of files.filter((file) => !BROWSER_STORAGE_ALLOWED.includes(file.name))) {
      expect(file.text, file.name).not.toMatch(/localStorage|sessionStorage|document\.cookie/);
    }
  });
});
