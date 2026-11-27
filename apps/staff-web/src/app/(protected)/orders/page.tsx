import { OrderList } from "../../../features/orders/OrderList";
import { requireStaffRoute } from "../../../lib/staff-guard";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
type Props = { searchParams?: Promise<{ order?: string | string[] }> };

export default async function OrdersPage({ searchParams }: Props = {}) {
  await requireStaffRoute("orders");
  const params = searchParams ? await searchParams : undefined;
  const order = typeof params?.order === "string" && UUID.test(params.order) ? params.order : undefined;
  return <div className="qs-page"><h1 className="qs-page__title">Orders</h1><OrderList initialOrderId={order} /></div>;
}
