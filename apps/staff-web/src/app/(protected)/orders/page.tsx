import { OrderList } from "../../../features/orders/OrderList";
import { requireStaffRoute } from "../../../lib/staff-guard";
export default async function OrdersPage() {
  await requireStaffRoute("orders");
  return <div className="qs-page"><h1 className="qs-page__title">Orders</h1><OrderList /></div>;
}
