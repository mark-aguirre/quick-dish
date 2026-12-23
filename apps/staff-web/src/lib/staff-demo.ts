import { StaffConfigError } from "./staff-env";

/**
 * Where the "Explore demo" button signs a visitor in, and as whom. Server-only: the password is held in this
 * process and nothing here is ever serialized into a Server Component payload, a response body or a log line.
 *
 * These are the demo **visitor's** details. They are deliberately not the demo administrator's
 * `QUICKDISH_DEMO_EMAIL` / `QUICKDISH_DEMO_ADMIN_PASSWORD`, which the seed tools sign in as to write the demo
 * data; see `docs/runbooks/explore-demo.md`. `QUICKDISH_DEMO_SLUG` is shared on purpose: it is one restaurant.
 */
export interface DemoLoginSettings {
  restaurantSlug: string;
  email: string;
  password: string;
}

/** The demo restaurant when nobody names one. The seed tools default to the same slug. */
const DEFAULT_SLUG = "demo";
/** A login slug as the backend writes them: lowercase words joined by single hyphens, never edge hyphens. */
const SLUG = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const MAX_SLUG_LENGTH = 100;
const MAX_EMAIL_LENGTH = 254;
const MIN_PASSWORD_LENGTH = 12;
const MAX_PASSWORD_LENGTH = 128;

/** Named once per process so an operator sees which variable is wrong without it being repeated per click. */
const warned = new Set<string>();

function warnOnce(variable: string): void {
  if (warned.has(variable)) return;
  warned.add(variable);
  // The name only. A value here would put the demo password in the server log.
  console.warn(`[staff-web] Explore demo is enabled but ${variable} is missing or unusable; the button stays hidden.`);
}

function readSlug(env: NodeJS.ProcessEnv): string {
  const configured = env.QUICKDISH_DEMO_SLUG?.trim().toLowerCase();
  if (!configured) return DEFAULT_SLUG;
  if (configured.length > MAX_SLUG_LENGTH || !SLUG.test(configured)) {
    throw new StaffConfigError("QUICKDISH_DEMO_SLUG must be a restaurant login slug.");
  }
  return configured;
}

/**
 * The configured demo sign-in, or `null` when the feature is off or only half configured. A half-configured
 * deployment hides the button rather than failing at the click, so a visitor never meets a broken control.
 */
export function demoLoginSettings(env: NodeJS.ProcessEnv = process.env): DemoLoginSettings | null {
  if (env.QUICKDISH_DEMO_LOGIN_ENABLED?.trim() !== "true") return null;

  let restaurantSlug: string;
  try {
    restaurantSlug = readSlug(env);
  } catch (error) {
    if (error instanceof StaffConfigError) {
      warnOnce("QUICKDISH_DEMO_SLUG");
      return null;
    }
    throw error;
  }

  const email = env.QUICKDISH_DEMO_VISITOR_EMAIL?.trim();
  if (!email || email.length > MAX_EMAIL_LENGTH) {
    warnOnce("QUICKDISH_DEMO_VISITOR_EMAIL");
    return null;
  }

  const password = env.QUICKDISH_DEMO_VISITOR_PASSWORD;
  if (!password || password.length < MIN_PASSWORD_LENGTH || password.length > MAX_PASSWORD_LENGTH) {
    warnOnce("QUICKDISH_DEMO_VISITOR_PASSWORD");
    return null;
  }

  return { restaurantSlug, email, password };
}

/**
 * Whether the sign-in page should offer the button at all. The check runs on the server, so a deployment with
 * the demo off ships no markup and no hint that the feature exists.
 */
export function demoLoginEnabled(env: NodeJS.ProcessEnv = process.env): boolean {
  return demoLoginSettings(env) !== null;
}

/** Test seam: forgets which variables have already been warned about. */
export function resetDemoConfigWarnings(): void {
  warned.clear();
}
