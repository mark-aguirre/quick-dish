import type { StaffRole } from "./staff-access";
import { StaffConfigError } from "./staff-env";

/**
 * Which demo a visitor chose on the sign-in page. One experience is one server-configured account; the
 * browser only ever knows which of three same-origin paths to post to.
 */
export type DemoExperience = "admin" | "cashier" | "kitchen";

/**
 * Where a demo choice signs a visitor in, and as whom. Server-only: the password is held in this process and
 * nothing here is ever serialized into a Server Component payload, a response body or a log line.
 *
 * These are the demo **visitor's** details. They are deliberately not the demo administrator's
 * `QUICKDISH_DEMO_EMAIL` / `QUICKDISH_DEMO_ADMIN_PASSWORD`, which the seed tools sign in as to write the demo
 * data; see `docs/runbooks/explore-demo.md`. `QUICKDISH_DEMO_SLUG` is shared on purpose: it is one restaurant.
 */
export interface DemoLoginSettings {
  experience: DemoExperience;
  restaurantSlug: string;
  email: string;
  password: string;
  /** The exact role set the API issues for this experience. A session that differs is refused, not trusted. */
  expectedRoles: readonly StaffRole[];
}

interface ExperienceConfig {
  emailVariable: string;
  passwordVariable: string;
  expectedRoles: readonly StaffRole[];
  /**
   * Whether leaving this experience out is a deployment choice rather than a mistake. The admin visitor is
   * what `QUICKDISH_DEMO_LOGIN_ENABLED` has always promised, so its absence is still worth an operator's
   * attention; a station account nobody configured is not, and must not add a log line to a deployment that
   * is already correct.
   */
  optional: boolean;
}

/**
 * The three experiences in display order, with the variables that configure each. Admin keeps the original
 * variable names, so a deployment that only configured the read-only visitor behaves exactly as before and
 * the other two choices simply never appear.
 */
const EXPERIENCES: ReadonlyArray<readonly [DemoExperience, ExperienceConfig]> = [
  ["admin", { emailVariable: "QUICKDISH_DEMO_VISITOR_EMAIL", passwordVariable: "QUICKDISH_DEMO_VISITOR_PASSWORD", expectedRoles: ["DEMO"], optional: false }],
  ["cashier", { emailVariable: "QUICKDISH_DEMO_CASHIER_EMAIL", passwordVariable: "QUICKDISH_DEMO_CASHIER_PASSWORD", expectedRoles: ["DEMO", "CASHIER"], optional: true }],
  ["kitchen", { emailVariable: "QUICKDISH_DEMO_KITCHEN_EMAIL", passwordVariable: "QUICKDISH_DEMO_KITCHEN_PASSWORD", expectedRoles: ["DEMO", "KITCHEN"], optional: true }],
];

/** The experiences a visitor may be offered, in the order the sign-in page stacks them. */
export const DEMO_EXPERIENCES: readonly DemoExperience[] = EXPERIENCES.map(([experience]) => experience);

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
  console.warn(`[staff-web] Explore demo is enabled but ${variable} is missing or unusable; the choice stays hidden.`);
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
 * The configured sign-in for one experience, or `null` when the feature is off or that experience is only
 * half configured. A half-configured choice is hidden rather than failing at the click, so a visitor never
 * meets a broken control. Each experience resolves on its own: a missing kitchen account leaves the others
 * working.
 */
export function demoLoginSettings(experience: DemoExperience, env: NodeJS.ProcessEnv = process.env): DemoLoginSettings | null {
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

  const config = EXPERIENCES.find(([candidate]) => candidate === experience)?.[1];
  if (!config) return null;

  // An optional experience nobody started configuring is silent; one that was started and left half written
  // is reported, because that is an operator's mistake either way.
  const started = !config.optional || Boolean(env[config.emailVariable]?.trim()) || Boolean(env[config.passwordVariable]);

  const email = env[config.emailVariable]?.trim();
  if (!email || email.length > MAX_EMAIL_LENGTH) {
    if (started) warnOnce(config.emailVariable);
    return null;
  }

  // The address resolved, so this experience was certainly started: a bad password here is always reported.
  const password = env[config.passwordVariable];
  if (!password || password.length < MIN_PASSWORD_LENGTH || password.length > MAX_PASSWORD_LENGTH) {
    warnOnce(config.passwordVariable);
    return null;
  }

  return { experience, restaurantSlug, email, password, expectedRoles: config.expectedRoles };
}

/**
 * The experiences this deployment can actually sign a visitor in to, in display order. The check runs on the
 * server, so the sign-in page ships markup only for the choices that work.
 */
export function demoExperiencesAvailable(env: NodeJS.ProcessEnv = process.env): DemoExperience[] {
  return DEMO_EXPERIENCES.filter((experience) => demoLoginSettings(experience, env) !== null);
}

/**
 * Whether the sign-in page should offer the demo at all, meaning at least one experience resolves. A
 * deployment with the demo off ships no markup and no hint that the feature exists.
 */
export function demoLoginEnabled(env: NodeJS.ProcessEnv = process.env): boolean {
  return demoExperiencesAvailable(env).length > 0;
}

/** Test seam: forgets which variables have already been warned about. */
export function resetDemoConfigWarnings(): void {
  warned.clear();
}
