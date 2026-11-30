/** @vitest-environment node */
import { beforeEach, describe, expect, it, vi } from "vitest";

const { backendProxy } = vi.hoisted(() => ({ backendProxy: vi.fn().mockResolvedValue(new Response("{}", { status: 200 })) }));
vi.mock("../../../../lib/backend-proxy", () => ({ backendProxy }));
import { GET, POST } from "./route";

const UUID = "11111111-1111-4111-8111-111111111111";
const request = (method: string) => new Request("http://staff.test/api/discount-claims/x", { method, headers: { Origin: "http://staff.test" } });

beforeEach(() => backendProxy.mockClear());

describe("discount claim BFF route", () => {
  it("maps only list and detail GET paths", async () => {
    await GET(request("GET"), { params: Promise.resolve({ path: ["list"] }) });
    expect(backendProxy).toHaveBeenLastCalledWith(expect.any(Request), "listDiscountClaims");
    await GET(request("GET"), { params: Promise.resolve({ path: [UUID] }) });
    expect(backendProxy).toHaveBeenLastCalledWith(expect.any(Request), "getDiscountClaim", { pathParams: { claimId: UUID } });
    expect((await GET(request("GET"), { params: Promise.resolve({ path: ["bad"] }) })).status).toBe(404);
  });

  it("maps only verify and reject POST paths", async () => {
    await POST(request("POST"), { params: Promise.resolve({ path: [UUID, "verify"] }) });
    expect(backendProxy).toHaveBeenLastCalledWith(expect.any(Request), "verifyDiscountClaim", { pathParams: { claimId: UUID } });
    await POST(request("POST"), { params: Promise.resolve({ path: [UUID, "reject"] }) });
    expect(backendProxy).toHaveBeenLastCalledWith(expect.any(Request), "rejectDiscountClaim", { pathParams: { claimId: UUID } });
    expect((await POST(request("POST"), { params: Promise.resolve({ path: [UUID, "delete"] }) })).status).toBe(404);
  });
});
