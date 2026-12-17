import { TabsWorkspace } from "../../../features/tabs/TabsWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function TabsPage() {
  await requireStaffRoute("tabs");
  return (
    <div className="qs-page qtb-page">
      <TabsWorkspace />
    </div>
  );
}
