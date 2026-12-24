// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { recordDemoSignIn, resetDemoThrottle } from "../../../../lib/demo-throttle";
import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE, canAccessRoute, homePathFor, isDemoRole, roleHomeFor, routesFor, STAFF_ROUTES } from "../../../../lib/staff-access";
import { demoExperiencesAvailable, demoLoginEnabled, demoLoginSettings, resetDemoConfigWarnings } from "../../../../lib/staff-demo";
import { openStaffSession } from "../../../../lib/staff-session";
import {
  ADMIN_PROFILE,
  CASHIER_PROFILE,
  NEW_REFRESH_TOKEN,
  STAFF_ORIGIN,
  backendProblem,
  backendSession,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  setCookies,
  useStaffEnvironment,
} from "../../../../test/session-fixtures";
import { POST } from "./route";
import { POST as cashierPOST } from "./cashier/route";
import { POST as kitchenPOST } from "./kitchen/route";

const fetchMock = vi.fn<typeof fetch>();

const VISITOR_EMAIL = "demo-visitor@quickdish.test";
const VISITOR_PASSWORD = "a-demo-visitor-password";
const CASHIER_EMAIL = "demo-cashier@quickdish.test";
const CASHIER_PASSWORD = "a-demo-cashier-password";
const KITCHEN_EMAIL = "demo-kitchen@quickdish.test";
const KITCHEN_PASSWORD = "a-demo-kitchen-password";
const DEMO_PROFILE = { ...ADMIN_PROFILE, email: VISITOR_EMAIL, displayName: "Demo visitor", roles: ["DEMO" as const] };
const DEMO_CASHIER_PROFILE = { ...ADMIN_PROFILE, email: CASHIER_EMAIL, displayName: "Demo cashier", roles: ["DEMO" as const, "CASHIER" as const] };
const DEMO_KITCHEN_PROFILE = { ...ADMIN_PROFILE, email: KITCHEN_EMAIL, displayName: "Demo kitchen", roles: ["DEMO" as const, "KITCHEN" as const] };

/** Turns the feature on with a complete, valid configuration of the console visitor. */
function enableDemo(overrides: Record<string, string> = {}): void {
  const values: Record<string, string> = {
    QUICKDISH_DEMO_LOGIN_ENABLED: "true",
    QUICKDISH_DEMO_SLUG: "demo",
    QUICKDISH_DEMO_VISITOR_EMAIL: VISITOR_EMAIL,
    QUICKDISH_DEMO_VISITOR_PASSWORD: VISITOR_PASSWORD,
    ...overrides,
  };
  for (const [name, value] of Object.entries(values)) vi.stubEnv(name, value);
}

/** Adds the two station accounts, which a deployment may configure on top of the console visitor. */
function enableStations(overrides: Record<string, string> = {}): void {
  const values: Record<string, string> = {
    QUICKDISH_DEMO_CASHIER_EMAIL: CASHIER_EMAIL,
    QUICKDISH_DEMO_CASHIER_PASSWORD: CASHIER_PASSWORD,
    QUICKDISH_DEMO_KITCHEN_EMAIL: KITCHEN_EMAIL,
    QUICKDISH_DEMO_KITCHEN_PASSWORD: KITCHEN_PASSWORD,
    ...overrides,
  };
  for (const [name, value] of Object.entries(values)) vi.stubEnv(name, value);
}

function demoRequest(init: Partial<RequestInit> = {}): Request {
  return new Request(`${STAFF_ORIGIN}/api/auth/demo`, { ...sameOriginInit("POST", undefined), ...init });
}

async function problemOf(response: Response): Promise<{ type: string; title: string }> {
  return (await response.json()) as { type: string; title: string };
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  useStaffEnvironment();
  resetDemoThrottle();
  resetDemoConfigWarnings();
  vi.spyOn(console, "warn").mockImplementation(() => undefined);
  vi.spyOn(console, "error").mockImplementation(() => undefined);
  vi.spyOn(console, "info").mockImplementation(() => undefined);
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  vi.restoreAllMocks();
});

describe("demo configuration", () => {
  it("is off unless every variable resolves", () => {
    expect(demoLoginEnabled({} as NodeJS.ProcessEnv)).toBe(false);

    enableDemo();
    expect(demoLoginSettings("admin")).toEqual({ experience: "admin", restaurantSlug: "demo", email: VISITOR_EMAIL, password: VISITOR_PASSWORD, expectedRoles: ["DEMO"] });
  });

  it.each([
    ["the flag is anything but true", { QUICKDISH_DEMO_LOGIN_ENABLED: "TRUE" }],
    ["the flag is 1", { QUICKDISH_DEMO_LOGIN_ENABLED: "1" }],
    ["the visitor email is blank", { QUICKDISH_DEMO_VISITOR_EMAIL: "   " }],
    ["the password is too short", { QUICKDISH_DEMO_VISITOR_PASSWORD: "short" }],
    ["the slug is not a login slug", { QUICKDISH_DEMO_SLUG: "-demo-" }],
  ])("hides the button when %s", (_case, overrides) => {
    enableDemo(overrides);
    expect(demoLoginEnabled()).toBe(false);
  });

  it("names the variable it refused, never its value", () => {
    const warn = vi.mocked(console.warn);
    enableDemo({ QUICKDISH_DEMO_VISITOR_PASSWORD: "short" });

    expect(demoLoginEnabled()).toBe(false);
    expect(demoLoginEnabled()).toBe(false);

    expect(warn).toHaveBeenCalledTimes(1);
    expect(warn.mock.calls[0][0]).toContain("QUICKDISH_DEMO_VISITOR_PASSWORD");
    expect(warn.mock.calls[0][0]).not.toContain("short");
  });

  it("defaults the tenant to the demo restaurant and lowercases what it is given", () => {
    enableDemo({ QUICKDISH_DEMO_SLUG: "  Casa-Verde  " });
    expect(demoLoginSettings("admin")?.restaurantSlug).toBe("casa-verde");

    vi.stubEnv("QUICKDISH_DEMO_SLUG", "");
    expect(demoLoginSettings("admin")?.restaurantSlug).toBe("demo");
  });

  it("reads each experience from its own pair of variables, and names the roles its session must hold", () => {
    enableDemo();
    enableStations();

    expect(demoLoginSettings("cashier")).toEqual({ experience: "cashier", restaurantSlug: "demo", email: CASHIER_EMAIL, password: CASHIER_PASSWORD, expectedRoles: ["DEMO", "CASHIER"] });
    expect(demoLoginSettings("kitchen")).toEqual({ experience: "kitchen", restaurantSlug: "demo", email: KITCHEN_EMAIL, password: KITCHEN_PASSWORD, expectedRoles: ["DEMO", "KITCHEN"] });
  });

  it("offers the configured experiences in display order and resolves each one on its own", () => {
    enableDemo();
    enableStations();
    expect(demoExperiencesAvailable()).toEqual(["admin", "cashier", "kitchen"]);

    // One unusable account leaves the others working: the choice it would have rendered simply never appears.
    vi.stubEnv("QUICKDISH_DEMO_CASHIER_PASSWORD", "short");
    expect(demoExperiencesAvailable()).toEqual(["admin", "kitchen"]);
    expect(demoLoginSettings("cashier")).toBeNull();
    expect(demoLoginEnabled()).toBe(true);
  });

  it("keeps a deployment that configured only the console visitor exactly as it was", () => {
    enableDemo();

    expect(demoExperiencesAvailable()).toEqual(["admin"]);
    expect(demoLoginEnabled()).toBe(true);
    // A station nobody started configuring is a deployment choice, not a mistake, so it costs no log line.
    expect(vi.mocked(console.warn)).not.toHaveBeenCalled();
  });

  it("names each half-configured station once, by variable and never by value", () => {
    const warn = vi.mocked(console.warn);
    enableDemo();
    enableStations({ QUICKDISH_DEMO_CASHIER_PASSWORD: "short", QUICKDISH_DEMO_KITCHEN_EMAIL: "   " });

    expect(demoExperiencesAvailable()).toEqual(["admin"]);
    expect(demoExperiencesAvailable()).toEqual(["admin"]);

    const named = warn.mock.calls.map((call) => String(call[0]));
    expect(named).toHaveLength(2);
    expect(named.join(" ")).toContain("QUICKDISH_DEMO_CASHIER_PASSWORD");
    expect(named.join(" ")).toContain("QUICKDISH_DEMO_KITCHEN_EMAIL");
    for (const line of named) expect(line).not.toContain("short");
  });
});

describe("POST /api/auth/demo", () => {
  it("signs the visitor in with server-held values and answers with cookies only", async () => {
    enableDemo();
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ profile: DEMO_PROFILE })));

    const response = await POST(demoRequest());

    expect(response.status).toBe(204);
    expect(await response.text()).toBe("");
    const set = setCookies(response);
    expect(Object.keys(set).sort()).toEqual(["qd_staff_access", "qd_staff_refresh", "qd_staff_session"]);
    expect(set.qd_staff_refresh).toContain(NEW_REFRESH_TOKEN);
    for (const header of Object.values(set)) expect(header).toMatch(/HttpOnly/i);
    const sealed = decodeURIComponent(set.qd_staff_session.split(";")[0].split("=")[1]);
    expect(openStaffSession(sealed)).toMatchObject({ restaurantSlug: "demo", profile: DEMO_PROFILE });
  });

  it("sends the configured slug, email and password, and takes nothing from the request", async () => {
    enableDemo();
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ profile: DEMO_PROFILE })));

    await POST(demoRequest({ body: JSON.stringify({ restaurantSlug: "casa-verde", email: "owner@casa-verde.test", password: "hunter2" }), headers: { ...sameOriginInit("POST", undefined).headers as Record<string, string>, "content-type": "application/json" } }));

    const [, init] = fetchMock.mock.calls[0];
    expect(JSON.parse(String(init?.body))).toEqual({ restaurantSlug: "demo", email: VISITOR_EMAIL, password: VISITOR_PASSWORD });
  });

  it("answers 404 when the demo is off, so the feature does not advertise itself", async () => {
    const response = await POST(demoRequest());

    expect(response.status).toBe(404);
    expect((await problemOf(response)).type).toBe("urn:quickdish:problem:not-found");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a cross-origin call before reading any configuration", async () => {
    enableDemo();

    const response = await POST(new Request(`${STAFF_ORIGIN}/api/auth/demo`, { method: "POST", headers: { host: "staff.quickdish.test", origin: "https://evil.test", "sec-fetch-site": "cross-site" } }));

    expect(response.status).toBe(403);
    expect((await problemOf(response)).type).toBe("urn:quickdish:problem:origin-not-allowed");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("answers 503 when the demo account cannot sign in, and never leaks why to the visitor", async () => {
    enableDemo();
    fetchMock.mockResolvedValueOnce(backendProblem(401, "Invalid credentials"));

    const response = await POST(demoRequest());

    expect(response.status).toBe(503);
    const problem = await problemOf(response);
    expect(problem.type).toBe("urn:quickdish:problem:demo-unavailable");
    expect(problem.title).toBe("The demo isn't available right now.");
    expect(vi.mocked(console.error)).toHaveBeenCalledOnce();
  });

  it("refuses a session whose roles are not exactly DEMO, and ends it upstream", async () => {
    enableDemo();
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ profile: ADMIN_PROFILE })));
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));

    const response = await POST(demoRequest());

    expect(response.status).toBe(503);
    expect(Object.keys(setCookies(response))).toEqual([]);
    expect(String(fetchMock.mock.calls[1][0])).toContain("/api/staff/v1/auth/logout");
    expect(vi.mocked(console.error)).toHaveBeenCalledOnce();
  });

  it("refuses a session that holds DEMO alongside a writing role", async () => {
    enableDemo();
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ profile: { ...ADMIN_PROFILE, roles: ["DEMO", "ADMIN"] } })));
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));

    expect((await POST(demoRequest())).status).toBe(503);
  });

  it("refuses a station session on the console route, because each route expects its own exact role set", async () => {
    enableDemo();
    enableStations();
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ profile: DEMO_CASHIER_PROFILE })));
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));

    const response = await POST(demoRequest());

    expect(response.status).toBe(503);
    expect(Object.keys(setCookies(response))).toEqual([]);
    expect(String(fetchMock.mock.calls[1][0])).toContain("/api/staff/v1/auth/logout");
  });

  it("limits sign-ins per address and says when to come back", async () => {
    enableDemo();
    // A fresh Response per call: a body can only be read once, and each sign-in reads its own.
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse(backendSession({ profile: DEMO_PROFILE }))));
    const fromOneAddress = () => POST(demoRequest({ headers: { ...sameOriginInit("POST", undefined).headers as Record<string, string>, "x-forwarded-for": "203.0.113.7" } }));

    for (let attempt = 0; attempt < 10; attempt += 1) expect((await fromOneAddress()).status).toBe(204);

    const refused = await fromOneAddress();
    expect(refused.status).toBe(429);
    expect((await problemOf(refused)).type).toBe("urn:quickdish:problem:too-many-attempts");
    expect(Number(refused.headers.get("Retry-After"))).toBeGreaterThan(0);
    // Another address still gets its own allowance.
    expect((await POST(demoRequest({ headers: { ...sameOriginInit("POST", undefined).headers as Record<string, string>, "x-forwarded-for": "198.51.100.4" } }))).status).toBe(204);
  });
});

describe("the station demo routes", () => {
  function stationRequest(path: string): Request {
    return new Request(`${STAFF_ORIGIN}${path}`, sameOriginInit("POST", undefined));
  }

  it.each([
    ["cashier", "/api/auth/demo/cashier", CASHIER_EMAIL, CASHIER_PASSWORD, DEMO_CASHIER_PROFILE],
    ["kitchen", "/api/auth/demo/kitchen", KITCHEN_EMAIL, KITCHEN_PASSWORD, DEMO_KITCHEN_PROFILE],
  ] as const)("signs the %s visitor in with that experience's own server-held account", async (experience, path, email, password, profile) => {
    enableDemo();
    enableStations();
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ profile })));

    const handler = experience === "cashier" ? cashierPOST : kitchenPOST;
    const response = await handler(stationRequest(path));

    expect(response.status).toBe(204);
    expect(JSON.parse(String(fetchMock.mock.calls[0][1]?.body))).toEqual({ restaurantSlug: "demo", email, password });
    const sealed = decodeURIComponent(setCookies(response).qd_staff_session.split(";")[0].split("=")[1]);
    expect(openStaffSession(sealed)).toMatchObject({ restaurantSlug: "demo", profile });
  });

  it("refuses the console visitor on a station route, and ends that session upstream", async () => {
    enableDemo();
    enableStations();
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ profile: DEMO_PROFILE })));
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));

    const response = await cashierPOST(stationRequest("/api/auth/demo/cashier"));

    expect(response.status).toBe(503);
    expect((await problemOf(response)).type).toBe("urn:quickdish:problem:demo-unavailable");
    expect(Object.keys(setCookies(response))).toEqual([]);
    expect(String(fetchMock.mock.calls[1][0])).toContain("/api/staff/v1/auth/logout");
  });

  it("refuses the other station's visitor too, so the two accounts cannot be swapped by mistake", async () => {
    enableDemo();
    enableStations();
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ profile: DEMO_KITCHEN_PROFILE })));
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));

    expect((await cashierPOST(stationRequest("/api/auth/demo/cashier"))).status).toBe(503);
  });

  it.each([
    ["cashier", "/api/auth/demo/cashier"],
    ["kitchen", "/api/auth/demo/kitchen"],
  ] as const)("answers 404 on the %s route when that experience is not configured", async (experience, path) => {
    // Only the console visitor is configured, which is every deployment that predates the chooser.
    enableDemo();
    const handler = experience === "cashier" ? cashierPOST : kitchenPOST;

    const response = await handler(stationRequest(path));

    expect(response.status).toBe(404);
    expect((await problemOf(response)).type).toBe("urn:quickdish:problem:not-found");
    expect(fetchMock).not.toHaveBeenCalled();
  });
});

describe("the per-address window", () => {
  it("counts a refused attempt once and reopens when the window ends", () => {
    const start = 1_700_000_000_000;
    for (let attempt = 0; attempt < 10; attempt += 1) expect(recordDemoSignIn("203.0.113.9", start).allowed).toBe(true);

    const blocked = recordDemoSignIn("203.0.113.9", start);
    expect(blocked.allowed).toBe(false);
    expect(blocked.retryAfterSeconds).toBe(15 * 60);
    // Retrying does not extend the block.
    expect(recordDemoSignIn("203.0.113.9", start + 60_000).retryAfterSeconds).toBe(14 * 60);

    expect(recordDemoSignIn("203.0.113.9", start + 15 * 60 * 1000).allowed).toBe(true);
  });

  it("keys on a digest, so the address itself is never held", () => {
    const { key } = recordDemoSignIn("203.0.113.9");
    expect(key).toMatch(/^[0-9a-f]{32}$/);
    expect(key).not.toContain("203");
  });
});

describe("the BFF write gate", () => {
  const CATEGORIES = `${STAFF_ORIGIN}/api/catalog/categories`;

  async function backendProxy() {
    vi.resetModules();
    return (await import("../../../../lib/backend-proxy")).backendProxy;
  }

  it("refuses every non-GET operation for a demo session, before the request leaves this origin", async () => {
    const proxy = await backendProxy();
    const cookie = sessionCookies(DEMO_PROFILE);

    for (const operation of ["createCategory", "updateCategory", "deleteCategory", "setProductAvailability", "requestManagerOverride"] as const) {
      const response = await proxy(new Request(CATEGORIES, { ...sameOriginInit("POST", cookie, { "content-type": "application/json" }), body: "{}" }), operation);
      expect(response.status, operation).toBe(403);
      const problem = (await response.json()) as { type: string; title: string };
      expect(problem.type, operation).toBe(`urn:quickdish:problem:${DEMO_READ_ONLY_CODE}`);
      expect(problem.title, operation).toBe(DEMO_READ_ONLY_MESSAGE);
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses them for a station demo session too, because the gate keys on the role and not on the station", async () => {
    const proxy = await backendProxy();
    // A cashier may create an order; a demo cashier may not, and the refusal happens before the request leaves.
    const cookie = sessionCookies(DEMO_CASHIER_PROFILE);

    for (const operation of ["createStaffOrder", "openShift", "createCategory"] as const) {
      const response = await proxy(new Request(CATEGORIES, { ...sameOriginInit("POST", cookie, { "content-type": "application/json" }), body: "{}" }), operation);
      expect(response.status, operation).toBe(403);
      expect(((await response.json()) as { type: string }).type, operation).toBe(`urn:quickdish:problem:${DEMO_READ_ONLY_CODE}`);
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("lets a demo session read an operation its roles list does not name", async () => {
    const proxy = await backendProxy();
    // `listPromotions` names ADMIN and MANAGER only. The demo reads it anyway and the API decides: adding
    // "DEMO" to sixty roles lists is what would drift, so the method is the rule here.
    fetchMock.mockImplementation(() => Promise.resolve(jsonResponse({ items: [] })));

    const response = await proxy(new Request(`${STAFF_ORIGIN}/api/promotions`, sameOriginInit("GET", sessionCookies(DEMO_PROFILE))), "listPromotions");

    expect(response.status).toBe(200);
    expect(String(fetchMock.mock.calls[0][0])).toContain("/api/staff/v1/promotions");
  });

  it("still refuses a role that genuinely lacks the operation", async () => {
    const proxy = await backendProxy();

    const response = await proxy(new Request(`${STAFF_ORIGIN}/api/promotions`, sameOriginInit("GET", sessionCookies(CASHIER_PROFILE))), "listPromotions");

    expect(response.status).toBe(403);
    expect(((await response.json()) as { type: string }).type).toBe("urn:quickdish:problem:forbidden");
    expect(fetchMock).not.toHaveBeenCalled();
  });
});

describe("what a demo session may open", () => {
  it("reaches every console area, including ones added later", () => {
    expect(routesFor(["DEMO"]).map((route) => route.id)).toEqual(STAFF_ROUTES.map((route) => route.id));
    for (const route of STAFF_ROUTES) expect(canAccessRoute(["DEMO"], route.id), route.id).toBe(true);
  });

  it("lands inside the console shell rather than on the sidebar-less launcher", () => {
    expect(homePathFor(["DEMO"])).toBe("/orders");
    expect(roleHomeFor(["DEMO"])).toBeNull();
  });

  it("lands a station visitor on the very launcher that station's staff start their shift on", () => {
    expect(homePathFor(["DEMO", "CASHIER"])).toBe("/home");
    expect(roleHomeFor(["DEMO", "CASHIER"])).toBe("cashier");
    expect(homePathFor(["DEMO", "KITCHEN"])).toBe("/home");
    expect(roleHomeFor(["DEMO", "KITCHEN"])).toBe("kitchen");
    // Still every area: the second role picks the first screen, it does not narrow what may be read.
    expect(routesFor(["DEMO", "KITCHEN"]).map((route) => route.id)).toEqual(STAFF_ROUTES.map((route) => route.id));
    expect(isDemoRole(["DEMO", "CASHIER"])).toBe(true);
  });

  it("leaves every other role's access exactly as it was", () => {
    expect(routesFor(["ADMIN"])).toHaveLength(STAFF_ROUTES.length - 1);
    expect(routesFor(["CASHIER"]).map((route) => route.id)).toEqual(["home", "order-entry", "shift", "orders", "tabs", "discounts", "payments"]);
    expect(homePathFor(["CASHIER"])).toBe("/home");
    expect(roleHomeFor(["CASHIER"])).toBe("cashier");
    expect(isDemoRole(["ADMIN", "MANAGER", "CASHIER", "KITCHEN"])).toBe(false);
  });

  it("names one refusal and one sentence for it", () => {
    expect(DEMO_READ_ONLY_CODE).toBe("demo-read-only");
    expect(DEMO_READ_ONLY_MESSAGE).toBe("Demo is read-only. Create a restaurant account to make changes.");
  });
});
