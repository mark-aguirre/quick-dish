// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  CASHIER_PROFILE,
  KITCHEN_PROFILE,
  STAFF_ORIGIN,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  useStaffEnvironment,
} from "../../../../test/session-fixtures";
import { GET, POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const SHIFT_ID = "11111111-2222-4333-8444-555555555555";

const ctx = (path?: string[]) => ({ params: Promise.resolve(path === undefined ? {} : { path }) });

function get(path = "", cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/shifts${path}`, sameOriginInit("GET", cookie));
}

function post(cookie = sessionCookies(CASHIER_PROFILE), body: unknown = { clientRequestId: SHIFT_ID }): Request {
  return new Request(`${STAFF_ORIGIN}/api/shifts`, {
    ...sameOriginInit("POST", cookie, { "content-type": "application/json" }),
    body: JSON.stringify(body),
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

describe("the shift proxy route", () => {
  it.each([
    ["the shift list", undefined, "/api/staff/v1/shifts"],
    ["the open shift", ["current"], "/api/staff/v1/shifts/current"],
    ["one shift", [SHIFT_ID], `/api/staff/v1/shifts/${SHIFT_ID}`],
  ])("reads %s for a cashier", async (_name, path, expected) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await GET(get(), ctx(path as string[] | undefined));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe(expected);
  });

  it.each([
    ["opening a shift", [], "POST", "/api/staff/v1/shifts"],
    ["closing one", [SHIFT_ID, "close"], "POST", `/api/staff/v1/shifts/${SHIFT_ID}/close`],
    ["a drawer movement", [SHIFT_ID, "cash-movements"], "POST", `/api/staff/v1/shifts/${SHIFT_ID}/cash-movements`],
    ["an X-read", [SHIFT_ID, "x-reads"], "POST", `/api/staff/v1/shifts/${SHIFT_ID}/x-reads`],
  ])("dispatches %s", async (_name, path, _method, expected) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await POST(post(), ctx(path as string[]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe(expected);
  });

  it("keeps a variance approval away from the cashier who recorded it", async () => {
    const response = await POST(post(), ctx([SHIFT_ID, "variance-approval"]));

    expect(response.status).toBe(403);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:forbidden" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a cook the drawer before the backend is called", async () => {
    const response = await GET(get("", sessionCookies(KITCHEN_PROFILE)), ctx());

    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ["an unknown collection action", ["reopen"]],
    ["an unknown shift action", [SHIFT_ID, "reopen"]],
    ["a traversal attempt", ["..", "settings"]],
    ["an id that is not a uuid", ["7", "close"]],
  ])("answers its own 404 for %s and never calls the backend", async (_name, path) => {
    const response = await POST(post(), ctx([...path]));

    expect(response.status).toBe(404);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:not-found", status: 404 });
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
