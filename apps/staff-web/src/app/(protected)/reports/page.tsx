import { ReportsWorkspace } from "../../../features/reports/ReportsWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function ReportsPage() {
  await requireStaffRoute("reports");
  return <div className="qs-page qr-page"><ReportsWorkspace /></div>;
}
