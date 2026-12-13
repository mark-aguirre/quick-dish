// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { STAFF_ORIGIN, backendProblem, sameOriginInit, useStaffEnvironment } from "../../../../../test/session-fixtures";
import { POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const TOKEN = "B".repeat(43);
const PASSWORD = "a brand new passphrase";
const body = { restaurantSlug: "  Casa-Verde ", token: TOKEN, password: PASSWORD };

function request(input: unknown, extra: Record<string, string> = {}): Request {
  return new Request(`${STAFF_ORIGIN}/api/auth/password-reset/confirm`, {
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

describe("POST /api/auth/password-reset/confirm", () => {
  it("calls the declared confirm operation and answers an empty 204 with no session", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));

    const response = await POST(request(body));

    expect(response.status).toBe(204);
    expect(await response.text()).toBe("");
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(response.headers.get("Referrer-Policy")).toBe("no-referrer");
    expect(response.headers.get("X-Robots-Tag")).toBe("noindex");
    const [url, init] = fetchMock.mock.calls[0]!;
    expect(String(url)).toBe("https://api.quickdish.test/api/staff/v1/auth/password-reset/confirm");
    expect(JSON.parse(String(init?.body))).toEqual({ restaurantSlug: "casa-verde", token: TOKEN, password: PASSWORD });
  });

  it("turns every unusable link into the one fixed problem", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(401, "that reset token expired at 09:00"));

    const response = await POST(request(body));

    expect(response.status).toBe(401);
    const problem = await response.json() as { type: string; title: string };
    expect(problem.type).toBe("urn:quickdish:problem:staff-reset-invalid");
    expect(problem.title).toBe("This reset link is invalid or has expired. Ask for a new one.");
    expect(JSON.stringify(problem)).not.toContain("expired at 09:00");
  });

  it("asks for a longer password when the backend refuses the one chosen", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(400, "policy"));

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
      headers: { "Content-Type": "application/problem+json", "Retry-After": "300" },
    }));

    const response = await POST(request(body));

    expect(response.status).toBe(429);
    expect(response.headers.get("Retry-After")).toBe("300");
  });

  it.each([500, 503])("hides a backend %i behind one fixed 502", async (status) => {
    fetchMock.mockResolvedValueOnce(backendProblem(status, "NullPointerException at com.quickdish"));

    const response = await POST(request(body));

    expect(response.status).toBe(502);
    expect(JSON.stringify(await response.json())).not.toContain("NullPointer");
  });

  it.each([
    ["a malformed document", "{nope"],
    ["a token of the wrong shape", { ...body, token: "B".repeat(44) }],
    ["a missing password", { restaurantSlug: "casa-verde", token: TOKEN }],
    ["a short password", { ...body, password: "01234567890" }],
    ["a restaurant code with a path", { ...body, restaurantSlug: "../admin" }],
    ["an unknown field", { ...body, signIn: true }],
  ])("answers 400 for %s without calling the backend", async (_name, input) => {
    const response = await POST(request(input));

    expect(response.status).toBe(400);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a cross-origin post and an over-sized body before reading them", async () => {
    expect((await POST(request(body, { origin: "https://evil.test" }))).status).toBe(403);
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
  });
});
