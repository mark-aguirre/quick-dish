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
const SUBJECT_ID = "22222222-2222-4222-8222-222222222222";

const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });

function get(cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/settlements`, sameOriginInit("GET", cookie));
}

function post(cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/settlements`, {
    ...sameOriginInit("POST", cookie, { "content-type": "application/json" }),
    body: JSON.stringify({ clientRequestId: SUBJECT_ID, amountCentavos: 20_000 }),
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

describe("the settlement proxy route", () => {
  it.each([
    ["an order's bill", "orders"],
    ["one share of a split bill", "shares"],
  ])("reads %s", async (_name, kind) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await GET(get(), ctx([kind, SUBJECT_ID]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname)
      .toBe(`/api/staff/v1/settlements/${kind}/${SUBJECT_ID}`);
  });

  it.each([
    ["cash into the drawer", "cash-allocations"],
    ["a hosted checkout for part of the bill", "online-allocations"],
  ])("dispatches %s", async (_name, action) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await POST(post(), ctx(["orders", SUBJECT_ID, action]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname)
      .toBe(`/api/staff/v1/settlements/orders/${SUBJECT_ID}/${action}`);
  });

  it("refuses a cook a bill before the backend is called", async () => {
    const response = await GET(get(sessionCookies(KITCHEN_PROFILE)), ctx(["orders", SUBJECT_ID]));

    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ["a subject kind no screen has", ["tabs", SUBJECT_ID]],
    ["a traversal attempt", ["..", "settings"]],
    ["an id that is not a uuid", ["orders", "7"]],
  ])("answers its own 404 for %s and never calls the backend", async (_name, path) => {
    const response = await GET(get(), ctx([...path]));

    expect(response.status).toBe(404);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:not-found", status: 404 });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("answers its own 404 for an act it has no screen for, such as marking a bill paid", async () => {
    const response = await POST(post(), ctx(["orders", SUBJECT_ID, "mark-paid"]));

    expect(response.status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
