// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  ADMIN_PROFILE,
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
const REQUEST_ID = "22222222-3333-4444-8555-666666666666";

const ctx = (path?: string[]) => ({ params: Promise.resolve(path === undefined ? {} : { path }) });

function get(path: string, cookie = sessionCookies(ADMIN_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/privacy/${path}`, sameOriginInit("GET", cookie));
}

function post(path: string, cookie = sessionCookies(ADMIN_PROFILE), body: unknown = {}): Request {
  return new Request(`${STAFF_ORIGIN}/api/privacy/${path}`, {
    ...sameOriginInit("POST", cookie, { "content-type": "application/json" }),
    body: JSON.stringify(body),
  });
}

function calledPath(): string {
  return new URL(String(fetchMock.mock.calls[0]![0])).pathname;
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

describe("the privacy register proxy route", () => {
  it("reads the notice and relays the document it renders", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ noticeVersion: "2026-12-01", controllerName: "Casa Verde" }));

    const response = await GET(get("notice"), ctx(["notice"]));

    expect(response.status).toBe(200);
    expect(calledPath()).toBe("/api/staff/v1/privacy/notice");
    expect(await response.json()).toMatchObject({ noticeVersion: "2026-12-01" });
    expect(response.headers.get("Cache-Control")).toBe("no-store");
  });

  it("reads the register, records a request, publishes the notice and searches the claims", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    expect((await GET(get("requests"), ctx(["requests"]))).status).toBe(200);
    expect(calledPath()).toBe("/api/staff/v1/privacy/requests");

    fetchMock.mockReset();
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    expect((await POST(post("requests"), ctx(["requests"]))).status).toBe(200);
    expect(calledPath()).toBe("/api/staff/v1/privacy/requests");

    fetchMock.mockReset();
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    expect((await POST(post("notice/publish"), ctx(["notice", "publish"]))).status).toBe(200);
    expect(calledPath()).toBe("/api/staff/v1/privacy/notice/publish");

    fetchMock.mockReset();
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    expect((await GET(get("claim-search"), ctx(["claim-search"]))).status).toBe(200);
    expect(calledPath()).toBe("/api/staff/v1/privacy/claim-search");
  });

  it("dispatches each step of one request to its own operation", async () => {
    for (const [step, expected] of [
      ["identity", `/api/staff/v1/privacy/requests/${REQUEST_ID}/identity`],
      ["claims", `/api/staff/v1/privacy/requests/${REQUEST_ID}/claims`],
      ["fulfilment", `/api/staff/v1/privacy/requests/${REQUEST_ID}/fulfilment`],
      ["closure", `/api/staff/v1/privacy/requests/${REQUEST_ID}/closure`],
    ] as const) {
      fetchMock.mockReset();
      fetchMock.mockResolvedValueOnce(jsonResponse({}));

      const response = await POST(post(`requests/${REQUEST_ID}/${step}`), ctx(["requests", REQUEST_ID, step]));

      expect(response.status, step).toBe(200);
      expect(calledPath(), step).toBe(expected);
    }
  });

  it("reads one request and its access pack", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    expect((await GET(get(`requests/${REQUEST_ID}`), ctx(["requests", REQUEST_ID]))).status).toBe(200);
    expect(calledPath()).toBe(`/api/staff/v1/privacy/requests/${REQUEST_ID}`);

    fetchMock.mockReset();
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const pack = await GET(get(`requests/${REQUEST_ID}/access-pack`), ctx(["requests", REQUEST_ID, "access-pack"]));

    expect(pack.status).toBe(200);
    expect(calledPath()).toBe(`/api/staff/v1/privacy/requests/${REQUEST_ID}/access-pack`);
  });

  it("lower-cases the request id, so one request has one path whatever was typed", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const upper = REQUEST_ID.toUpperCase();

    await GET(get(`requests/${upper}`), ctx(["requests", upper]));

    expect(calledPath()).toBe(`/api/staff/v1/privacy/requests/${REQUEST_ID}`);
  });

  it("refuses a manager and a cashier before the backend is called", async () => {
    for (const profile of [MANAGER_PROFILE, CASHIER_PROFILE]) {
      fetchMock.mockReset();

      const response = await GET(get("requests", sessionCookies(profile)), ctx(["requests"]));

      expect(response.status).toBe(403);
      expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:forbidden" });
      expect(fetchMock).not.toHaveBeenCalled();
    }
  });

  it.each([
    ["an id that is not a UUID", ["requests", "not-a-uuid"]],
    ["a traversal attempt", ["requests", "..", "settings"]],
    ["a step this console has no screen for", ["requests", REQUEST_ID, "purge"]],
    ["a path below one step", ["requests", REQUEST_ID, "fulfilment", "confirm"]],
    ["a bare collection", ["notice", "preview"]],
    ["nothing at all", []],
  ])("answers its own 404 for %s and never calls the backend", async (_name, path) => {
    const response = await POST(post(path.join("/")), ctx([...path]));

    expect(response.status).toBe(404);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:not-found", status: 404 });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("answers 404 for a method a path does not offer, rather than guessing one", async () => {
    const response = await GET(get(`requests/${REQUEST_ID}/fulfilment`), ctx(["requests", REQUEST_ID, "fulfilment"]));

    expect(response.status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("never caches a register response", async () => {
    const response = await POST(post("requests/not-a-uuid"), ctx(["requests", "not-a-uuid"]));

    expect(response.headers.get("Cache-Control")).toBe("no-store");
  });
});
