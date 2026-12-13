// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { STAFF_ORIGIN, backendProblem, sameOriginInit, useStaffEnvironment } from "../../../../../test/session-fixtures";
import { POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const TOKEN = "A".repeat(43);
const PASSWORD = "a brand new passphrase";
const body = { restaurantSlug: "  Casa-Verde ", token: TOKEN, password: PASSWORD };

function request(input: unknown, extra: Record<string, string> = {}): Request {
  return new Request(`${STAFF_ORIGIN}/api/auth/invitation/accept`, {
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

describe("POST /api/auth/invitation/accept", () => {
  it("calls the declared accept operation with the normalized slug and answers an empty 204", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));

    const response = await POST(request(body));

    expect(response.status).toBe(204);
    expect(await response.text()).toBe("");
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(response.headers.get("Referrer-Policy")).toBe("no-referrer");
    expect(response.headers.get("X-Robots-Tag")).toBe("noindex");
    const [url, init] = fetchMock.mock.calls[0]!;
    expect(String(url)).toBe("https://api.quickdish.test/api/staff/v1/auth/invitation/accept");
    expect(JSON.parse(String(init?.body))).toEqual({ restaurantSlug: "casa-verde", token: TOKEN, password: PASSWORD });
  });

  it("sets no cookie, whatever the backend answered", async () => {
    for (const backend of [new Response(null, { status: 204 }), backendProblem(401, "no such token"),
      backendProblem(400, "too short"), backendProblem(500, "boom")]) {
      fetchMock.mockReset();
      fetchMock.mockResolvedValueOnce(backend);

      const response = await POST(request(body));

      expect(response.headers.getSetCookie()).toEqual([]);
    }
  });

  it("turns every unusable link into the one fixed problem", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(401, "token 1234 was consumed at 09:00"));

    const response = await POST(request(body));

    expect(response.status).toBe(401);
    const problem = await response.json() as { type: string; title: string };
    expect(problem.type).toBe("urn:quickdish:problem:staff-invitation-invalid");
    expect(problem.title)
      .toBe("This invitation link is invalid or has expired. Ask an administrator to send a new one.");
    expect(JSON.stringify(problem)).not.toContain("consumed at");
    expect(JSON.stringify(problem)).not.toContain("backend-secret-type");
  });

  it("asks for a longer password when the backend refuses the one chosen", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(400, "Use a password of at least 12 characters."));

    const response = await POST(request(body));

    expect(response.status).toBe(400);
    expect(await response.json()).toMatchObject({
      type: "urn:quickdish:problem:invalid-request",
      title: "Use a password of at least 12 characters.",
    });
  });

  it("forwards a bounded Retry-After when the backend throttles", async () => {
    fetchMock.mockResolvedValueOnce(new Response("{}", {
      status: 429,
      headers: { "Content-Type": "application/problem+json", "Retry-After": "600" },
    }));

    const response = await POST(request(body));

    expect(response.status).toBe(429);
    expect(response.headers.get("Retry-After")).toBe("600");
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:too-many-attempts" });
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
    ["a token of the wrong shape", { ...body, token: "A".repeat(42) }],
    ["a token with a padding character", { ...body, token: `${"A".repeat(42)}=` }],
    ["a missing token", { restaurantSlug: "casa-verde", password: PASSWORD }],
    ["a short password", { ...body, password: "01234567890" }],
    ["an over-long password", { ...body, password: "p".repeat(129) }],
    ["a restaurant code with a path", { ...body, restaurantSlug: "../admin" }],
    ["a non-ASCII restaurant code", { ...body, restaurantSlug: "casa-verde\u212A" }],
    ["an unknown field", { ...body, remember: true }],
  ])("answers 400 for %s without calling the backend", async (_name, input) => {
    const response = await POST(request(input));

    expect(response.status).toBe(400);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a cross-origin post before reading the body", async () => {
    const response = await POST(request(body, { origin: "https://evil.test" }));

    expect(response.status).toBe(403);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:origin-not-allowed" });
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

  it("never echoes the token or the password in any answer", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(401, `token ${TOKEN}`));

    const response = await POST(request(body));

    const text = JSON.stringify(await response.json());
    expect(text).not.toContain(TOKEN);
    expect(text).not.toContain(PASSWORD);
    for (const [name, value] of response.headers) {
      expect(`${name}: ${value}`).not.toContain(TOKEN);
    }
  });
});
