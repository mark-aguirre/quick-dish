/** @vitest-environment node */
import { beforeEach, describe, expect, it, vi } from "vitest";

const { backendProxy } = vi.hoisted(() => ({ backendProxy: vi.fn().mockResolvedValue(new Response("{}", { status: 200 })) }));
vi.mock("../../../../lib/backend-proxy", () => ({ backendProxy }));
import { GET, POST, PUT } from "./route";

const UUID = "11111111-1111-4111-8111-111111111111";
const request = (method: string, body?: object) => new Request("http://staff.test/api/promotions/path", {
  method,
  headers: { Origin: "http://staff.test", "Content-Type": "application/json" },
  body: body ? JSON.stringify(body) : undefined,
});
const context = (...path: string[]) => ({ params: Promise.resolve({ path }) });

beforeEach(() => backendProxy.mockClear());

describe("promotion BFF route", () => {
  it("maps only collection and promotion GET paths", async () => {
    await GET(request("GET"), context("list"));
    expect(backendProxy).toHaveBeenLastCalledWith(expect.any(Request), "listPromotions");

    await GET(request("GET"), context(UUID));
    expect(backendProxy).toHaveBeenLastCalledWith(expect.any(Request), "getPromotion", { pathParams: { promotionId: UUID } });

    expect((await GET(request("GET"), context("https://attacker.test"))).status).toBe(404);
    expect((await GET(request("GET"), context(UUID, "publish"))).status).toBe(404);
  });

  it("maps only create and lifecycle POST paths", async () => {
    await POST(request("POST", {}), context("create"));
    expect(backendProxy).toHaveBeenLastCalledWith(expect.any(Request), "createPromotion");

    for (const [action, operation] of [
      ["publish", "publishPromotion"],
      ["pause", "pausePromotion"],
      ["resume", "resumePromotion"],
      ["archive", "archivePromotion"],
    ] as const) {
      await POST(request("POST", { expectedVersion: 4 }), context(UUID, action));
      expect(backendProxy).toHaveBeenLastCalledWith(expect.any(Request), operation, { pathParams: { promotionId: UUID } });
    }

    expect((await POST(request("POST", {}), context(UUID, "delete"))).status).toBe(404);
    expect((await POST(request("POST", { url: "https://attacker.test" }), context("proxy"))).status).toBe(404);
  });

  it("maps only a promotion replacement PUT", async () => {
    await PUT(request("PUT", {}), context(UUID));
    expect(backendProxy).toHaveBeenLastCalledWith(expect.any(Request), "updatePromotion", { pathParams: { promotionId: UUID } });
    expect((await PUT(request("PUT", {}), context("list"))).status).toBe(404);
  });
});
