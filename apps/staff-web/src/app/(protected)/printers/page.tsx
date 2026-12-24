import { PrintersPanel } from "../../../features/settings/PrintersPanel";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function PrintersPage() {
  await requireStaffRoute("printers");
  return (
    <div className="qs-page qst-page">
      <header className="qst-header">
        <div>
          <h1 className="qd-title-accent">Printers</h1>
          <p>The printer each register prints its receipts on, and the roll it takes.</p>
        </div>
      </header>
      <PrintersPanel />
    </div>
  );
}
