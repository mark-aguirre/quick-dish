"use client";

import { useEffect, useMemo, useRef, useState } from "react";
import { adminRequest } from "../shared/admin-api";
import {
  ALL_STATIONS,
  DEFAULT_STATION,
  hasPrinted,
  readPrintedIds,
  recordPrinted,
  type PaperSize,
  type StationFilter,
} from "./kitchen-prefs";
import { kitchenStationListSchema, kitchenTicketOrderSchema } from "./kitchen-schema";
import type { KitchenStation, KitchenTicketOrder } from "./kitchen-schema";

interface KitchenTicketProps {
  orderId: string;
  /** `all`, `default`, or a station id. A station this restaurant does not have falls back to every line. */
  station: StationFilter;
  paper: PaperSize;
  /** Set by the board's auto-print queue, which loads this route in a hidden frame. */
  autoPrint: boolean;
  /** The restaurant this console is signed in to, printed at the head of the sheet. */
  restaurantLabel: string;
}

/** `@page` cannot be chosen by a media query and a thermal roll is not a media type, so each size is a rule. */
const PAGE_RULES: Readonly<Record<PaperSize, string>> = {
  "58mm": "@page { size: 58mm auto; margin: 3mm; }",
  "80mm": "@page { size: 80mm auto; margin: 4mm; }",
  a4: "@page { size: A4; margin: 12mm; }",
};

const time = new Intl.DateTimeFormat("en-PH", { hour: "numeric", minute: "2-digit" });

function clockLabel(iso: string | null): string {
  if (!iso) return "Time unavailable";
  const parsed = Date.parse(iso);
  return Number.isFinite(parsed) ? time.format(parsed) : "Time unavailable";
}

/**
 * One order as a kitchen ticket, sized for a 58 mm or 80 mm thermal roll or an A4 sheet. It carries no money:
 * the component reads neither the total nor the currency, and no line carries a price.
 *
 * The device records the print before the dialog opens, so a cancelled dialog still counts as printed. That
 * is the honest trade: the browser never tells a page whether a sheet came out, and a second copy that claims
 * to be new is worse for a cook holding two of them than one marked a reprint.
 */
export function KitchenTicket({ orderId, station, paper, autoPrint, restaurantLabel }: KitchenTicketProps) {
  const [order, setOrder] = useState<KitchenTicketOrder>();
  const [stations, setStations] = useState<readonly KitchenStation[]>([]);
  const [state, setState] = useState<"loading" | "ready" | "error">("loading");
  const [printedAt] = useState(() => Date.now());
  // Captured before this visit is recorded, so the first visit reads NEW TICKET and every later one REPRINT.
  const [reprint] = useState(() => hasPrinted(orderId, readPrintedIds()));
  const printed = useRef(false);

  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      const [ticket, list] = await Promise.allSettled([
        adminRequest(`/api/kitchen/orders/${orderId}`, kitchenTicketOrderSchema, { signal: controller.signal }),
        adminRequest("/api/kitchen/stations", kitchenStationListSchema, { signal: controller.signal }),
      ]);
      if (controller.signal.aborted) return;
      if (list.status === "fulfilled") setStations(list.value.stations);
      if (ticket.status === "fulfilled") {
        setOrder(ticket.value);
        setState("ready");
      } else {
        setState("error");
      }
    })();
    return () => controller.abort();
  }, [orderId]);

  useEffect(() => {
    if (state !== "ready" || printed.current) return;
    printed.current = true;
    recordPrinted(orderId);
    if (autoPrint) window.print();
  }, [autoPrint, orderId, state]);

  const known = station === ALL_STATIONS
    || station === DEFAULT_STATION
    || stations.some((candidate) => candidate.id === station);
  const filter: StationFilter = known ? station : ALL_STATIONS;
  const stationName = filter === DEFAULT_STATION
    ? "Kitchen (default)"
    : stations.find((candidate) => candidate.id === filter)?.name;

  const lines = useMemo(() => {
    if (!order) return [];
    if (filter === ALL_STATIONS) return order.items;
    if (filter === DEFAULT_STATION) return order.items.filter((item) => item.stationId === null);
    return order.items.filter((item) => item.stationId === filter);
  }, [filter, order]);

  return (
    <main className="qkt" data-paper={paper}>
      <style>{PAGE_RULES[paper]}</style>

      {state === "loading" && <p className="qkt__state" role="status">Loading the ticket…</p>}
      {state === "error" && (
        <div className="qkt__state" role="alert">
          <h1>This ticket could not be loaded</h1>
          <p>The order may have been cancelled, or the kitchen service is unavailable. Try again.</p>
        </div>
      )}

      {state === "ready" && order && (
        <article className="qkt__doc" data-testid="kitchen-ticket">
          <p className="qkt__banner" data-testid="kitchen-ticket-banner">{reprint ? "REPRINT" : "NEW TICKET"}</p>
          <header className="qkt__head">
            <p className="qkt__restaurant">{restaurantLabel}</p>
            <h1 className="qkt__station">{stationName ?? "Kitchen"}</h1>
            {filter !== ALL_STATIONS && stationName && (
              <p className="qkt__filter" data-testid="kitchen-ticket-filter">{stationName} lines only</p>
            )}
          </header>

          <dl className="qkt__facts">
            <div>
              <dt>Order</dt>
              <dd data-testid="kitchen-ticket-order">{order.orderNumber}</dd>
            </div>
            <div>
              <dt>Table</dt>
              <dd>{order.tableNumber}{order.chairNumber ? ` · ${order.chairNumber}` : ""}</dd>
            </div>
            <div>
              <dt>Received</dt>
              <dd>{clockLabel(order.releasedAt)}</dd>
            </div>
            <div>
              <dt>Printed</dt>
              <dd>{time.format(printedAt)}</dd>
            </div>
          </dl>

          {lines.length === 0 ? (
            <p className="qkt__empty">No lines for this station.</p>
          ) : (
            <ul className="qkt__items">
              {lines.map((item, index) => (
                <li key={`${item.name}-${index}`}>
                  <p className="qkt__line">
                    <strong>{item.quantity}×</strong> {item.name}
                  </p>
                  {item.modifiers.length > 0 && (
                    <ul className="qkt__modifiers">
                      {item.modifiers.map((modifier, modifierIndex) => (
                        <li key={`${modifier.group}-${modifierIndex}`}>{modifier.group}: {modifier.name}</li>
                      ))}
                    </ul>
                  )}
                  {item.note && <p className="qkt__note">Note: {item.note}</p>}
                  {item.cancelledQuantity > 0 && (
                    <p className="qkt__cancelled"><s>CANCELLED ×{item.cancelledQuantity}</s></p>
                  )}
                </li>
              ))}
            </ul>
          )}
        </article>
      )}
    </main>
  );
}
