// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  CASHIER_PROFILE,
  KITCHEN_PROFILE,
  STAFF_ORIGIN,
  backendProblem,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  setCookies,
  useStaffEnvironment,
} from "../../../../test/session-fixtures";
import { POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();

function post(cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/auth/unlock`, {
    ...sameOriginInit("POST", cookie, { "content-type": "application/json" }),
    body: JSON.stringify({ code: "4821" }),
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

describe("the terminal unlock route", () => {
  it("reopens the terminal through the backend proxy, keeping the session it was locked with", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ staffId: CASHIER_PROFILE.id, displayName: "Dina Santos" }));

    const response = await POST(post());

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe("/api/staff/v1/auth/unlock");
    // Nothing is re-issued: the lock covered the screen, it did not end the session.
    expect(Object.keys(setCookies(response))).toEqual([]);
  });

  it("relays a wrong code as the refusal it is, without ending the shift", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(401, "That code is wrong."));

    const response = await POST(post());

    expect(response.status).toBe(401);
    // No cookie is cleared, so the cashier types the code again instead of signing in mid-shift.
    expect(Object.keys(setCookies(response))).toEqual([]);
  });

  it("refuses a cook, whose station has no terminal to reopen", async () => {
    const response = await POST(post(sessionCookies(KITCHEN_PROFILE)));

    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("carries no bearer token for a request with no session, so the API is the one that refuses it", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(401, "Unauthorized."));

    const response = await POST(post(undefined));

    // A PIN proves the member a session already names is still at the till. With no session there is nobody to
    // prove anything about, nothing is signed into the request, and the refusal is the API's own.
    expect(response.ok).toBe(false);
    expect((fetchMock.mock.calls[0]?.[1]?.headers as Record<string, string> | undefined)?.Authorization)
      .toBeUndefined();
  });
});
