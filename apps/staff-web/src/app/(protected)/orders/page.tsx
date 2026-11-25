import { ScreenPlaceholder } from "../../../components/ScreenPlaceholder";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function OrdersPage() {
  await requireStaffRoute("orders");
  return <ScreenPlaceholder routeId="orders" />;
}