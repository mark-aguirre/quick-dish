/**
 * Which hosted-checkout URLs the customer app may send a diner to. This module is pure (no environment
 * access) so the server routes and the browser apply the same rule. The server reads its configuration with
 * `readCheckoutPolicy` and hands the result to client components as plain data.
 */

const PAYMONGO_CHECKOUT_HOST = "checkout.paymongo.com";
const LOCAL_E2E_PROFILE = "local-e2e";
const PRODUCTION_PROFILES = new Set(["prod", "production"]);
const LOOPBACK_HOSTS = new Set(["localhost", "127.0.0.1", "[::1]", "order.localtest.me"]);

export interface CheckoutPolicy {
  /**
   * The fake gateway's checkout base, for example `http://localhost:3000/fake-checkout`, or `null`. It is
   * set only when the server runs the `local-e2e` profile with a loopback base, never in production.
   */
  fakeCheckoutBase: string | null;
}

/** True only for the URLs a diner may be redirected to: PayMongo's hosted checkout, or the configured local fake. */
export function isApprovedCheckoutUrl(value: unknown, policy: CheckoutPolicy): boolean {
  if (typeof value !== "string" || value.trim() !== value || value === "") return false;
  let url: URL;
  try {
    url = new URL(value);
  } catch {
    return false;
  }
  if (url.username !== "" || url.password !== "") return false;
  if (url.protocol === "https:" && url.hostname === PAYMONGO_CHECKOUT_HOST && url.port === "") return true;
  return matchesFakeCheckout(url, policy.fakeCheckoutBase);
}

function matchesFakeCheckout(url: URL, base: string | null): boolean {
  if (base === null) return false;
  let allowed: URL;
  try {
    allowed = new URL(base);
  } catch {
    return false;
  }
  if (url.origin !== allowed.origin || !LOOPBACK_HOSTS.has(url.hostname)) return false;
  const prefix = `${allowed.pathname.replace(/\/+$/, "")}/`;
  return url.pathname.startsWith(prefix) && url.pathname.length > prefix.length;
}

/**
 * Reads the policy from server environment values. The fake checkout is allowed only when
 * `QUICKDISH_PROFILE` lists `local-e2e` and no production profile, and `QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL`
 * is an http(s) URL on a loopback host without credentials, query or fragment (the same base the API's fake
 * gateway uses). Everything else yields the production policy.
 */
export function readCheckoutPolicy(env: Readonly<Record<string, string | undefined>>): CheckoutPolicy {
  const profiles = (env.QUICKDISH_PROFILE ?? "")
    .split(",")
    .map((profile) => profile.trim().toLowerCase())
    .filter((profile) => profile !== "");
  if (!profiles.includes(LOCAL_E2E_PROFILE) || profiles.some((profile) => PRODUCTION_PROFILES.has(profile))) return { fakeCheckoutBase: null };
  return { fakeCheckoutBase: parseFakeBase(env.QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL) };
}

function parseFakeBase(raw: string | undefined): string | null {
  if (!raw) return null;
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return null;
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") return null;
  if (!LOOPBACK_HOSTS.has(url.hostname) || url.username !== "" || url.password !== "" || url.search !== "" || url.hash !== "") return null;
  return `${url.origin}${url.pathname.replace(/\/+$/, "")}`;
}
