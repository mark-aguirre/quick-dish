import { describe, expect, it } from "vitest";
import { isApprovedCheckoutUrl, readCheckoutPolicy } from "./checkout-policy";
import type { CheckoutPolicy } from "./checkout-policy";

const PRODUCTION: CheckoutPolicy = { fakeCheckoutBase: null };
const LOCAL: CheckoutPolicy = { fakeCheckoutBase: "http://localhost:3000/fake-checkout" };

describe("isApprovedCheckoutUrl in production", () => {
  it("accepts https on exactly checkout.paymongo.com, with or without a fragment key", () => {
    expect(isApprovedCheckoutUrl("https://checkout.paymongo.com/cs_abc123", PRODUCTION)).toBe(true);
    expect(isApprovedCheckoutUrl("https://checkout.paymongo.com/cs_abc123#c2tfdGVzdA", PRODUCTION)).toBe(true);
    expect(isApprovedCheckoutUrl("https://CHECKOUT.PAYMONGO.COM/cs_abc123", PRODUCTION)).toBe(true);
    expect(isApprovedCheckoutUrl("https://checkout.paymongo.com:443/cs_abc123", PRODUCTION)).toBe(true);
  });

  it.each([
    ["plain http", "http://checkout.paymongo.com/cs_abc"],
    ["a longer host that starts with the approved one", "https://checkout.paymongo.com.evil.example/cs_abc"],
    ["a lookalike prefix", "https://evilcheckout.paymongo.com/cs_abc"],
    ["a subdomain", "https://a.checkout.paymongo.com/cs_abc"],
    ["the apex", "https://paymongo.com/cs_abc"],
    ["credentials that hide another host", "https://checkout.paymongo.com@evil.example/cs_abc"],
    ["credentials on the approved host", "https://user:secret@checkout.paymongo.com/cs_abc"],
    ["another port", "https://checkout.paymongo.com:8443/cs_abc"],
    ["a javascript URL", "javascript:alert(1)"],
    ["a data URL", "data:text/html,<script>alert(1)</script>"],
    ["a protocol-relative URL", "//checkout.paymongo.com/cs_abc"],
    ["a relative path", "/order/abc"],
    ["text that is not a URL", "not a url"],
    ["an empty string", ""],
    ["a backslash trick", "https://evil.example\\@checkout.paymongo.com/cs_abc"],
  ])("rejects %s", (_name, url) => {
    expect(isApprovedCheckoutUrl(url, PRODUCTION)).toBe(false);
  });

  it("rejects values that are not strings", () => {
    expect(isApprovedCheckoutUrl(undefined, PRODUCTION)).toBe(false);
    expect(isApprovedCheckoutUrl(null, PRODUCTION)).toBe(false);
    expect(isApprovedCheckoutUrl({ href: "https://checkout.paymongo.com/x" }, PRODUCTION)).toBe(false);
  });

  it("never accepts the fake origin when the policy has none", () => {
    expect(isApprovedCheckoutUrl("http://localhost:3000/fake-checkout/cs_1", PRODUCTION)).toBe(false);
  });
});

describe("isApprovedCheckoutUrl with a configured local fake checkout", () => {
  it("accepts only the configured origin and path prefix, and still accepts PayMongo", () => {
    expect(isApprovedCheckoutUrl("http://localhost:3000/fake-checkout/cs_1", LOCAL)).toBe(true);
    expect(isApprovedCheckoutUrl("https://checkout.paymongo.com/cs_abc", LOCAL)).toBe(true);
  });

  it.each([
    ["another path", "http://localhost:3000/other/cs_1"],
    ["the base itself without a session id", "http://localhost:3000/fake-checkout"],
    ["a path that only starts with the same letters", "http://localhost:3000/fake-checkout-evil/cs_1"],
    ["a dot-dot escape", "http://localhost:3000/fake-checkout/../admin"],
    ["another port", "http://localhost:3001/fake-checkout/cs_1"],
    ["another loopback name", "http://127.0.0.1:3000/fake-checkout/cs_1"],
    ["another scheme", "https://localhost:3000/fake-checkout/cs_1"],
    ["another host", "http://evil.example:3000/fake-checkout/cs_1"],
    ["credentials", "http://user:pw@localhost:3000/fake-checkout/cs_1"],
  ])("rejects %s", (_name, url) => {
    expect(isApprovedCheckoutUrl(url, LOCAL)).toBe(false);
  });
});

describe("readCheckoutPolicy", () => {
  const base = { QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL: "http://localhost:3000/fake-checkout" };

  it("allows the fake checkout only in the local-e2e profile", () => {
    expect(readCheckoutPolicy({ ...base, QUICKDISH_PROFILE: "local-e2e" })).toEqual({ fakeCheckoutBase: "http://localhost:3000/fake-checkout" });
    expect(readCheckoutPolicy({ ...base, QUICKDISH_PROFILE: "LOCAL-E2E" })).toEqual({ fakeCheckoutBase: "http://localhost:3000/fake-checkout" });
  });

  it("ignores the fake base without the profile, in other profiles and in production", () => {
    expect(readCheckoutPolicy(base)).toEqual(PRODUCTION);
    expect(readCheckoutPolicy({ ...base, QUICKDISH_PROFILE: "" })).toEqual(PRODUCTION);
    expect(readCheckoutPolicy({ ...base, QUICKDISH_PROFILE: "test" })).toEqual(PRODUCTION);
    expect(readCheckoutPolicy({ ...base, QUICKDISH_PROFILE: "production" })).toEqual(PRODUCTION);
    expect(readCheckoutPolicy({ ...base, QUICKDISH_PROFILE: "local-e2e,prod" })).toEqual(PRODUCTION);
    expect(readCheckoutPolicy({ ...base, QUICKDISH_PROFILE: "local-e2e, production" })).toEqual(PRODUCTION);
  });

  it("needs a configured loopback base without credentials, query or fragment", () => {
    const env = { QUICKDISH_PROFILE: "local-e2e" };
    expect(readCheckoutPolicy(env)).toEqual(PRODUCTION);
    for (const bad of [
      "",
      "not a url",
      "http://evil.example/fake-checkout",
      "https://checkout.paymongo.com/fake",
      "ftp://localhost/fake",
      "http://user:pw@localhost:3000/fake-checkout",
      "http://localhost:3000/fake-checkout?x=1",
      "http://localhost:3000/fake-checkout#frag",
    ]) {
      expect(readCheckoutPolicy({ ...env, QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL: bad })).toEqual(PRODUCTION);
    }
  });

  it("accepts the loopback names the API accepts and drops a trailing slash", () => {
    const env = { QUICKDISH_PROFILE: "local-e2e" };
    expect(readCheckoutPolicy({ ...env, QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL: "http://127.0.0.1:4010/fake/" })).toEqual({ fakeCheckoutBase: "http://127.0.0.1:4010/fake" });
    expect(readCheckoutPolicy({ ...env, QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL: "http://[::1]:4010/fake" })).toEqual({ fakeCheckoutBase: "http://[::1]:4010/fake" });
    expect(readCheckoutPolicy({ ...env, QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL: "https://order.localtest.me:8443/fake" })).toEqual({ fakeCheckoutBase: "https://order.localtest.me:8443/fake" });
  });
});
