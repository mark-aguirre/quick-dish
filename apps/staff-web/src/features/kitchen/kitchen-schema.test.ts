import { describe, expect, it } from "vitest";
import {
  kitchenBoardSchema,
  kitchenStationListSchema,
  kitchenTicketOrderSchema,
} from "./kitchen-schema";
import { productSchema } from "../shared/admin-schemas";

/**
 * Zod strips what it does not name, so a field the contract gained but a handwritten schema missed would
 * disappear at runtime with no test and no type failing. These parse a complete document and compare it field
 * for field, and then parse the document a server that has not shipped the field yet answers with.
 */
const BAR = "aaaaaaaa-1111-4111-8111-111111111111";

const ORDER = {
  id: "cccccccc-3333-4333-8333-333333333333",
  orderNumber: "20261123-0007",
  tableNumber: "Table 07",
  chairNumber: "Chair 01",
  roundLabel: null,
  channel: "DINE_IN_QR",
  status: "PREPARING",
  version: 3,
  totalCentavos: 31000,
  currency: "PHP",
  releasedAt: "2026-11-23T01:00:00Z",
  statusChangedAt: "2026-11-23T01:05:00Z",
  items: [
    {
      name: "Sinigang",
      quantity: 2,
      note: "No onions",
      cancelledQuantity: 0,
      promotionLabel: null,
      bundleLabel: null,
      stationId: null,
      stationName: null,
      destination: "KITCHEN_BOARD",
      modifiers: [{ group: "Spice", name: "Extra hot" }],
    },
    {
      name: "Iced tea",
      quantity: 1,
      note: null,
      cancelledQuantity: 0,
      promotionLabel: null,
      bundleLabel: null,
      stationId: BAR,
      stationName: "Bar",
      destination: "SEPARATE_BOARD",
      modifiers: [],
    },
  ],
  tickets: [
    { stationId: null, stationName: null, status: "NEW" },
    { stationId: BAR, stationName: "Bar", status: "PREPARING" },
  ],
} as const;

describe("the kitchen board schema", () => {
  it("keeps every routing field of a complete board", () => {
    const parsed = kitchenBoardSchema.parse(structuredClone({ orders: [ORDER], truncated: false }));

    expect(parsed.orders[0]).toEqual(ORDER);
    expect(parsed.orders[0].tickets).toHaveLength(2);
    expect(Object.keys(parsed.orders[0].tickets[1]).sort()).toEqual(["stationId", "stationName", "status"]);
    expect(Object.keys(parsed.orders[0].items[1]).sort()).toEqual([
      "bundleLabel", "cancelledQuantity", "destination", "modifiers", "name", "note", "promotionLabel",
      "quantity", "stationId", "stationName",
    ]);
  });

  it("reads a server that has not shipped destinations or tickets as one kitchen board", () => {
    const stale = structuredClone(ORDER) as Record<string, unknown>;
    delete stale.tickets;
    for (const item of stale.items as Record<string, unknown>[]) {
      delete item.destination;
      delete item.stationId;
      delete item.stationName;
    }

    const parsed = kitchenBoardSchema.parse({ orders: [stale], truncated: false });

    expect(parsed.orders[0].tickets).toEqual([]);
    expect(parsed.orders[0].items.map((item) => item.destination)).toEqual(["KITCHEN_BOARD", "KITCHEN_BOARD"]);
    expect(parsed.orders[0].items[0].stationId).toBeNull();
    expect(parsed.orders[0].items[0].stationName).toBeNull();
  });

  it("refuses a board document that is not the contract's", () => {
    // A completed order inside a board snapshot is a parse failure: no board carries that status.
    const completed = { ...structuredClone(ORDER), status: "COMPLETED" };
    expect(kitchenBoardSchema.safeParse({ orders: [completed], truncated: false }).success).toBe(false);
    // A ticket a board cannot work, and a destination outside the three, are both refusals.
    const cancelledTicket = structuredClone(ORDER) as Record<string, unknown>;
    (cancelledTicket.tickets as Record<string, unknown>[])[0].status = "CANCELLED";
    expect(kitchenBoardSchema.safeParse({ orders: [cancelledTicket], truncated: false }).success).toBe(false);
    const unknownDestination = structuredClone(ORDER) as Record<string, unknown>;
    (unknownDestination.items as Record<string, unknown>[])[0].destination = "PRINTER";
    expect(kitchenBoardSchema.safeParse({ orders: [unknownDestination], truncated: false }).success).toBe(false);
  });

  it("admits the completed order a transition answers with, tickets and all", () => {
    const completed = { ...structuredClone(ORDER), status: "COMPLETED", version: 4 };
    (completed.tickets as unknown as Record<string, unknown>[]).forEach((ticket) => { ticket.status = "COMPLETED"; });

    const parsed = kitchenTicketOrderSchema.parse(completed);

    expect(parsed.status).toBe("COMPLETED");
    expect(parsed.tickets.map((ticket) => ticket.status)).toEqual(["COMPLETED", "COMPLETED"]);
  });
});

describe("the kitchen station schema", () => {
  it("keeps where each station's orders go, and defaults the station of an older server", () => {
    const list = kitchenStationListSchema.parse({
      stations: [
        { id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" },
        { id: "bbbbbbbb-2222-4222-8222-222222222222", name: "Bottles", displayPosition: 2, destination: "NO_TICKET" },
        { id: "dddddddd-4444-4444-8444-444444444444", name: "Grill", displayPosition: 3 },
      ],
    });

    expect(list.stations.map((station) => station.destination))
      .toEqual(["SEPARATE_BOARD", "NO_TICKET", "KITCHEN_BOARD"]);
    expect(kitchenStationListSchema.safeParse({
      stations: [{ id: BAR, name: "Bar", displayPosition: 1, destination: "PRINTER" }],
    }).success).toBe(false);
  });
});

describe("the product schema", () => {
  const PRODUCT = {
    id: "eeeeeeee-5555-4555-8555-555555555555",
    categoryId: "ffffffff-6666-4666-8666-666666666666",
    name: "Kinilaw",
    description: null,
    priceCentavos: 22000,
    currency: "PHP",
    taxTreatment: "VATABLE",
    statutoryDiscountEligible: true,
    position: 1,
    available: true,
    chefRecommended: false,
    stockQuantity: null,
    lowStockThreshold: null,
    lowStock: false,
    soldOut: false,
    imageId: null,
    imageUrl: null,
    stationOverride: true,
    stationId: BAR,
    modifierGroups: [],
  } as const;

  it("keeps an item's own kitchen routing", () => {
    const parsed = productSchema.parse(structuredClone(PRODUCT));

    expect(parsed).toEqual(PRODUCT);
    expect(parsed.stationOverride).toBe(true);
    expect(parsed.stationId).toBe(BAR);
  });

  it("reads an item from a server that has not shipped routing as following its category", () => {
    const stale = structuredClone(PRODUCT) as Record<string, unknown>;
    delete stale.stationOverride;
    delete stale.stationId;

    const parsed = productSchema.parse(stale);

    expect(parsed.stationOverride).toBe(false);
    expect(parsed.stationId).toBeNull();
  });
});
