// @vitest-environment node
import { NextResponse } from "next/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ADMIN_PROFILE, ACCESS_TOKEN, NEW_ACCESS_TOKEN, REFRESH_TOKEN, TEST_SECRET, useStaffEnvironment } from "../test/session-fixtures";
import { StaffConfigError } from "./staff-env";
import { clearSessionCookies, openStaffSession, readCookie, sealStaffSession, setSessionCookies } from "./staff-session";

const NOW_MS = Date.UTC(2026, 10, 24, 9, 0, 0);
const NOW_S = Math.floor(NOW_MS / 1000);

beforeEach(() => {
  useStaffEnvironment();
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(NOW_MS);
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllEnvs();
});

const data = { profile: ADMIN_PROFILE, restaurantSlug: "casa-verde", expiresAt: NOW_S + 3600 };

describe("profile session cookie value", () => {
  it("round-trips the profile, roles and restaurant slug", () => {
    expect(openStaffSession(sealStaffSession(data))).toEqual(data);
  });

  it("is encrypted: neither the email nor the roles are readable", () => {
    const sealed = sealStaffSession(data);
    expect(sealed).not.toContain("owner@casa-verde");
    expect(Buffer.from(sealed.replaceAll(".", ""), "base64url").toString("utf8")).not.toContain("ADMIN");
  });

  it("is rejected when any part is changed", () => {
    const sealed = sealStaffSession(data);
    const [version, iv, ciphertext, tag] = sealed.split(".");
    const flip = (value: string) => `${value.slice(0, -2)}${value.endsWith("AA") ? "BB" : "AA"}`;
    expect(openStaffSession(`${version}.${iv}.${flip(ciphertext)}.${tag}`)).toBeNull();
    expect(openStaffSession(`${version}.${iv}.${ciphertext}.${flip(tag)}`)).toBeNull();
    expect(openStaffSession(`${version}.${flip(iv)}.${ciphertext}.${tag}`)).toBeNull();
    expect(openStaffSession(`v2.${iv}.${ciphertext}.${tag}`)).toBeNull();
  });

  it("cannot be forged with a promoted role by a client that lacks the secret", () => {
    const forged = sealStaffSession({ ...data, profile: { ...ADMIN_PROFILE, roles: ["KITCHEN"] } });
    vi.stubEnv("QUICKDISH_STAFF_SESSION_SECRET", Buffer.alloc(48, 9).toString("base64"));
    expect(openStaffSession(forged)).toBeNull();
  });

  it("is rejected once expired", () => {
    const sealed = sealStaffSession({ ...data, expiresAt: NOW_S + 10 });
    vi.setSystemTime(NOW_MS + 11_000);
    expect(openStaffSession(sealed)).toBeNull();
  });

  it.each([undefined, "", "garbage", "v1..", "v1.a.b", "v1.a.b.c.d"])("ignores %j", (value) => {
    expect(openStaffSession(value)).toBeNull();
  });

  it("refuses to seal or open without a strong secret", () => {
    const sealed = sealStaffSession(data);
    vi.stubEnv("QUICKDISH_STAFF_SESSION_SECRET", "short");
    expect(() => sealStaffSession(data)).toThrow(StaffConfigError);
    expect(() => openStaffSession(sealed)).toThrow(StaffConfigError);
    vi.stubEnv("QUICKDISH_STAFF_SESSION_SECRET", TEST_SECRET);
  });
});

describe("session cookies", () => {
  const credentials = { accessToken: NEW_ACCESS_TOKEN, refreshToken: REFRESH_TOKEN, expiresInSeconds: 900, profile: ADMIN_PROFILE };

  function cookies(response: Response) {
    return Object.fromEntries(response.headers.getSetCookie().map((header) => [header.slice(0, header.indexOf("=")), header]));
  }

  it("sets the access, refresh and profile cookies HttpOnly, Secure, SameSite=Strict, host-only", () => {
    const response = NextResponse.json({});
    setSessionCookies(response, credentials, "casa-verde");
    const set = cookies(response);
    expect(Object.keys(set).sort()).toEqual(["qd_staff_access", "qd_staff_refresh", "qd_staff_session"]);
    for (const header of Object.values(set)) {
      expect(header).toMatch(/;\s*HttpOnly/i);
      expect(header).toMatch(/;\s*Secure/i);
      expect(header).toMatch(/;\s*SameSite=strict/i);
      expect(header).toMatch(/;\s*Path=\//i);
      expect(header).not.toMatch(/Domain=/i);
    }
  });

  it("expires the access cookie in 15 minutes and the others in 30 days", () => {
    const response = NextResponse.json({});
    setSessionCookies(response, credentials, "casa-verde");
    const set = cookies(response);
    expect(set.qd_staff_access).toMatch(/Max-Age=900(;|$)/);
    expect(set.qd_staff_refresh).toMatch(/Max-Age=2592000(;|$)/);
    expect(set.qd_staff_session).toMatch(/Max-Age=2592000(;|$)/);
  });

  it("never lets the access cookie outlive 15 minutes even if the backend claims longer", () => {
    const response = NextResponse.json({});
    setSessionCookies(response, { ...credentials, expiresInSeconds: 86_400 }, "casa-verde");
    expect(cookies(response).qd_staff_access).toMatch(/Max-Age=900(;|$)/);
  });

  it("keeps the normalized slug and profile only inside the encrypted session cookie", () => {
    const response = NextResponse.json({});
    setSessionCookies(response, credentials, "casa-verde");
    const set = cookies(response);
    const value = decodeURIComponent(set.qd_staff_session.split(";")[0].split("=")[1]);
    expect(openStaffSession(value)).toEqual({ profile: ADMIN_PROFILE, restaurantSlug: "casa-verde", expiresAt: NOW_S + 2_592_000 });
    expect(set.qd_staff_access).not.toContain("casa-verde");
    expect(set.qd_staff_refresh).not.toContain("casa-verde");
  });

  it("clears all three cookies with the same attributes", () => {
    const response = NextResponse.json({});
    clearSessionCookies(response);
    const set = cookies(response);
    expect(Object.keys(set).sort()).toEqual(["qd_staff_access", "qd_staff_refresh", "qd_staff_session"]);
    for (const header of Object.values(set)) {
      expect(header).toMatch(/Max-Age=0|Expires=Thu, 01 Jan 1970/i);
      expect(header).toMatch(/HttpOnly/i);
      expect(header).toMatch(/SameSite=strict/i);
      expect(header).toMatch(/Secure/i);
    }
  });

  it("reads a cookie from the request header", () => {
    const request = new Request("https://staff.quickdish.test/", { headers: { cookie: `a=1; qd_staff_access=${ACCESS_TOKEN}; b=2` } });
    expect(readCookie(request, "qd_staff_access")).toBe(ACCESS_TOKEN);
    expect(readCookie(request, "qd_staff_refresh")).toBeUndefined();
  });
});
