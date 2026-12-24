import { RegistersPanel } from "../../../features/settings/RegistersPanel";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function RegistersPage() {
  await requireStaffRoute("registers");
  return (
    <div className="qs-page qst-page">
      <header className="qst-header">
        <div>
          <h1 className="qd-title-accent">Registers</h1>
          <p>The drawers this restaurant runs. A cashier chooses one when they open a shift.</p>
        </div>
      </header>
      <RegistersPanel />
    </div>
  );
}
