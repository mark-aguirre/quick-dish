import { PaymentWorkspace } from "../../../features/payments/PaymentList";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function PaymentsPage() {
  await requireStaffRoute("payments");
  return <div className="qs-page qp-page"><PaymentWorkspace /></div>;
}
