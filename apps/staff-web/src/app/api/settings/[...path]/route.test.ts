// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { STAFF_ORIGIN, jsonResponse, sameOriginInit, sessionCookies, useStaffEnvironment } from "../../../../test/session-fixtures";
import { GET, POST, PUT } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });
const req = (method: string, path: string, body?: unknown) =>
  new Request(`${STAFF_ORIGIN}/api/settings/${path}`, {
    ...sameOriginInit(method, sessionCookies(), body === undefined ? {} : { "content-type": "application/json" }),
    body: body === undefined ? undefined : JSON.stringify(body),
  });

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  useStaffEnvironment();
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("the settings route", () => {
  it.each([
    [GET, "GET", ["current"], "/api/staff/v1/settings"],
    [PUT, "PUT", ["current"], "/api/staff/v1/settings"],
    [POST, "POST", ["ordering", "pause"], "/api/staff/v1/settings/ordering/pause"],
    [POST, "POST", ["ordering", "resume"], "/api/staff/v1/settings/ordering/resume"],
  ] as const)("maps the one shape it knows to its backend operation", async (handler, method, segments, backendPath) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await handler(req(method, segments.join("/"), method === "GET" ? undefined : {}), ctx([...segments]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe(backendPath);
    expect(String(fetchMock.mock.calls[0]![1]!.method)).toBe(method);
  });

  it.each([
    [GET, "GET", ["ordering", "pause"]],
    [POST, "POST", ["current"]],
    [PUT, "PUT", ["ordering", "pause"]],
    [GET, "GET", []],
    [GET, "GET", ["current", "extra"]],
    [GET, "GET", ["..", "payments"]],
    [POST, "POST", ["ordering"]],
    [POST, "POST", ["ordering", "stop"]],
  ] as const)("answers its own 404 for anything else and never calls the backend", async (handler, method, segments) => {
    const response = await handler(req(method, segments.join("/"), method === "GET" ? undefined : {}), ctx([...segments]));

    expect(response.status).toBe(404);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:not-found", status: 404 });
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
