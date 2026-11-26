import { PaymentList } from "../../../features/payments/PaymentList";
import { requireStaffRoute } from "../../../lib/staff-guard";
export default async function PaymentsPage() {
  await requireStaffRoute("payments");
  return <div className="qs-page"><h1 className="qs-page__title">Payments</h1><PaymentList /></div>;
}
