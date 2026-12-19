import { AuditWorkspace } from "../../../features/audit/AuditWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function AuditPage() {
  await requireStaffRoute("audit");
  return <div className="qs-page qau-page"><AuditWorkspace /></div>;
}
