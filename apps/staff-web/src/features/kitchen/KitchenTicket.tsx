"use client";

import { useEffect, useMemo, useRef, useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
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
import { itemsForStation, KITCHEN_BOARD_NAME } from "./kitchen-view";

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
  const [state, setState] = useState<"loading" | "ready" | "missing" | "error">("loading");
  /** Bumped by the retry button, which is the only way a failed load runs again. */
  const [attempt, setAttempt] = useState(0);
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
        // A 404 is final: the order was cancelled, is unpaid, or belongs to another restaurant. Anything
        // else (5xx, a network drop, an unreadable body) is worth another attempt.
        const notFound = ticket.reason instanceof AdminApiError && ticket.reason.status === 404;
        setState(notFound ? "missing" : "error");
      }
    })();
    return () => controller.abort();
  }, [attempt, orderId]);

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

  const lines = useMemo(() => (order ? itemsForStation(order, filter) : []), [filter, order]);

  // The name the order itself carries wins over the live list, so a station renamed since the order was placed
  // still prints the heading the cook who started it saw.
  const stationName = filter === DEFAULT_STATION
    ? KITCHEN_BOARD_NAME
    : lines.find((item) => item.stationId === filter)?.stationName
      ?? stations.find((candidate) => candidate.id === filter)?.name;

  return (
    <main className="qkt" data-paper={paper}>
      <style>{PAGE_RULES[paper]}</style>

      {state === "loading" && <p className="qkt__state" role="status">Loading the ticket…</p>}
      {state === "missing" && (
        <div className="qkt__state" role="alert">
          <h1>This ticket is no longer available</h1>
          <p>The order may have been cancelled, or it is not one this restaurant can print.</p>
        </div>
      )}
      {state === "error" && (
        <div className="qkt__state" role="alert">
          <h1>This ticket could not be loaded</h1>
          <p>Check the connection, then try again.</p>
          <button type="button" onClick={() => { setState("loading"); setAttempt((count) => count + 1); }}>
            Retry
          </button>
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

          {order.channel === "TAKEOUT" && (
            <p className="qkt__channel" data-testid="kitchen-ticket-channel">TAKEOUT</p>
          )}
          <dl className="qkt__facts">
            <div>
              <dt>Order</dt>
              <dd data-testid="kitchen-ticket-order">{order.orderNumber}</dd>
            </div>
            <div>
              <dt>Table</dt>
              <dd>{order.tableNumber}{order.chairNumber ? ` · ${order.chairNumber}` : ""}{order.roundLabel ? ` · ${order.roundLabel}` : ""}</dd>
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
            <p className="qkt__empty">No lines for this board.</p>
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
