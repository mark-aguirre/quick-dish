const LOCAL_API_BASE_URL = "http://localhost:8080";
const MIN_SECRET_BYTES = 32;
const BASE64 = /^[A-Za-z0-9+/_-]+={0,2}$/;

/** Server configuration that is missing or unusable. The message never contains the configured value. */
export class StaffConfigError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "StaffConfigError";
  }
}

/**
 * The QuickDish API origin as this server reaches it, read from `QUICKDISH_API_BASE_URL` at call time so no
 * origin is baked into the build. Production never falls back to a local default.
 */
export function staffApiBaseUrl(env: NodeJS.ProcessEnv = process.env): string {
  const configured = env.QUICKDISH_API_BASE_URL?.trim();
  if (!configured) {
    if (env.NODE_ENV === "production") throw new StaffConfigError("QUICKDISH_API_BASE_URL must be set.");
    return LOCAL_API_BASE_URL;
  }
  let url: URL;
  try {
    url = new URL(configured);
  } catch {
    throw new StaffConfigError("QUICKDISH_API_BASE_URL must be an absolute http(s) URL.");
  }
  if ((url.protocol !== "https:" && url.protocol !== "http:") || url.username || url.password || url.search || url.hash) {
    throw new StaffConfigError("QUICKDISH_API_BASE_URL must be an absolute http(s) URL without credentials, query or fragment.");
  }
  return configured;
}

export interface StaffLoginDefaults {
  restaurantSlug: string;
  email: string;
  password: string;
}

/** Test-only form defaults. Production profiles and incomplete settings always return an empty form. */
export function staffLoginDefaults(
  env: Readonly<Record<string, string | undefined>> = process.env,
): StaffLoginDefaults | undefined {
  const profiles = (env.QUICKDISH_PROFILE ?? "")
    .split(",")
    .map((profile) => profile.trim().toLowerCase())
    .filter(Boolean);
  if (!profiles.includes("local-e2e") || profiles.some((profile) => profile === "prod" || profile === "production")) {
    return undefined;
  }

  const restaurantSlug = env.QUICKDISH_E2E_STAFF_RESTAURANT_CODE?.trim();
  const email = env.QUICKDISH_E2E_STAFF_EMAIL?.trim();
  const password = env.QUICKDISH_E2E_STAFF_PASSWORD;
  if (!restaurantSlug || !email || !password || password.trim() === "") return undefined;
  return { restaurantSlug, email, password };
}

/**
 * The key material that protects the profile session cookie: base64 of at least 32 random bytes, separate from
 * the API's JWT secret. There is no default, in any environment.
 */
export function staffSessionSecret(env: NodeJS.ProcessEnv = process.env): Buffer {
  const configured = env.QUICKDISH_STAFF_SESSION_SECRET?.trim();
  if (!configured) throw new StaffConfigError("QUICKDISH_STAFF_SESSION_SECRET must be set.");
  const bytes = BASE64.test(configured) ? Buffer.from(configured, "base64") : Buffer.alloc(0);
  if (bytes.length < MIN_SECRET_BYTES) {
    throw new StaffConfigError(`QUICKDISH_STAFF_SESSION_SECRET must be base64 of at least ${MIN_SECRET_BYTES} random bytes.`);
  }
  return bytes;
}

/** Fails fast, before any backend call, when the server cannot both reach the API and protect a session. */
export function assertStaffConfig(env: NodeJS.ProcessEnv = process.env): void {
  staffApiBaseUrl(env);
  staffSessionSecret(env);
}
