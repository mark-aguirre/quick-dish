import { ALL_STATIONS, DEFAULT_STATION, type StationFilter } from "./kitchen-prefs";
import type { KitchenDestinationTicket, KitchenOrder, KitchenStation } from "./kitchen-schema";

export type KitchenStage = "new" | "preparing";
export type FulfillmentFilter = "all" | "dine-in" | "takeaway";

/** What the kitchen board itself is called wherever a board needs a name of its own. */
export const KITCHEN_BOARD_NAME = "Kitchen";

/**
 * The order's tickets: one per board that has work on it. An order read from a server that has not shipped
 * tickets yet carries none, and that reads as the single kitchen ticket every order used to be, so the board
 * keeps working through a staged deploy rather than emptying.
 */
export function ticketsOf(order: KitchenOrder): readonly KitchenDestinationTicket[] {
  if (order.tickets.length > 0) return order.tickets;
  return [{ stationId: null, stationName: null, status: order.status === "NEW" ? "NEW" : "PREPARING" }];
}

function worksTicket(ticket: KitchenDestinationTicket, board: StationFilter): boolean {
  if (board === ALL_STATIONS) return true;
  if (board === DEFAULT_STATION) return ticket.stationId === null;
  return ticket.stationId === board;
}

/** Whether any of this order's kitchen-board lines was cooked under the named station. */
function groupsKitchenLines(order: Pick<KitchenOrder, "items">, stationId: string): boolean {
  return order.items.some((item) => item.destination === "KITCHEN_BOARD" && item.stationId === stationId);
}

/**
 * The one ticket the selected board works, or nothing when that board has no work on this order. A station
 * whose work is acknowledged on the kitchen board keeps being the grouping label it has always been: picking it
 * works that order's kitchen-board ticket, so every live station stays a usable filter after this feature
 * ships and a restaurant that has configured nothing loses nothing.
 */
export function ticketForStation(
  order: KitchenOrder,
  board: StationFilter,
): KitchenDestinationTicket | undefined {
  const tickets = ticketsOf(order);
  if (board === ALL_STATIONS) return tickets.length === 1 ? tickets[0] : undefined;
  const own = tickets.find((ticket) => worksTicket(ticket, board));
  if (own || board === DEFAULT_STATION) return own;
  return groupsKitchenLines(order, board)
    ? tickets.find((ticket) => ticket.stationId === null)
    : undefined;
}

/**
 * How far the selected board has got with this order. On one board it is that board's ticket; on every board
 * it is New only while no ticket has been started, which keeps the two columns a cook reads sensible.
 */
export function stageFor(order: KitchenOrder, board: StationFilter = ALL_STATIONS): KitchenStage {
  const selected = board === ALL_STATIONS ? undefined : ticketForStation(order, board);
  if (selected) return selected.status === "NEW" ? "new" : "preparing";
  return ticketsOf(order).every((ticket) => ticket.status === "NEW") ? "new" : "preparing";
}

/**
 * One board's lines of this order. A line that needs no ticket is on no board at all. A station id reads the
 * line's own station whatever destination it carries, so filtering by a station whose work stays on the
 * kitchen board narrows that board to its lines exactly as it did before destinations existed.
 */
export function itemsForStation(
  order: Pick<KitchenOrder, "items">,
  board: StationFilter,
): KitchenOrder["items"] {
  const prepared = order.items.filter((item) => item.destination !== "NO_TICKET");
  if (board === ALL_STATIONS) return prepared;
  if (board === DEFAULT_STATION) return prepared.filter((item) => item.destination === "KITCHEN_BOARD");
  return prepared.filter((item) => item.stationId === board);
}

/** The action row of one ticket: the two-tap flow, per board. */
export interface TicketAction {
  /** Which ticket this row moves; null is the kitchen board's. */
  stationId: string | null;
  /** The board this ticket belongs to, named only when the order has work on more than one. */
  boardName: string | null;
  label: "Start order" | "Complete order";
  target: "PREPARING" | "COMPLETED";
}

/**
 * What a cook can tap on this order from the selected board. One board shows only its own ticket; the every-board
 * view shows a row per ticket, each naming its board, because that board is where a single-tablet restaurant
 * works and a row that did not name its ticket would be refused.
 */
export function ticketActionsFor(order: KitchenOrder, board: StationFilter): readonly TicketAction[] {
  const tickets = ticketsOf(order);
  const named = tickets.length > 1;
  const selected = board === ALL_STATIONS
    ? tickets
    : [ticketForStation(order, board)].filter((ticket): ticket is KitchenDestinationTicket => ticket !== undefined);
  return selected
    .filter((ticket) => ticket.status !== "COMPLETED")
    .map((ticket) => ({
      stationId: ticket.stationId,
      boardName: named ? ticket.stationName ?? KITCHEN_BOARD_NAME : null,
      ...(ticket.status === "NEW"
        ? { label: "Start order" as const, target: "PREPARING" as const }
        : { label: "Complete order" as const, target: "COMPLETED" as const }),
    }));
}

/** Identifies one tap: two boards may work the same order at the same moment. */
export function transitionKey(orderId: string, stationId: string | null): string {
  return `${orderId}:${stationId ?? DEFAULT_STATION}`;
}

/**
 * The ticket selector of a transition body. An order with one ticket sends none, which is the payload every
 * client sent before tickets existed and the one a server that predates them accepts; an order with several
 * always names the ticket it means, null included, because absent would be refused.
 */
export function ticketSelector(order: KitchenOrder, stationId: string | null): { stationId?: string | null } {
  return ticketsOf(order).length > 1 ? { stationId } : {};
}

/**
 * The stations a device can be set to. A station that keeps a board of its own is one; so is a station whose
 * work is acknowledged on the kitchen board, which stays the grouping filter it has always been. Only a station
 * that needs no ticket is left out, because no order ever reaches a cook under it.
 */
export function boardStations(stations: readonly KitchenStation[]): readonly KitchenStation[] {
  return stations.filter((station) => station.destination !== "NO_TICKET");
}

/** How a station reads in the board picker, which says whether picking it is a board or a filter of one. */
export function boardOptionLabel(station: KitchenStation): string {
  return station.destination === "SEPARATE_BOARD"
    ? `${station.name} (own board)`
    : `${station.name} (kitchen board)`;
}

/**
 * Whether this food is carried out. The order's own channel says so now that a counter sale records one; the
 * table-label reading stays beneath it for the restaurants that named a table after the counter before the
 * channel existed, and for a board read from a server that has not shipped the field yet.
 */
export function isTakeaway(order: Pick<KitchenOrder, "channel" | "tableNumber">): boolean {
  if (order.channel === "TAKEOUT") return true;
  return /take[ -]?away|pickup|pick-up/i.test(order.tableNumber);
}

export function fulfillmentLabel(order: KitchenOrder): string {
  return isTakeaway(order) ? "Takeaway" : "Dine-in";
}

/**
 * Whether the selected board has work on this order. `all` matches everything, `default` matches the kitchen
 * board's ticket, and a station id matches that station's own ticket. An order split across two boards stays
 * visible on both until each of them completes its own ticket, which is what the cooks need.
 */
export function servesStation(order: KitchenOrder, stationId: StationFilter): boolean {
  if (stationId === ALL_STATIONS) return true;
  // A board that has finished its own ticket is done with this order even while another board cooks on, so the
  // order leaves that board and stays on the others.
  const ticket = ticketForStation(order, stationId);
  return ticket !== undefined && ticket.status !== "COMPLETED";
}

export function matchesKitchenOrder(
  order: KitchenOrder,
  query: string,
  fulfillment: FulfillmentFilter,
  stationId: StationFilter = ALL_STATIONS,
): boolean {
  if (!servesStation(order, stationId)) return false;
  if (fulfillment === "takeaway" && !isTakeaway(order)) return false;
  if (fulfillment === "dine-in" && isTakeaway(order)) return false;

  const normalized = query.trim().toLocaleLowerCase();
  if (!normalized) return true;
  const searchText = [
    order.orderNumber,
    order.tableNumber,
    fulfillmentLabel(order),
    ...itemsForStation(order, stationId).map((item) => item.name),
  ].join(" ").toLocaleLowerCase();
  return searchText.includes(normalized);
}

function elapsedMinutes(iso: string | null, now: number): number | null {
  if (!iso) return null;
  const timestamp = Date.parse(iso);
  if (!Number.isFinite(timestamp)) return null;
  return Math.max(0, Math.floor((now - timestamp) / 60_000));
}

/**
 * How long a ticket has been waiting, in the units a cook counts in. Past the hour it rolls over, because a
 * raw minute count stops being a number anyone reads: an order left open overnight printed "38407 min ago".
 */
export function orderRelativeTime(order: KitchenOrder, now: number): string {
  const minutes = elapsedMinutes(order.releasedAt, now);
  if (minutes === null) return "Received time unavailable";
  if (minutes < 1) return "just now";
  if (minutes < 60) return `${minutes} min ago`;
  const hours = Math.floor(minutes / 60);
  if (hours < 24) {
    const remainder = minutes % 60;
    return remainder === 0 ? `${hours}h ago` : `${hours}h ${remainder}m ago`;
  }
  const days = Math.floor(hours / 24);
  return `${days}d ${hours % 24}h ago`;
}

export function lastUpdatedLabel(lastUpdatedAt: number | null, now: number): string {
  if (lastUpdatedAt === null) return "Not synced yet";
  const minutes = Math.max(0, Math.floor((now - lastUpdatedAt) / 60_000));
  if (minutes < 1) return "Updated just now";
  if (minutes === 1) return "Updated 1 min ago";
  if (minutes < 60) return `Updated ${minutes} min ago`;
  return `Last updated at ${new Intl.DateTimeFormat("en-PH", {
    hour: "numeric",
    minute: "2-digit",
  }).format(lastUpdatedAt)}`;
}
