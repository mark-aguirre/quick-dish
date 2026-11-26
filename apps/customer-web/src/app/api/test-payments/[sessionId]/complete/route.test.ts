/** @vitest-environment node */
import { afterEach, expect, it, vi } from "vitest";
import { POST } from "./route";

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

it("completes a fake payment server-to-server without exposing the E2E secret", async () => {
  vi.stubEnv("QUICKDISH_PROFILE", "local-e2e");
  vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api:8080");
  vi.stubEnv("QUICKDISH_E2E_SERVER_SECRET", "server-secret-at-least-24-characters");
  const fetchMock = vi.fn().mockResolvedValue(Response.json({ orderPublicId: "00000000-0000-4000-8000-000000000123", alreadyCompleted: false }));
  vi.stubGlobal("fetch", fetchMock);

  const response = await POST(new Request("https://order.test/api/test-payments/cs_fake_12345678/complete", { method: "POST" }), {
    params: Promise.resolve({ sessionId: "cs_fake_12345678" }),
  });

  expect(response.status).toBe(303);
  expect(response.headers.get("Location")).toBe("https://order.test/order/00000000-0000-4000-8000-000000000123/return");
  expect(fetchMock).toHaveBeenCalledWith("http://api:8080/api/test/v1/payments/cs_fake_12345678/complete", expect.objectContaining({
    method: "POST",
    headers: { "X-E2E-Secret": "server-secret-at-least-24-characters" },
  }));
  expect(await response.text()).not.toContain("server-secret");
});

it("is absent outside local-e2e and rejects malformed session ids", async () => {
  const fetchMock = vi.fn();
  vi.stubGlobal("fetch", fetchMock);
  const context = { params: Promise.resolve({ sessionId: "../secret" }) };
  expect((await POST(new Request("https://order.test/api/test-payments/x/complete", { method: "POST" }), context)).status).toBe(404);
  vi.stubEnv("QUICKDISH_PROFILE", "local-e2e");
  expect((await POST(new Request("https://order.test/api/test-payments/x/complete", { method: "POST" }), context)).status).toBe(404);
  expect(fetchMock).not.toHaveBeenCalled();
});
