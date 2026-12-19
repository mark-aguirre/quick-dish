import { PrivacyWorkspace } from "../../../features/privacy/PrivacyWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function PrivacyPage() {
  await requireStaffRoute("privacy");
  return <div className="qs-page qpv-page"><PrivacyWorkspace /></div>;
}
