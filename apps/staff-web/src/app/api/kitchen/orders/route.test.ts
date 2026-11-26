// @vitest-environment node
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { KITCHEN_PROFILE, STAFF_ORIGIN, backendSession, jsonResponse, sameOriginInit, sessionCookies, useStaffEnvironment } from "../../../../test/session-fixtures";
import { GET } from "./route";
const fetchMock = vi.fn<typeof fetch>();
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); useStaffEnvironment(); });
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });
it.each([undefined, KITCHEN_PROFILE])("allows admin and kitchen snapshots", async (profile) => { fetchMock.mockResolvedValueOnce(jsonResponse({ orders: [], truncated: false })); const response = await GET(new Request(`${STAFF_ORIGIN}/api/kitchen/orders`, sameOriginInit("GET", sessionCookies(profile)))); expect(response.status).toBe(200); expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe("/api/staff/v1/kitchen/orders"); });
it("refreshes and retries a snapshot", async () => { fetchMock.mockImplementation(async (input) => new URL(String(input)).pathname.endsWith("/auth/refresh") ? jsonResponse(backendSession()) : fetchMock.mock.calls.length === 1 ? jsonResponse({}, 401) : jsonResponse({ orders: [], truncated: false })); const response = await GET(new Request(`${STAFF_ORIGIN}/api/kitchen/orders`, sameOriginInit("GET", sessionCookies()))); expect(response.status).toBe(200); expect(fetchMock).toHaveBeenCalledTimes(3); });
