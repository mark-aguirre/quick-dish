// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  CASHIER_PROFILE,
  MANAGER_PROFILE,
  STAFF_ORIGIN,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  useStaffEnvironment,
} from "../../../../test/session-fixtures";
import { GET } from "./route";

const fetchMock = vi.fn<typeof fetch>();

const ctx = (path?: string[]) => ({ params: Promise.resolve(path === undefined ? {} : { path }) });

function req(query = "?from=2026-03-01&to=2026-03-15", cookie = sessionCookies()): Request {
  return new Request(`${STAFF_ORIGIN}/api/audit${query}`, sameOriginInit("GET", cookie));
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  useStaffEnvironment();
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("the audit proxy route", () => {
  it("reads the trail for an administrator, carrying the window and the filters", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ items: [], page: 0, size: 25, totalElements: 0, totalPages: 0 }));

    const response = await GET(req("?from=2026-03-01&to=2026-03-15&category=MONEY&page=0&size=25"), ctx());

    expect(response.status).toBe(200);
    const url = new URL(String(fetchMock.mock.calls[0]![0]));
    expect(url.pathname).toBe("/api/staff/v1/audit-events");
    expect(url.searchParams.get("from")).toBe("2026-03-01");
    expect(url.searchParams.get("category")).toBe("MONEY");
    expect(response.headers.get("Cache-Control")).toBe("no-store");
  });

  it("reads the trail for a manager too", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ items: [], page: 0, size: 25, totalElements: 0, totalPages: 0 }));

    const response = await GET(req(undefined, sessionCookies(MANAGER_PROFILE)), ctx([]));

    expect(response.status).toBe(200);
  });

  it("refuses a cashier before the backend is called", async () => {
    const response = await GET(req(undefined, sessionCookies(CASHIER_PROFILE)), ctx());

    expect(response.status).toBe(403);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:forbidden" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([["one segment deeper", ["events"]], ["a traversal attempt", ["..", "settings"]]])(
    "answers its own 404 for %s and never calls the backend", async (_name, path) => {
      const response = await GET(req(), ctx([...path]));

      expect(response.status).toBe(404);
      expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:not-found", status: 404 });
      expect(fetchMock).not.toHaveBeenCalled();
    });

  it("forwards the API's own refusal of an impossible window", async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({
      type: "urn:quickdish:problem:audit-range-invalid",
      title: "The window is too wide.",
      status: 400,
      detail: "internal detail",
      requestId: "backend-req-1",
    }), { status: 400, headers: { "Content-Type": "application/problem+json" } }));

    const response = await GET(req("?from=2020-01-01&to=2026-03-15"), ctx());

    expect(response.status).toBe(400);
    const problem = await response.json() as { type: string };
    expect(problem.type).toBe("urn:quickdish:problem:audit-range-invalid");
    expect(JSON.stringify(problem)).not.toContain("internal detail");
  });
});
