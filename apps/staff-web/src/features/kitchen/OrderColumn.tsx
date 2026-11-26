import type { KitchenOrder } from "./kitchen-schema";
import { OrderTicket } from "./OrderTicket";

export function OrderColumn({
  title,
  orders,
  busyId,
  onAdvance,
}: {
  title: string;
  orders: KitchenOrder[];
  busyId?: string;
  onAdvance: (order: KitchenOrder, target: string) => void;
}) {
  const columnId = title.toLowerCase();
  return (
    <section className="qk-column" aria-labelledby={`column-${columnId}`} data-kitchen-column={columnId}>
      <header className="qk-column__header">
        <h2 id={`column-${columnId}`} tabIndex={-1}>{title}</h2>
        <span aria-label={`${orders.length} orders`}>{orders.length}</span>
      </header>
      {orders.length === 0
        ? <p className="qk-column__empty">No orders</p>
        : (
          <div className="qk-stack">
            {orders.map((order) => (
              <OrderTicket
                key={order.id}
                order={order}
                busy={busyId === order.id}
                onAdvance={onAdvance}
              />
            ))}
          </div>
        )}
    </section>
  );
}
