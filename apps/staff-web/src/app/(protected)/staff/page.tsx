import { StaffWorkspace } from "../../../features/staff/StaffWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function StaffPage() {
  const session = await requireStaffRoute("staff");
  // The signed-in person's own id, so their row can explain why it offers no access actions.
  return (
    <div className="qs-page qsm-page">
      <StaffWorkspace signedInId={session.profile.id} />
    </div>
  );
}
