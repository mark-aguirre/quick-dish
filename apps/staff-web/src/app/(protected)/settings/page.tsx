import { SettingsWorkspace } from "../../../features/settings/SettingsWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function SettingsPage() {
  await requireStaffRoute("settings");
  return (
    <div className="qs-page qst-page">
      <SettingsWorkspace />
    </div>
  );
}
