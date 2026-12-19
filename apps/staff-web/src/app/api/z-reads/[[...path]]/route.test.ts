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
import { GET, POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const Z_READ_ID = "22222222-3333-4444-8555-666666666666";

const ctx = (path?: string[]) => ({ params: Promise.resolve(path === undefined ? {} : { path }) });

function get(cookie = sessionCookies(MANAGER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/z-reads`, sameOriginInit("GET", cookie));
}

function post(cookie = sessionCookies(MANAGER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/z-reads`, {
    ...sameOriginInit("POST", cookie, { "content-type": "application/json" }),
    body: JSON.stringify({ clientRequestId: Z_READ_ID, businessDate: "2026-03-23" }),
  });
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

describe("the Z-read proxy route", () => {
  it("lists the stored reads for a manager", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ items: [], page: 0, size: 5, totalElements: 0, totalPages: 0 }));

    const response = await GET(get(), ctx());

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe("/api/staff/v1/z-reads");
  });

  it("re-reads one stored document by its id", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await GET(get(), ctx([Z_READ_ID]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe(`/api/staff/v1/z-reads/${Z_READ_ID}`);
  });

  it("takes the read that closes a business day", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await POST(post(), ctx([]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe("/api/staff/v1/z-reads");
  });

  it("refuses a cashier the business day before the backend is called", async () => {
    const response = await POST(post(sessionCookies(CASHIER_PROFILE)), ctx([]));

    expect(response.status).toBe(403);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:forbidden" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ["a path below one read", [Z_READ_ID, "void"]],
    ["a traversal attempt", ["..", "settings"]],
  ])("answers its own 404 for %s and never calls the backend", async (_name, path) => {
    const response = await GET(get(), ctx([...path]));

    expect(response.status).toBe(404);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:not-found", status: 404 });
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
