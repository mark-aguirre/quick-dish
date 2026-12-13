// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { STAFF_ORIGIN, backendProblem, sameOriginInit, useStaffEnvironment } from "../../../../test/session-fixtures";
import { POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const body = { restaurantSlug: "  Casa-Verde ", email: "  Cook@Casa-Verde.test " };

function request(input: unknown, extra: Record<string, string> = {}): Request {
  return new Request(`${STAFF_ORIGIN}/api/auth/password-reset`, {
    ...sameOriginInit("POST", undefined, { "content-type": "application/json", ...extra }),
    body: typeof input === "string" ? input : JSON.stringify(input),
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

describe("POST /api/auth/password-reset", () => {
  it("calls the declared operation with the normalized slug and answers an empty 202", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 202 }));

    const response = await POST(request(body));

    expect(response.status).toBe(202);
    expect(await response.text()).toBe("");
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(response.headers.get("Referrer-Policy")).toBe("no-referrer");
    expect(response.headers.get("X-Robots-Tag")).toBe("noindex");
    const [url, init] = fetchMock.mock.calls[0]!;
    expect(String(url)).toBe("https://api.quickdish.test/api/staff/v1/auth/password-reset");
    expect(JSON.parse(String(init?.body)))
      .toEqual({ restaurantSlug: "casa-verde", email: "Cook@Casa-Verde.test" });
  });

  it.each([
    ["an account that exists", new Response(null, { status: 202 })],
    ["an unknown account", backendProblem(401, "no such member")],
    ["a refusal about the link", backendProblem(400, "nothing to do")],
  ])("answers the same 202 for %s, so nothing says which accounts exist", async (_name, backend) => {
    fetchMock.mockReset();
    fetchMock.mockResolvedValueOnce(backend);

    const response = await POST(request(body));

    expect(response.status).toBe(202);
    expect(await response.text()).toBe("");
    expect(response.headers.getSetCookie()).toEqual([]);
  });

  it("forwards a bounded Retry-After when the backend throttles", async () => {
    fetchMock.mockResolvedValueOnce(new Response("{}", {
      status: 429,
      headers: { "Content-Type": "application/problem+json", "Retry-After": "900" },
    }));

    const response = await POST(request(body));

    expect(response.status).toBe(429);
    expect(response.headers.get("Retry-After")).toBe("900");
    expect(await response.json()).toMatchObject({
      type: "urn:quickdish:problem:too-many-attempts",
      title: "Too many reset requests. Try again later.",
    });
  });

  it.each([500, 503])("hides a backend %i behind one fixed 502", async (status) => {
    fetchMock.mockResolvedValueOnce(backendProblem(status, "NullPointerException at com.quickdish"));

    const response = await POST(request(body));

    expect(response.status).toBe(502);
    expect(JSON.stringify(await response.json())).not.toContain("NullPointer");
  });

  it("answers 502 when the backend cannot be reached", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("connect ECONNREFUSED 10.1.2.3:8080"));

    const response = await POST(request(body));

    expect(response.status).toBe(502);
    expect(JSON.stringify(await response.json())).not.toContain("10.1.2.3");
  });

  it.each([
    ["a malformed document", "{nope"],
    ["an array", "[]"],
    ["a missing email", { restaurantSlug: "casa-verde" }],
    ["an empty email", { ...body, email: "   " }],
    ["an over-long email", { ...body, email: `${"a".repeat(301)}@casa.test` }],
    ["a restaurant code with a path", { ...body, restaurantSlug: "../admin" }],
    ["a non-ASCII restaurant code", { ...body, restaurantSlug: "casa-verde\u212A" }],
    ["an unknown field", { ...body, token: "A".repeat(43) }],
  ])("answers 400 for %s without calling the backend", async (_name, input) => {
    const response = await POST(request(input));

    expect(response.status).toBe(400);
    expect(await response.json()).toMatchObject({
      type: "urn:quickdish:problem:invalid-request",
      title: "Enter your restaurant code and email.",
    });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a cross-origin post before reading the body", async () => {
    const response = await POST(request(body, { origin: "https://evil.test" }));

    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses an over-sized body, declared or not", async () => {
    expect((await POST(request("{}", { "content-length": "4097" }))).status).toBe(413);
    expect((await POST(request("x".repeat(4097)))).status).toBe(413);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("answers 503 before calling the backend when the API base URL is unusable", async () => {
    vi.stubEnv("QUICKDISH_API_BASE_URL", "not an absolute url");

    const response = await POST(request(body));

    expect(response.status).toBe(503);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("never carries backend prose or the address it was asked about", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(502, "cook@casa-verde.test is not on this team"));

    const response = await POST(request(body));

    const text = JSON.stringify(await response.json());
    expect(text).not.toContain("cook@casa-verde.test");
    expect(text).not.toContain("is not on this team");
  });
});
