import { forbidden } from "next/navigation";
import { RoleHome } from "../../../features/home/RoleHome";
import { roleHomeFor } from "../../../lib/staff-access";
import { requireStaffRoute } from "../../../lib/staff-guard";

/** The tile launcher. Only the roles the `home` route grants reach it; everyone else starts on an area. */
export default async function RoleHomePage() {
  const session = await requireStaffRoute("home");
  const id = roleHomeFor(session.profile.roles);
  if (!id) forbidden();
  return <RoleHome id={id} profile={session.profile} />;
}
