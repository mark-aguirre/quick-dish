import { expect, it } from "vitest";
import type { KitchenDestinationTicket, KitchenOrder, KitchenStation } from "./kitchen-schema";
import {
  boardOptionLabel,
  boardStations,
  itemsForStation,
  matchesKitchenOrder,
  servesStation,
  stageFor,
  ticketActionsFor,
  ticketSelector,
  ticketsOf,
  transitionKey,
} from "./kitchen-view";

const BAR = "aaaaaaaa-1111-4111-8111-111111111111";
const GRILL = "bbbbbbbb-2222-4222-8222-222222222222";

type Line = { name: string; destination: KitchenOrder["items"][number]["destination"]; stationId: string | null };

const kitchenLine = (name: string): Line => ({ name, destination: "KITCHEN_BOARD", stationId: null });
const boardLine = (name: string, stationId: string): Line => ({ name, destination: "SEPARATE_BOARD", stationId });
const noTicketLine = (name: string): Line => ({ name, destination: "NO_TICKET", stationId: null });
/** A line cooked at a station whose work is still acknowledged on the one kitchen board. */
const groupedLine = (name: string, stationId: string): Line => ({ name, destination: "KITCHEN_BOARD", stationId });

const ticket = (
  stationId: string | null,
  status: KitchenDestinationTicket["status"] = "NEW",
): KitchenDestinationTicket => ({
  stationId,
  stationName: stationId === BAR ? "Bar" : stationId === GRILL ? "Grill" : null,
  status,
});

function order(
  lines: Line[],
  tickets: KitchenDestinationTicket[],
  overrides: Partial<KitchenOrder> = {},
): KitchenOrder {
  return {
    id: "cccccccc-3333-4333-8333-333333333333",
    orderNumber: "QD-1046",
    tableNumber: "Table 03",
    chairNumber: null,
    roundLabel: null,
    channel: "DINE_IN_QR",
    status: "NEW",
    version: 1,
    totalCentavos: 31000,
    currency: "PHP",
    releasedAt: "2026-11-23T01:00:00Z",
    statusChangedAt: null,
    items: lines.map((line) => ({
      name: line.name,
      quantity: 1,
      note: null,
      cancelledQuantity: 0,
      stationId: line.stationId,
      stationName: line.stationId === BAR ? "Bar" : line.stationId === GRILL ? "Grill" : null,
      destination: line.destination,
      modifiers: [],
    })),
    tickets,
    ...overrides,
  };
}

/** The order a server that has not shipped tickets answers with: lines, and no tickets array. */
const staleServerOrder = (status: KitchenOrder["status"] = "NEW") =>
  order([kitchenLine("Sinigang")], [], { status });

// ------------------------------------------------------------------- the tickets an order is worked as

it("reads an order with no tickets as the single kitchen ticket every order used to be", () => {
  expect(ticketsOf(staleServerOrder())).toEqual([{ stationId: null, stationName: null, status: "NEW" }]);
  expect(ticketsOf(staleServerOrder("PREPARING"))).toEqual([
    { stationId: null, stationName: null, status: "PREPARING" },
  ]);
  // A legacy ACCEPTED or READY order is work in progress, not work nobody has started.
  expect(ticketsOf(staleServerOrder("READY"))[0].status).toBe("PREPARING");
});

it("keeps the tickets a server did send, whatever the order's own status says", () => {
  const split = order([kitchenLine("Sinigang"), boardLine("San Miguel", BAR)], [ticket(null), ticket(BAR, "PREPARING")]);

  expect(ticketsOf(split)).toHaveLength(2);
  expect(ticketsOf(split).map((entry) => entry.stationName)).toEqual([null, "Bar"]);
});

// ---------------------------------------------------------------------------- which board sees an order

it("shows an order on every board that still has work on it, and drops it from one that has finished", () => {
  const split = order(
    [kitchenLine("Sinigang"), boardLine("San Miguel", BAR)],
    [ticket(null), ticket(BAR, "COMPLETED")],
  );

  expect(servesStation(split, "all")).toBe(true);
  expect(servesStation(split, "default")).toBe(true);
  expect(servesStation(split, BAR)).toBe(false);
  expect(servesStation(split, GRILL)).toBe(false);
});

it("puts an order whose tickets a server did not send on the kitchen board only", () => {
  const stale = staleServerOrder();

  expect(servesStation(stale, "all")).toBe(true);
  expect(servesStation(stale, "default")).toBe(true);
  expect(servesStation(stale, BAR)).toBe(false);
});

it("filters the kitchen board by a station whose work is acknowledged there", () => {
  const grouped = order(
    [kitchenLine("Sinigang"), groupedLine("Iced tea", GRILL)],
    [ticket(null, "PREPARING")],
  );

  // Picking that station works the order's kitchen-board ticket and shows only its lines, which is what a
  // station meant before destinations existed and what every station still means by default.
  expect(servesStation(grouped, GRILL)).toBe(true);
  expect(servesStation(grouped, BAR)).toBe(false);
  expect(stageFor(grouped, GRILL)).toBe("preparing");
  expect(itemsForStation(grouped, GRILL).map((item) => item.name)).toEqual(["Iced tea"]);
  expect(ticketActionsFor(grouped, GRILL)).toEqual([
    { stationId: null, boardName: null, label: "Complete order", target: "COMPLETED" },
  ]);
});

it("reads the stage of the selected board's own ticket", () => {
  const split = order(
    [kitchenLine("Sinigang"), boardLine("San Miguel", BAR)],
    [ticket(null), ticket(BAR, "PREPARING")],
  );

  expect(stageFor(split, "default")).toBe("new");
  expect(stageFor(split, BAR)).toBe("preparing");
  // On every board, New means nobody has started anything, which keeps the two columns a cook reads sensible.
  expect(stageFor(split, "all")).toBe("preparing");
  expect(stageFor(order([kitchenLine("Sinigang")], [ticket(null), ticket(BAR)]), "all")).toBe("new");
  expect(stageFor(staleServerOrder("PREPARING"))).toBe("preparing");
});

// ------------------------------------------------------------------------- which lines a board makes

it("shows a board only its own lines, and a line that needs no ticket on no board at all", () => {
  const mixed = order(
    [kitchenLine("Sinigang"), boardLine("San Miguel", BAR), boardLine("Liempo", GRILL), noTicketLine("Water")],
    [ticket(null), ticket(BAR), ticket(GRILL)],
  );

  expect(itemsForStation(mixed, BAR).map((item) => item.name)).toEqual(["San Miguel"]);
  expect(itemsForStation(mixed, GRILL).map((item) => item.name)).toEqual(["Liempo"]);
  expect(itemsForStation(mixed, "default").map((item) => item.name)).toEqual(["Sinigang"]);
  expect(itemsForStation(mixed, "all").map((item) => item.name)).toEqual(["Sinigang", "San Miguel", "Liempo"]);
  expect(itemsForStation(order([noTicketLine("Water")], []), "all")).toEqual([]);
});

it("reads an order with no destinations as the kitchen board's own lines", () => {
  const stale = staleServerOrder();

  expect(itemsForStation(stale, "all").map((item) => item.name)).toEqual(["Sinigang"]);
  expect(itemsForStation(stale, "default").map((item) => item.name)).toEqual(["Sinigang"]);
  expect(itemsForStation(stale, BAR)).toEqual([]);
});

// --------------------------------------------------------------------------- what a cook can tap

it("offers one unlabelled action for a single-ticket order and one per board for a split one", () => {
  expect(ticketActionsFor(staleServerOrder(), "all")).toEqual([
    { stationId: null, boardName: null, label: "Start order", target: "PREPARING" },
  ]);

  const split = order(
    [kitchenLine("Sinigang"), boardLine("San Miguel", BAR)],
    [ticket(null), ticket(BAR, "PREPARING")],
  );
  // On every board, each row names its own board and carries its own stationId: a row that named no ticket
  // would be refused, and that board is where a one-tablet restaurant works.
  expect(ticketActionsFor(split, "all")).toEqual([
    { stationId: null, boardName: "Kitchen", label: "Start order", target: "PREPARING" },
    { stationId: BAR, boardName: "Bar", label: "Complete order", target: "COMPLETED" },
  ]);
  expect(ticketActionsFor(split, BAR).map((action) => action.stationId)).toEqual([BAR]);
  expect(ticketActionsFor(split, "default").map((action) => action.label)).toEqual(["Start order"]);
});

it("offers nothing on a board whose own ticket is finished", () => {
  const done = order(
    [kitchenLine("Sinigang"), boardLine("San Miguel", BAR)],
    [ticket(null), ticket(BAR, "COMPLETED")],
  );

  expect(ticketActionsFor(done, BAR)).toEqual([]);
  expect(ticketActionsFor(done, "all").map((action) => action.stationId)).toEqual([null]);
});

it("names the ticket in a transition body only when the order has more than one", () => {
  const single = staleServerOrder();
  const split = order([kitchenLine("Sinigang"), boardLine("San Miguel", BAR)], [ticket(null), ticket(BAR)]);

  // A single-ticket order sends the body every client sent before tickets existed.
  expect(ticketSelector(single, null)).toEqual({});
  expect(ticketSelector(split, BAR)).toEqual({ stationId: BAR });
  // Null is sent explicitly, because an absent selector on a split order is refused.
  expect(ticketSelector(split, null)).toEqual({ stationId: null });
});

it("keys each ticket's tap separately so two boards do not disable each other", () => {
  expect(transitionKey("order-1", BAR)).not.toBe(transitionKey("order-1", null));
  expect(transitionKey("order-1", null)).toBe(transitionKey("order-1", null));
});

// ------------------------------------------------------------------------- the boards a device can pick

it("offers every station a cook can work, and says which kind of board each one is", () => {
  const stations: KitchenStation[] = [
    { id: BAR, name: "Bar", displayPosition: 0, destination: "SEPARATE_BOARD" },
    { id: GRILL, name: "Grill", displayPosition: 1, destination: "KITCHEN_BOARD" },
    { id: "dddddddd-4444-4444-8444-444444444444", name: "Bottles", displayPosition: 2, destination: "NO_TICKET" },
  ];

  // A station whose work stays on the kitchen board is still a filter of it, so it stays pickable; a station
  // that needs no ticket never has work to show.
  expect(boardStations(stations).map((station) => station.name)).toEqual(["Bar", "Grill"]);
  expect(boardStations(stations).map(boardOptionLabel)).toEqual(["Bar (own board)", "Grill (kitchen board)"]);
});

// -------------------------------------------------------------------------- the filters beside the board

it("applies the board filter beside the search and the fulfillment filter", () => {
  const split = order(
    [kitchenLine("Sinigang"), boardLine("San Miguel", BAR)],
    [ticket(null), ticket(BAR)],
  );

  expect(matchesKitchenOrder(split, "", "all", BAR)).toBe(true);
  expect(matchesKitchenOrder(split, "", "all", GRILL)).toBe(false);
  // The search reads the lines of the selected board, so a cook at the bar does not find the order by a dish
  // they never see.
  expect(matchesKitchenOrder(split, "san miguel", "all", BAR)).toBe(true);
  expect(matchesKitchenOrder(split, "sinigang", "all", BAR)).toBe(false);
  expect(matchesKitchenOrder(split, "sinigang", "all", "default")).toBe(true);
  expect(matchesKitchenOrder(split, "", "takeaway", BAR)).toBe(false);
  // Omitting the board is the old two-filter behaviour.
  expect(matchesKitchenOrder(split, "", "all")).toBe(true);
});
