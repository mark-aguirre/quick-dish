// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  CASHIER_PROFILE,
  KITCHEN_PROFILE,
  MANAGER_PROFILE,
  STAFF_ORIGIN,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  useStaffEnvironment,
} from "../../../../test/session-fixtures";
import { GET, POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const REGISTER_ID = "44444444-5555-4666-8777-888888888888";
const JOB_ID = "11111111-2222-4333-8444-555555555555";

const ctx = (path?: string[]) => ({ params: Promise.resolve(path === undefined ? {} : { path }) });

function get(cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/printing`, sameOriginInit("GET", cookie));
}

function post(cookie = sessionCookies(CASHIER_PROFILE)): Request {
  return new Request(`${STAFF_ORIGIN}/api/printing`, {
    ...sameOriginInit("POST", cookie, { "content-type": "application/json" }),
    body: JSON.stringify({ clientRequestId: JOB_ID }),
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

describe("the printing proxy route", () => {
  it("reads the printers paired to one register, which every receipt path asks for first", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse([]));

    const response = await GET(get(), ctx(["registers", REGISTER_ID, "printers"]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname)
      .toBe(`/api/staff/v1/registers/${REGISTER_ID}/printers`);
  });

  it.each([
    ["queueing a document", ["jobs"], "/api/staff/v1/print-jobs"],
    ["reporting what the device did", ["jobs", JOB_ID, "result"], `/api/staff/v1/print-jobs/${JOB_ID}/result`],
    ["sending a failed one again", ["jobs", JOB_ID, "retry"], `/api/staff/v1/print-jobs/${JOB_ID}/retry`],
  ])("dispatches %s", async (_name, path, expected) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await POST(post(), ctx(path as string[]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0]![0])).pathname).toBe(expected);
  });

  it("pairs a printer for a shift lead and refuses the cashier who prints on it", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const path = ["registers", REGISTER_ID, "printers"];

    const paired = await POST(post(sessionCookies(MANAGER_PROFILE)), ctx([...path]));
    expect(paired.status).toBe(200);

    const refused = await POST(post(sessionCookies(CASHIER_PROFILE)), ctx([...path]));
    expect(refused.status).toBe(403);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("lets the kitchen queue its own ticket, because the board prints one", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await POST(post(sessionCookies(KITCHEN_PROFILE)), ctx(["jobs"]));

    expect(response.status).toBe(200);
  });

  it.each([
    ["an unknown job action", ["jobs", JOB_ID, "cancel"]],
    ["a traversal attempt", ["..", "settings"]],
    ["an id that is not a uuid", ["jobs", "7", "retry"]],
    ["a printer path with no register", ["registers", "printers"]],
  ])("answers its own 404 for %s and never calls the backend", async (_name, path) => {
    const response = await POST(post(), ctx([...path]));

    expect(response.status).toBe(404);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:not-found", status: 404 });
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
