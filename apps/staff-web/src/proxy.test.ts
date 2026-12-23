// @vitest-environment node
import { NextRequest } from "next/server";
import { describe, expect, it } from "vitest";
import { config, proxy } from "./proxy";

function call(path: string, cookie?: string, method = "GET") {
  return proxy(new NextRequest(`https://staff.quickdish.test${path}`, { method, headers: cookie ? { cookie } : {} }));
}

const SIGNED_IN = "qd_staff_session=opaque; qd_staff_refresh=opaque";
const passes = (response: Response) => response.headers.get("x-middleware-next") === "1";

describe("staff proxy", () => {
  it.each(["/", "/menu", "/categories", "/tables", "/orders", "/payments", "/kitchen", "/kitchen/anything"])("sends %s to the sign-in page without a session cookie", (path) => {
    const response = call(path);
    expect(response.status).toBe(307);
    expect(new URL(response.headers.get("location") ?? "").pathname).toBe("/login");
  });

  it.each([
    ["only the profile cookie", "qd_staff_session=opaque"],
    ["only the refresh cookie", "qd_staff_refresh=opaque"],
    ["only the access cookie", "qd_staff_access=opaque"],
    ["empty cookies", "qd_staff_session=; qd_staff_refresh="],
  ])("treats %s as signed out", (_name, cookie) => {
    expect(call("/menu", cookie).status).toBe(307);
  });

  it("lets a request with the session cookies through; the layout verifies them", () => {
    expect(passes(call("/menu", SIGNED_IN))).toBe(true);
    expect(passes(call("/", SIGNED_IN))).toBe(true);
  });

  it("answers 401 JSON, not a redirect, to a BFF call without a session", async () => {
    const response = call("/api/catalog/categories");
    expect(response.status).toBe(401);
    expect(response.headers.get("content-type")).toContain("application/problem+json");
    expect(response.headers.get("cache-control")).toBe("no-store");
    expect(await response.json()).toMatchObject({ status: 401 });
  });

  it.each(["/login", "/signup", "/api/auth/signup", "/api/auth/login", "/api/auth/refresh", "/api/auth/logout"])("leaves %s open so a visitor can sign in or out", (path) => {
    expect(passes(call(path, undefined, path.startsWith("/api") ? "POST" : "GET"))).toBe(true);
  });

  it("does not run for framework assets", () => {
    const matcher = config.matcher as string[];
    expect(matcher).toHaveLength(1);
    const pattern = new RegExp(`^${matcher[0]}$`);
    expect(pattern.test("/menu")).toBe(true);
    expect(pattern.test("/api/kitchen/events")).toBe(true);
    expect(pattern.test("/_next/static/chunk.js")).toBe(false);
    expect(pattern.test("/assets/quickdish/brand/quickdish-mascot.webp")).toBe(false);
    expect(pattern.test("/favicon.ico")).toBe(false);
  });

  it("lets a visitor with no session fetch the sign-in artwork, but nothing else under /auth", () => {
    const pattern = new RegExp(`^${(config.matcher as string[])[0]}$`);
    expect(pattern.test("/auth/hero-counter.png")).toBe(false);
    expect(pattern.test("/auth/quickdish-icon.png")).toBe(false);
    expect(pattern.test("/auth/pattern-butter.png")).toBe(false);
    expect(pattern.test("/auth/tokens")).toBe(true);
    expect(pattern.test("/auth/secret/report.png")).toBe(true);
    expect(pattern.test("/api/auth/login")).toBe(true);
  });
});
