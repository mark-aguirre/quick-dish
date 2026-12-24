import { OfflineConflictsPanel } from "../../../features/offline/OfflineConflictsPanel";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function OfflinePage() {
  await requireStaffRoute("offline");
  return (
    <div className="qs-page qof-page">
      <header className="qst-header">
        <div>
          <h1 className="qd-title-accent">Offline queue</h1>
          <p>
            What a terminal took while it could not reach the API and the server would not apply. A refused act
            took no money and wrote nothing.
          </p>
        </div>
      </header>
      <OfflineConflictsPanel />
    </div>
  );
}
