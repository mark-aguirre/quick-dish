import { ChefHat, ClipboardList } from "lucide-react";
import { ALL_STATIONS, type StationFilter } from "./kitchen-prefs";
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
} as const;

interface OrderColumnProps {
  stage: KitchenStage;
  orders: KitchenOrder[];
  /** Which tap is in flight, as a key of order and ticket. */
  busyKey?: string;
  transitionsDisabled: boolean;
  selected: boolean;
  now: number;
  recentIds: ReadonlySet<string>;
  /** Unseen arrivals, shown as a badge on the New column. */
  newBadge?: number;
  onPrint?: (order: KitchenOrder) => void;
  showStations?: boolean;
  /** The board this column belongs to, which decides the lines and the actions each card carries. */
  board?: StationFilter;
  onAdvance: (order: KitchenOrder, target: string, stationId: string | null) => void;
}

export function OrderColumn({
  stage,
  orders,
  busyKey,
  transitionsDisabled,
  selected,
  now,
  recentIds,
  newBadge = 0,
  onPrint,
  showStations = false,
  board = ALL_STATIONS,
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
        {newBadge > 0 && (
          <span
            className="qk-column__badge"
            data-new-badge=""
            aria-label={`${newBadge} ${newBadge === 1 ? "new order" : "new orders"}`}
          >
            {newBadge}
          </span>
        )}
        <span className="qk-column__count" aria-label={`${orders.length} ${details.title.toLocaleLowerCase()}`}>
          {orders.length}
        </span>
      </header>
      {orders.length === 0 ? (
        <div
          className="qk-column__empty"
          tabIndex={stage === "preparing" ? -1 : undefined}
          data-preparing-focus-fallback={stage === "preparing" ? "" : undefined}
        >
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
              busyKey={busyKey}
              transitionsDisabled={transitionsDisabled}
              now={now}
              recent={recentIds.has(order.id)}
              onPrint={onPrint ? () => onPrint(order) : undefined}
              showStations={showStations}
              board={board}
              onAdvance={onAdvance}
            />
          ))}
        </div>
      )}
    </section>
  );
}
