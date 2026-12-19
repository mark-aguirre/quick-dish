// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  CASHIER_PROFILE,
  STAFF_ORIGIN,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  useStaffEnvironment,
} from "../../../test/session-fixtures";
import { POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();

const BODY = {
  permission: "ORDER_REFUND",
  managerEmail: "lead@casa-verde.test",
  managerPassword: "a-manager-password",
  clientRequestId: "11111111-2222-4333-8444-555555555555",
};

function req(body: unknown = BODY, cookie = sessionCookies(CASHIER_PROFILE), extra: Record<string, string> = {}): Request {
  return new Request(`${STAFF_ORIGIN}/api/overrides`, {
    ...sameOriginInit("POST", cookie, { "content-type": "application/json", ...extra }),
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

describe("the manager override route", () => {
  it("lets the cashier who needs the approval ask for it, and relays the grant once", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ grantId: "4d5e6f70-1111-4222-8333-444455556666", permission: "ORDER_REFUND", grantedByDisplayName: "Cris Lim", expiresAt: "2026-03-15T02:15:00Z", token: "t".repeat(43) }, 201));

    const response = await POST(req());

    expect(response.status).toBe(201);
    const [url, init] = fetchMock.mock.calls[0]!;
    expect(new URL(String(url)).pathname).toBe("/api/staff/v1/overrides");
    expect(String(init!.method).toUpperCase()).toBe("POST");
    expect(JSON.parse(String(init!.body))).toEqual(BODY);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
  });

  it("refuses a request that did not come from the console, before reading the body", async () => {
    const response = await POST(req(BODY, sessionCookies(CASHIER_PROFILE), { origin: "https://evil.test" }));

    expect(response.status).toBe(403);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:origin-not-allowed" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a visitor with no session", async () => {
    const response = await POST(new Request(`${STAFF_ORIGIN}/api/overrides`, { ...sameOriginInit("POST", undefined, { "content-type": "application/json" }), body: JSON.stringify(BODY) }));

    expect(response.status).toBe(401);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("relays a wrong manager password as that refusal, and keeps the cashier signed in", async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({
      type: "urn:quickdish:problem:invalid-credentials",
      title: "That didn't match.",
      status: 401,
      detail: "internal detail naming lead@casa-verde.test",
      requestId: "backend-req-1",
    }), { status: 401, headers: { "Content-Type": "application/problem+json" } }));

    const response = await POST(req());

    expect(response.status).toBe(401);
    const problem = await response.json() as { type: string };
    expect(problem.type).toBe("urn:quickdish:problem:invalid-credentials");
    expect(JSON.stringify(problem)).not.toContain("internal detail");
    // The manager's credentials failed, not the cashier's session: nothing is refreshed and no cookie is cleared.
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(response.headers.getSetCookie()).toEqual([]);
  });
});
