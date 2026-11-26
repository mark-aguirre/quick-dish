// @vitest-environment node
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { KITCHEN_PROFILE, STAFF_ORIGIN, sameOriginInit, sessionCookies, useStaffEnvironment } from "../../../../test/session-fixtures";
import { GET } from "./route";
const fetchMock = vi.fn<typeof fetch>(); beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); useStaffEnvironment(); }); afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });
it.each([undefined, KITCHEN_PROFILE])("passes through an unbuffered stream for both roles", async (profile) => { fetchMock.mockResolvedValueOnce(new Response("event: snapshot-required\n\n", { headers: { "content-type": "text/event-stream" } })); const response = await GET(new Request(`${STAFF_ORIGIN}/api/kitchen/events`, sameOriginInit("GET", sessionCookies(profile)))); expect(response.status).toBe(200); expect(response.headers.get("content-type")).toBe("text/event-stream"); expect(response.headers.get("x-accel-buffering")).toBe("no"); expect(await response.text()).toContain("snapshot-required"); });
