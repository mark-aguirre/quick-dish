import { ChefHat, ClipboardList, ConciergeBell } from "lucide-react";
import type { KitchenOrder } from "./kitchen-schema";
import type { KitchenStage } from "./kitchen-view";
import { OrderTicket } from "./OrderTicket";

const stageDetails = {
  new: {
    title: "New orders",
    emptyTitle: "No new orders",
    emptyCopy: "New confirmed orders will appear here automatically.",
    Icon: ClipboardList,
  },
  preparing: {
    title: "Preparing",
    emptyTitle: "Nothing is being prepared",
    emptyCopy: "Start a new order when the kitchen is ready.",
    Icon: ChefHat,
  },
  ready: {
    title: "Ready to serve",
    emptyTitle: "Nothing is waiting to serve",
    emptyCopy: "Prepared orders will appear here when marked ready.",
    Icon: ConciergeBell,
  },
} as const;

interface OrderColumnProps {
  stage: KitchenStage;
  orders: KitchenOrder[];
  busyId?: string;
  transitionsDisabled: boolean;
  selected: boolean;
  now: number;
  recentIds: ReadonlySet<string>;
  onAdvance: (order: KitchenOrder, target: string) => void;
}

export function OrderColumn({
  stage,
  orders,
  busyId,
  transitionsDisabled,
  selected,
  now,
  recentIds,
  onAdvance,
}: OrderColumnProps) {
  const details = stageDetails[stage];
  const Icon = details.Icon;
  return (
    <section
      id={`kitchen-stage-${stage}`}
      className={`qk-column qk-column--${stage}`}
      aria-labelledby={`column-${stage}`}
      data-kitchen-column={stage}
      data-selected={selected ? "true" : "false"}
    >
      <header className="qk-column__header">
        <h2 id={`column-${stage}`} tabIndex={-1}>
          <Icon aria-hidden="true" />
          <span>{details.title}</span>
        </h2>
        <span className="qk-column__count" aria-label={`${orders.length} ${details.title.toLocaleLowerCase()}`}>
          {orders.length}
        </span>
      </header>
      {orders.length === 0 ? (
        <div className="qk-column__empty" tabIndex={stage === "ready" ? -1 : undefined} data-ready-focus-fallback={stage === "ready" ? "" : undefined}>
          <Icon aria-hidden="true" />
          <strong>{details.emptyTitle}</strong>
          <p>{details.emptyCopy}</p>
        </div>
      ) : (
        <div className="qk-stack">
          {orders.map((order) => (
            <OrderTicket
              key={order.id}
              order={order}
              busy={busyId === order.id}
              transitionsDisabled={transitionsDisabled}
              now={now}
              recent={recentIds.has(order.id)}
              onAdvance={onAdvance}
            />
          ))}
        </div>
      )}
    </section>
  );
}
