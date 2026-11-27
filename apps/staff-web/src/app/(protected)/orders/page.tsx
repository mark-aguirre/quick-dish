import { OrderList } from "../../../features/orders/OrderList";
import type { InitialOrderFilters } from "../../../features/orders/OrderList";
import { ORDER_STATUSES } from "../../../features/orders/OrderFilterPanel";
import { requireStaffRoute } from "../../../lib/staff-guard";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const ISO_DATE = /^\d{4}-\d{2}-\d{2}$/;
type Params = { order?: string | string[]; query?: string | string[]; status?: string | string[]; from?: string | string[]; to?: string | string[]; page?: string | string[] };
type Props = { searchParams?: Promise<Params> };

function value(params: Params | undefined, key: keyof Params): string | undefined {
  const candidate = params?.[key];
  return typeof candidate === "string" ? candidate : undefined;
}

export default async function OrdersPage({ searchParams }: Props = {}) {
  await requireStaffRoute("orders");
  const params = searchParams ? await searchParams : undefined;
  const orderValue = value(params, "order");
  const query = value(params, "query")?.slice(0, 100);
  const statusValue = value(params, "status");
  const fromValue = value(params, "from");
  const toValue = value(params, "to");
  const pageValue = Number.parseInt(value(params, "page") ?? "0", 10);
  const initialFilters: InitialOrderFilters = {
    query,
    status: ORDER_STATUSES.includes(statusValue as (typeof ORDER_STATUSES)[number]) ? statusValue : undefined,
    from: fromValue && ISO_DATE.test(fromValue) ? fromValue : undefined,
    to: toValue && ISO_DATE.test(toValue) ? toValue : undefined,
    page: Number.isSafeInteger(pageValue) && pageValue > 0 ? pageValue : 0,
  };
  return (
    <div className="qs-page qo-page">
      <OrderList initialOrderId={orderValue && UUID.test(orderValue) ? orderValue : undefined} initialFilters={initialFilters} />
    </div>
  );
}
