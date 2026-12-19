import {
  ChefHat,
  CircleCheck,
  CircleCheckBig,
  Clock3,
  LoaderCircle,
  NotepadText,
  Printer,
  ShoppingBag,
  Utensils,
} from "lucide-react";
import type { KitchenOrder } from "./kitchen-schema";
import { isTakeaway, orderRelativeTime } from "./kitchen-view";

const actions = {
  NEW: { label: "Start order", target: "PREPARING", Icon: ChefHat },
  ACCEPTED: { label: "Complete order", target: "COMPLETED", Icon: CircleCheckBig },
  PREPARING: { label: "Complete order", target: "COMPLETED", Icon: CircleCheckBig },
  READY: { label: "Complete order", target: "COMPLETED", Icon: CircleCheckBig },
} as const;

interface OrderTicketProps {
  order: KitchenOrder;
  busy: boolean;
  transitionsDisabled: boolean;
  now: number;
  recent?: boolean;
  /** Where "Print ticket" goes: the print route, for the board's station and this device's paper. */
  ticketHref?: string;
  /** Names each line's station, which only helps once the restaurant has more than one. */
  showStations?: boolean;
  onAdvance: (order: KitchenOrder, target: string) => void;
}

export function OrderTicket({
  order,
  busy,
  transitionsDisabled,
  now,
  recent = false,
  ticketHref,
  showStations = false,
  onAdvance,
}: OrderTicketProps) {
  const action = actions[order.status];
  const fulfillmentIsTakeaway = isTakeaway(order);
  const FulfillmentIcon = fulfillmentIsTakeaway ? ShoppingBag : Utensils;
  const orderNumber = order.orderNumber.startsWith("#") ? order.orderNumber : `#${order.orderNumber}`;
  const disabled = busy || transitionsDisabled;

  return (
    <article className={`qk-ticket${recent ? " qk-ticket--new" : ""}`} aria-labelledby={`order-${order.id}`}>
      <header className="qk-ticket__header">
        <div className="qk-ticket__identity">
          <h3 id={`order-${order.id}`}>Order {orderNumber}</h3>
          <p className="qk-ticket__fulfillment">
            <FulfillmentIcon aria-hidden="true" />
            <strong>{order.tableNumber}</strong>
            {order.channel === "TAKEOUT" ? <span className="qk-ticket__channel" data-testid="kitchen-takeout-badge">Takeout</span> : null}
            {order.roundLabel ? <span className="qk-ticket__round">{order.roundLabel}</span> : null}
          </p>
        </div>
        <span className="qk-paid"><CircleCheck aria-hidden="true" /> Paid</span>
      </header>

      <p className="qk-ticket__time">
        <Clock3 aria-hidden="true" />
        <span>{orderRelativeTime(order, now)}</span>
      </p>

      <ul className="qk-items" aria-label={`Items for ${orderNumber}`}>
        {order.items.map((item, index) => (
          <li key={`${item.name}-${index}`}>
            <p className="qk-item__line">
              <strong>{item.quantity}</strong>
              <span aria-hidden="true">×</span>
              <span>{item.name}</span>
              {item.cancelledQuantity > 0 ? <s className="qk-item__cancelled">({item.cancelledQuantity} cancelled)</s> : null}
            </p>
            {showStations ? <p className="qk-item__station">{item.stationName ?? "Kitchen (default)"}</p> : null}
            {item.promotionLabel ? <p className="qk-item__promotion">Promotion item: {item.promotionLabel}</p> : null}
            {item.bundleLabel ? <p className="qk-item__promotion">Bundle: {item.bundleLabel}</p> : null}
            {item.modifiers.length > 0 && (
              <ul className="qk-modifiers" aria-label={`Options for ${item.name}`}>
                {item.modifiers.map((modifier, modifierIndex) => (
                  <li key={`${modifier.group}-${modifierIndex}`}>
                    <span>{modifier.group}:</span> {modifier.name}
                  </li>
                ))}
              </ul>
            )}
            {item.note && (
              <p className="qk-note">
                <NotepadText aria-hidden="true" />
                <span><strong>Note:</strong> {item.note}</span>
              </p>
            )}
          </li>
        ))}
      </ul>

      {ticketHref && (
        <a
          className="qk-ticket__print qd-focusable"
          href={ticketHref}
          target="_blank"
          rel="noopener"
          aria-label={`Print ticket for ${order.orderNumber}`}
        >
          <Printer aria-hidden="true" />
          <span>Print ticket</span>
        </a>
      )}

      <button
        type="button"
        className={`qk-action qk-action--${order.status.toLocaleLowerCase()}`}
        disabled={disabled}
        data-order-action={order.id}
        onClick={() => onAdvance(order, action.target)}
        aria-label={`${action.label} ${order.orderNumber}`}
        aria-busy={busy}
        title={transitionsDisabled ? "Status updates are unavailable while the kitchen is offline" : undefined}
      >
        {busy ? <LoaderCircle className="qk-spin" aria-hidden="true" /> : <action.Icon aria-hidden="true" />}
        <span>{busy ? "Updating..." : action.label}</span>
      </button>
    </article>
  );
}
