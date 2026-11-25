import { forbidden, redirect } from "next/navigation";
import { homePathFor } from "../../lib/staff-access";
import { requireStaffSession } from "../../lib/staff-guard";

/** The console has no dashboard yet: each role starts on its first area. */
export default async function StaffHome() {
  const session = await requireStaffSession();
  const home = homePathFor(session.profile.roles);
  if (!home) forbidden();
  redirect(home);
}