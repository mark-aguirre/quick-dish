import { forbidden, redirect } from "next/navigation";
import { canAccessRoute } from "./staff-access";
import type { StaffRouteId } from "./staff-access";
import { getStaffSession } from "./staff-session";
import type { StaffSessionData } from "./staff-session";

export const SESSION_ENDED_PATH = "/login?session=ended";

/**
 * The verified session of this render, or a redirect to the sign-in page. The proxy only checks that cookies
 * exist; this is where the signed profile and its expiry are verified.
 */
export async function requireStaffSession(): Promise<StaffSessionData> {
  const session = await getStaffSession();
  if (!session) redirect(SESSION_ENDED_PATH);
  return session;
}

/**
 * Verifies the session and answers 403 when the person's roles do not include the route. Every protected page
 * calls this itself: a layout does not re-run on client navigation, so it cannot guard the pages inside it.
 */
export async function requireStaffRoute(id: StaffRouteId): Promise<StaffSessionData> {
  const session = await requireStaffSession();
  if (!canAccessRoute(session.profile.roles, id)) forbidden();
  return session;
}