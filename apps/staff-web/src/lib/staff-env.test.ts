// @vitest-environment node
import { afterEach, describe, expect, it, vi } from "vitest";
import { StaffConfigError, staffApiBaseUrl, staffSessionSecret } from "./staff-env";

afterEach(() => vi.unstubAllEnvs());

describe("staff API base URL", () => {
  it("reads the configured origin at call time", () => {
    vi.stubEnv("QUICKDISH_API_BASE_URL", "https://api.example.test");
    expect(staffApiBaseUrl()).toBe("https://api.example.test");
    vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api:8080");
    expect(staffApiBaseUrl()).toBe("http://api:8080");
  });

  it("falls back to localhost only outside production", () => {
    vi.stubEnv("QUICKDISH_API_BASE_URL", "");
    vi.stubEnv("NODE_ENV", "development");
    expect(staffApiBaseUrl()).toBe("http://localhost:8080");
    vi.stubEnv("NODE_ENV", "production");
    expect(() => staffApiBaseUrl()).toThrow(StaffConfigError);
  });

  it.each(["not a url", "ftp://api.example.test", "https://user:pass@api.example.test", "https://api.example.test/?q=1", "https://api.example.test/#x"])(
    "rejects %s",
    (value) => {
      vi.stubEnv("QUICKDISH_API_BASE_URL", value);
      expect(() => staffApiBaseUrl()).toThrow(StaffConfigError);
    },
  );

  it("never echoes the configured value in the error", () => {
    vi.stubEnv("QUICKDISH_API_BASE_URL", "https://user:hunter2@api.example.test");
    expect(() => staffApiBaseUrl()).toThrow(expect.objectContaining({ message: expect.not.stringContaining("hunter2") }));
  });
});

describe("staff session secret", () => {
  it("accepts base64 of at least 32 bytes", () => {
    vi.stubEnv("QUICKDISH_STAFF_SESSION_SECRET", Buffer.alloc(32, 1).toString("base64"));
    expect(staffSessionSecret()).toHaveLength(32);
  });

  it.each([
    ["missing", ""],
    ["31 bytes", Buffer.alloc(31, 1).toString("base64")],
    ["not base64", "this is not base64 !!! this is not base64 !!!"],
  ])("rejects a secret that is %s", (_name, value) => {
    vi.stubEnv("QUICKDISH_STAFF_SESSION_SECRET", value);
    expect(() => staffSessionSecret()).toThrow(StaffConfigError);
  });
});
