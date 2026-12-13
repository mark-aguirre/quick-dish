// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  KITCHEN_PROFILE,
  STAFF_ORIGIN,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  useStaffEnvironment,
} from "../../../../test/session-fixtures";
import { GET, POST, PUT } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const STAFF_ID = "1c2d3e4f-0000-4000-8000-00000000abcd";

const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });

function req(method: string, segments: string[], body?: unknown, cookie = sessionCookies()): Request {
  return new Request(`${STAFF_ORIGIN}/api/staff/${segments.join("/")}`, {
    ...sameOriginInit(method, cookie, body === undefined ? {} : { "content-type": "application/json" }),
    body: body === undefined ? undefined : JSON.stringify(body),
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

describe("the staff proxy route", () => {
  it.each([
    [GET, "GET", ["members"], "/api/staff/v1/staff", undefined],
    [POST, "POST", ["members"], "/api/staff/v1/staff", { email: "dee@casa.test", displayName: "Dee", roles: ["KITCHEN"] }],
    [POST, "POST", ["members", STAFF_ID, "invitation"], `/api/staff/v1/staff/${STAFF_ID}/invitation`, undefined],
    [PUT, "PUT", ["members", STAFF_ID, "roles"], `/api/staff/v1/staff/${STAFF_ID}/roles`, { roles: ["ADMIN"] }],
    [POST, "POST", ["members", STAFF_ID, "deactivate"], `/api/staff/v1/staff/${STAFF_ID}/deactivate`, undefined],
    [POST, "POST", ["members", STAFF_ID, "reactivate"], `/api/staff/v1/staff/${STAFF_ID}/reactivate`, undefined],
    [POST, "POST", ["members", STAFF_ID, "password-reset"], `/api/staff/v1/staff/${STAFF_ID}/password-reset`, undefined],
  ] as const)("maps %# to its one backend operation", async (handler, method, segments, backendPath, body) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await handler(req(method, [...segments], body), ctx([...segments]));

    expect(response.status).toBe(200);
    const [url, init] = fetchMock.mock.calls[0]!;
    expect(new URL(String(url)).pathname).toBe(backendPath);
    expect(String(init!.method).toUpperCase()).toBe(method);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
  });

  it("sends no body on the four actions that take none", async () => {
    for (const action of ["invitation", "deactivate", "reactivate", "password-reset"]) {
      fetchMock.mockResolvedValueOnce(jsonResponse({}));

      await POST(req("POST", ["members", STAFF_ID, action]), ctx(["members", STAFF_ID, action]));

      const init = fetchMock.mock.calls.at(-1)![1]!;
      expect(init.body ?? null).toBeNull();
    }
  });

  it.each([
    ["an unknown collection", GET, "GET", []],
    ["a path this console does not use", GET, "GET", ["members", STAFF_ID]],
    ["a method the operation does not have", PUT, "PUT", ["members"]],
    ["a delete dressed up as a post", POST, "POST", ["members", STAFF_ID]],
    ["an unknown action", POST, "POST", ["members", STAFF_ID, "promote"]],
    ["a roles change sent as a post", POST, "POST", ["members", STAFF_ID, "roles"]],
    ["a resend sent as a put", PUT, "PUT", ["members", STAFF_ID, "invitation"]],
    ["a deeper path", GET, "GET", ["members", STAFF_ID, "roles", "extra"]],
    ["a traversal attempt", GET, "GET", ["..", "settings"]],
    ["another collection entirely", GET, "GET", ["invitations"]],
  ] as const)("answers its own 404 for %s and never calls the backend", async (_name, handler, method, segments) => {
    const response = await handler(req(method, [...segments], method === "GET" ? undefined : {}),
      ctx([...segments]));

    expect(response.status).toBe(404);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:not-found", status: 404 });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each(["..", ".", "   ", "", "with\u0000a null", "with\na newline"])(
    "refuses the id %j before calling the backend", async (id) => {
      const segments = ["members", id, "deactivate"];

      const response = await POST(req("POST", segments), ctx(segments));

      expect(response.status).toBe(400);
      expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:invalid-request" });
      expect(fetchMock).not.toHaveBeenCalled();
    });

  it.each(["not-a-uuid", "a/b", `${STAFF_ID}/roles`, "%2e%2e%2fsettings"])(
    "sends the id %j as one encoded segment, so no id can reach another operation", async (id) => {
      fetchMock.mockReset();
      fetchMock.mockResolvedValueOnce(jsonResponse({}));
      const segments = ["members", id, "deactivate"];

      const response = await POST(req("POST", segments), ctx(segments));

      expect(response.status).toBe(200);
      const url = new URL(String(fetchMock.mock.calls[0]![0]));
      expect(url.pathname).toBe(`/api/staff/v1/staff/${encodeURIComponent(id)}/deactivate`);
      expect(url.pathname.split("/")).toHaveLength(7);
      expect(url.search).toBe("");
    });

  it.each([
    ["GET", GET, ["members"]],
    ["POST", POST, ["members", STAFF_ID, "deactivate"]],
    ["PUT", PUT, ["members", STAFF_ID, "roles"]],
  ] as const)("is administrator-only: a cook gets 403 on %s", async (method, handler, segments) => {
    const cook = sessionCookies(KITCHEN_PROFILE);

    const response = await handler(req(method, [...segments], method === "GET" ? undefined : { roles: ["ADMIN"] },
      cook), ctx([...segments]));

    expect(response.status).toBe(403);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:forbidden" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a cross-origin change before reading the body", async () => {
    const request = new Request(`${STAFF_ORIGIN}/api/staff/members`, {
      ...sameOriginInit("POST", sessionCookies(), { "content-type": "application/json", origin: "https://evil.test" }),
      body: JSON.stringify({ email: "dee@casa.test", displayName: "Dee", roles: ["KITCHEN"] }),
    });

    const response = await POST(request, ctx(["members"]));

    expect(response.status).toBe(403);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:origin-not-allowed" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("ends the session when the backend refuses twice", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ type: "urn:quickdish:problem:session-ended", status: 401 }, 401))
      .mockResolvedValueOnce(jsonResponse({ type: "urn:quickdish:problem:unauthorized", status: 401 }, 401));

    const response = await GET(req("GET", ["members"]), ctx(["members"]));

    expect(response.status).toBe(401);
    expect(response.headers.getSetCookie().join(" ")).toContain("qd_staff_access=;");
  });

  it("forwards a refusal's stable code and field errors without backend prose", async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({
      type: "urn:quickdish:problem:staff-email-taken",
      title: "Someone with that email is already on your team.",
      status: 409,
      detail: "internal detail with owner@casa.test in it",
      requestId: "backend-req-1",
    }), { status: 409, headers: { "Content-Type": "application/problem+json" } }));

    const response = await POST(req("POST", ["members"],
      { email: "dee@casa.test", displayName: "Dee", roles: ["KITCHEN"] }), ctx(["members"]));

    expect(response.status).toBe(409);
    const problem = await response.json() as { type: string; title: string };
    expect(problem.type).toBe("urn:quickdish:problem:staff-email-taken");
    expect(JSON.stringify(problem)).not.toContain("internal detail");
  });
});
