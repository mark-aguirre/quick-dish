// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  CASHIER_PROFILE,
  KITCHEN_PROFILE,
  MANAGER_PROFILE,
  STAFF_ORIGIN,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  useStaffEnvironment,
} from "../../../../test/session-fixtures";
import { GET, POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();

const ctx = (path?: string[]) => ({ params: Promise.resolve(path === undefined ? {} : { path }) });

function get(cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/offline`, sameOriginInit("GET", cookie));
}

function post(cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/offline`, {
    ...sameOriginInit("POST", cookie, { "content-type": "application/json" }),
    body: JSON.stringify({ registerId: "44444444-5555-4666-8777-888888888888", snapshotVersion: 3, commands: [] }),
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

describe("the offline proxy route", () => {
  it("loads the stored catalog for the counter that will trade from it", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ version: 3 }));

    const response = await GET(get(), ctx(["catalog-snapshot"]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname)
      .toBe("/api/staff/v1/offline/catalog-snapshot");
  });

  it("replays what one terminal queued", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ results: [] }));

    const response = await POST(post(), ctx(["commands"]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe("/api/staff/v1/offline/commands");
  });

  it("keeps the conflicts to the roles that settle them, not to the counter that queued them", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ items: [] }));

    const lead = await GET(get(sessionCookies(MANAGER_PROFILE)), ctx(["conflicts"]));
    expect(lead.status).toBe(200);

    const cashier = await GET(get(sessionCookies(CASHIER_PROFILE)), ctx(["conflicts"]));
    expect(cashier.status).toBe(403);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("refuses a cook the terminal's catalog before the backend is called", async () => {
    const response = await GET(get(sessionCookies(KITCHEN_PROFILE)), ctx(["catalog-snapshot"]));

    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ["an unknown read", ["queue"]],
    ["a traversal attempt", ["..", "settings"]],
    ["a deeper path than any act", ["commands", "replay"]],
  ])("answers its own 404 for %s and never calls the backend", async (_name, path) => {
    const read = await GET(get(), ctx([...path]));
    const write = await POST(post(), ctx([...path]));

    expect(read.status).toBe(404);
    expect(write.status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
