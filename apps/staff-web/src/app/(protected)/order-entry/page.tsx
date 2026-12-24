import { OrderEntryWorkspace } from "../../../features/order-entry/OrderEntryWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
type Params = { tab?: string | string[]; held?: string | string[] };
type Props = { searchParams?: Promise<Params> };

/**
 * The counter screen. With `?tab=` it is the same screen in round mode: the cart is sent to that table's tab
 * instead of being sold as its own order, which is how a cashier serves a table that cannot or will not scan.
 * The id is only passed on when it is a well-formed one; anything else is simply no tab, and the screen is the
 * ordinary counter one.
 *
 * With `?held=1` the screen opens on the carts parked at the counter, which is where the launcher's Held orders
 * tile lands: the cashier came here to pick one back up rather than to key a new sale.
 */
export default async function OrderEntryPage({ searchParams }: Props = {}) {
  await requireStaffRoute("order-entry");
  const params = searchParams ? await searchParams : undefined;
  const tab = typeof params?.tab === "string" && UUID.test(params.tab) ? params.tab : undefined;
  const held = params?.held === "1";
  return (
    <div className="qs-page qoe-page">
      <OrderEntryWorkspace {...(tab ? { tabId: tab } : {})} {...(held && !tab ? { openHeldCarts: true } : {})} />
    </div>
  );
}
