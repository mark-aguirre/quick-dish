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
const CART_ID = "11111111-2222-4333-8444-555555555555";

const ctx = (path?: string[]) => ({ params: Promise.resolve(path === undefined ? {} : { path }) });

function get(cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/carts`, sameOriginInit("GET", cookie));
}

function post(cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/carts`, {
    ...sameOriginInit("POST", cookie, { "content-type": "application/json" }),
    body: JSON.stringify({ clientRequestId: CART_ID }),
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

describe("the held cart proxy route", () => {
  it("lists the carts parked at this restaurant's counters", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ items: [] }));

    const response = await GET(get(), ctx());

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe("/api/staff/v1/held-carts");
  });

  it.each([
    ["parking one", [], "/api/staff/v1/held-carts"],
    ["picking one back up", [CART_ID, "recall"], `/api/staff/v1/held-carts/${CART_ID}/recall`],
    ["throwing one away", [CART_ID, "discard"], `/api/staff/v1/held-carts/${CART_ID}/discard`],
  ])("dispatches %s", async (_name, path, expected) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await POST(post(), ctx(path as string[]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe(expected);
  });

  it("refuses a cook the counter's parked carts before the backend is called", async () => {
    const response = await GET(get(sessionCookies(KITCHEN_PROFILE)), ctx());

    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ["an unknown action", [CART_ID, "reprice"]],
    ["a traversal attempt", ["..", "settings"]],
    ["an id that is not a uuid", ["7", "recall"]],
    ["a path deeper than any act", [CART_ID, "recall", "again"]],
  ])("answers its own 404 for %s and never calls the backend", async (_name, path) => {
    const response = await POST(post(), ctx([...path]));

    expect(response.status).toBe(404);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:not-found", status: 404 });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("answers its own 404 for a read of one cart, which no screen asks for", async () => {
    const response = await GET(get(), ctx([CART_ID]));

    expect(response.status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
