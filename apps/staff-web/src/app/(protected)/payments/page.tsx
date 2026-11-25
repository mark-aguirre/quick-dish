import { ScreenPlaceholder } from "../../../components/ScreenPlaceholder";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function PaymentsPage() {
  await requireStaffRoute("payments");
  return <ScreenPlaceholder routeId="payments" />;
}