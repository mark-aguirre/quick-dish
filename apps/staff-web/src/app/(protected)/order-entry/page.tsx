import { OrderEntryWorkspace } from "../../../features/order-entry/OrderEntryWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function OrderEntryPage() {
  await requireStaffRoute("order-entry");
  return (
    <div className="qs-page qoe-page">
      <OrderEntryWorkspace />
    </div>
  );
}
