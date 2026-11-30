// @vitest-environment node
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { KITCHEN_PROFILE, STAFF_ORIGIN, jsonResponse, sameOriginInit, sessionCookies, useStaffEnvironment } from "../../../../../../test/session-fixtures";
import { POST } from "./route";
const fetchMock = vi.fn<typeof fetch>(); const id = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); useStaffEnvironment(); }); afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });
it.each([undefined, KITCHEN_PROFILE])("maps a fixed transition for both roles", async (profile) => { fetchMock.mockResolvedValueOnce(jsonResponse({})); const request = new Request(`${STAFF_ORIGIN}/api/kitchen/orders/${id}/transitions`, { ...sameOriginInit("POST", sessionCookies(profile), { "content-type": "application/json" }), body: JSON.stringify({ expectedVersion: 1, targetStatus: "PREPARING" }) }); const response = await POST(request, { params: Promise.resolve({ orderId: id }) }); expect(response.status).toBe(200); expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe(`/api/staff/v1/kitchen/orders/${id}/transitions`); });
it("rejects malformed ids before backend access", async () => { const request = new Request(`${STAFF_ORIGIN}/api/kitchen/orders/nope/transitions`, { ...sameOriginInit("POST", sessionCookies(), { "content-type": "application/json" }), body: "{}" }); expect((await POST(request, { params: Promise.resolve({ orderId: "nope" }) })).status).toBe(404); expect(fetchMock).not.toHaveBeenCalled(); });
