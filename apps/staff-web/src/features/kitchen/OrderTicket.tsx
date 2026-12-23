"use client";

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
import { useDemoControlProps } from "../shared/demo";
import { ALL_STATIONS, type StationFilter } from "./kitchen-prefs";
import type { KitchenOrder } from "./kitchen-schema";
import { isTakeaway, itemsForStation, orderRelativeTime, ticketActionsFor, transitionKey } from "./kitchen-view";

interface OrderTicketProps {
  order: KitchenOrder;
  /** Which tap is in flight, so two boards working one order do not disable each other's button. */
  busyKey?: string;
  transitionsDisabled: boolean;
  now: number;
  recent?: boolean;
  /** Where "Print ticket" goes: the print route, for the board's station and this device's paper. */
  ticketHref?: string;
  /** Names each line's station, which only helps once the restaurant has more than one. */
  showStations?: boolean;
  /** The board this card is on: it decides which lines and which ticket actions the card carries. */
  board?: StationFilter;
  onAdvance: (order: KitchenOrder, target: string, stationId: string | null) => void;
}

export function OrderTicket({
  order,
  busyKey,
  transitionsDisabled,
  now,
  recent = false,
  ticketHref,
  showStations = false,
  board = ALL_STATIONS,
  onAdvance,
}: OrderTicketProps) {
  const demo = useDemoControlProps();
  const actions = ticketActionsFor(order, board);
  const items = itemsForStation(order, board);
  const fulfillmentIsTakeaway = isTakeaway(order);
  const FulfillmentIcon = fulfillmentIsTakeaway ? ShoppingBag : Utensils;
  const orderNumber = order.orderNumber.startsWith("#") ? order.orderNumber : `#${order.orderNumber}`;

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
        {items.map((item, index) => (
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

      <div className="qk-actions">
        {actions.map((action) => {
          const busy = busyKey === transitionKey(order.id, action.stationId);
          const Icon = action.target === "PREPARING" ? ChefHat : CircleCheckBig;
          const text = action.boardName ? `${action.label} · ${action.boardName}` : action.label;
          const name = action.boardName
            ? `${action.label} ${order.orderNumber} for ${action.boardName}`
            : `${action.label} ${order.orderNumber}`;
          return (
            <button
              key={action.stationId ?? "default"}
              type="button"
              className={`qk-action qk-action--${action.target === "PREPARING" ? "new" : "preparing"}`}
              disabled={busy || transitionsDisabled}
              {...demo}
              data-order-action={order.id}
              data-ticket-action={action.stationId ?? "default"}
              onClick={() => onAdvance(order, action.target, action.stationId)}
              aria-label={name}
              aria-busy={busy}
              title={transitionsDisabled ? "Status updates are unavailable while the kitchen is offline" : undefined}
            >
              {busy ? <LoaderCircle className="qk-spin" aria-hidden="true" /> : <Icon aria-hidden="true" />}
              <span>{busy ? "Updating..." : text}</span>
            </button>
          );
        })}
      </div>
    </article>
  );
}
