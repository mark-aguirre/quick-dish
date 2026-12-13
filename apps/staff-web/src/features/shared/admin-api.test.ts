// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { z } from "zod";
import { AdminApiError, adminRequest, adminVoid } from "./admin-api";

const fetchMock = vi.fn<typeof fetch>();
const schema = z.object({ id: z.string() });

const json = (body: unknown, status = 200, contentType = "application/json") =>
  Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": contentType } }));

/** The error a call was refused with, so a case can read its parts instead of widening a union. */
async function refusalOf(call: Promise<unknown>): Promise<AdminApiError> {
  try {
    await call;
  } catch (error) {
    if (error instanceof AdminApiError) return error;
    throw error;
  }
  throw new Error("The request was not refused");
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("a successful admin request", () => {
  it("asks for the document fresh and as JSON, and returns what the schema kept", async () => {
    fetchMock.mockReturnValueOnce(json({ id: "member-1" }));

    const result = await adminRequest("/api/staff/members", schema);

    expect(result).toEqual({ id: "member-1" });
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(path).toBe("/api/staff/members");
    expect(init).toMatchObject({ cache: "no-store", headers: { "Content-Type": "application/json" } });
  });

  it("keeps a caller's own headers and body", async () => {
    fetchMock.mockReturnValueOnce(json({ id: "member-1" }));

    await adminRequest("/api/staff/members", schema, { method: "POST", body: JSON.stringify({ email: "a@b.test" }) });

    const init = fetchMock.mock.calls[0]![1]!;
    expect(init.method).toBe("POST");
    expect(String(init.body)).toBe("{\"email\":\"a@b.test\"}");
    expect(new Headers(init.headers).get("Content-Type")).toBe("application/json");
  });

  it("leaves a multipart body's content type to the browser", async () => {
    fetchMock.mockReturnValueOnce(json({ id: "image-1" }));
    const form = new FormData();
    form.set("file", new Blob(["x"]), "logo.png");

    await adminRequest("/api/catalog/product-images", schema, { method: "POST", body: form });

    expect(new Headers(fetchMock.mock.calls[0]![1]!.headers).has("Content-Type")).toBe(false);
  });

  it("refuses a document that is not the contract's, without a status of its own", async () => {
    fetchMock.mockReturnValueOnce(json({ unexpected: true }));

    await expect(adminRequest("/api/staff/members", schema)).rejects.toSatisfy((error) =>
      error instanceof AdminApiError && error.status === 502 && error.code === undefined);
  });
});

describe("a refused admin request", () => {
  it("carries the problem type's slug as the code and the field errors as they came", async () => {
    fetchMock.mockReturnValueOnce(json({
      type: "urn:quickdish:problem:staff-email-taken",
      title: "The request couldn't be completed.",
      status: 409,
      errors: [{ field: "email", message: "Someone with that email is already on your team." }],
    }, 409, "application/problem+json"));

    const refusal = await refusalOf(adminRequest("/api/staff/members", schema));

    expect(refusal.status).toBe(409);
    expect(refusal.code).toBe("staff-email-taken");
    expect(refusal.fieldErrors).toEqual([{ field: "email", message: "Someone with that email is already on your team." }]);
    expect(refusal.message).toBe("Admin request failed");
  });

  it("leaves the code undefined for a type that is not one of ours", async () => {
    fetchMock.mockReturnValueOnce(json({ type: "about:blank", status: 400 }, 400));

    const refusal = await refusalOf(adminRequest("/api/staff/members", schema));

    expect(refusal.status).toBe(400);
    expect(refusal.code).toBeUndefined();
  });

  it("still throws with the status alone when there is no problem body at all", async () => {
    for (const response of [
      new Response(null, { status: 401 }),
      new Response("not json", { status: 500, headers: { "content-type": "text/plain" } }),
      new Response("{}", { status: 403, headers: { "content-type": "application/problem+json" } }),
    ]) {
      fetchMock.mockResolvedValueOnce(response);

      const refusal = await refusalOf(adminRequest("/api/staff/members", schema));

      expect(refusal).toBeInstanceOf(AdminApiError);
      expect(refusal.status).toBe(response.status);
      expect(refusal.code).toBeUndefined();
      expect(refusal.fieldErrors).toBeUndefined();
    }
  });

  it("never carries backend prose a screen could show by accident", async () => {
    fetchMock.mockReturnValueOnce(json({
      type: "urn:quickdish:problem:staff-last-admin",
      title: "stack trace from the backend",
      detail: "Your restaurant needs at least one active administrator.",
      status: 409,
    }, 409, "application/problem+json"));

    const refusal = await refusalOf(adminRequest("/api/staff/members", schema));

    expect(JSON.stringify(refusal)).not.toContain("stack trace");
    expect(refusal.code).toBe("staff-last-admin");
  });
});

describe("a request with no document to read back", () => {
  it("resolves on any success and refuses with the same error shape", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    await expect(adminVoid("/api/staff/members/1/deactivate", { method: "POST" })).resolves.toBeUndefined();

    fetchMock.mockReturnValueOnce(json({ type: "urn:quickdish:problem:staff-self-change", status: 409 }, 409));
    const refusal = await refusalOf(adminVoid("/api/staff/members/1/deactivate", { method: "POST" }));

    expect(refusal.status).toBe(409);
    expect(refusal.code).toBe("staff-self-change");
    expect(fetchMock.mock.calls[0]![1]!.cache).toBe("no-store");
  });
});
