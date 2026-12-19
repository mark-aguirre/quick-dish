import { ShiftWorkspace } from "../../../features/shift/ShiftWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function ShiftPage() {
  const session = await requireStaffRoute("shift");
  return <div className="qs-page qsh-page"><ShiftWorkspace roles={session.profile.roles} /></div>;
}
