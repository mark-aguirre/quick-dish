import { expect, it } from "vitest";
import type { KitchenOrder } from "./kitchen-schema";
import { matchesKitchenOrder, servesStation } from "./kitchen-view";

const BAR = "aaaaaaaa-1111-4111-8111-111111111111";
const GRILL = "bbbbbbbb-2222-4222-8222-222222222222";

function order(stationIds: Array<string | null>, overrides: Partial<KitchenOrder> = {}): KitchenOrder {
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
    items: stationIds.map((stationId, index) => ({
      name: `Dish ${index + 1}`,
      quantity: 1,
      note: null,
      cancelledQuantity: 0,
      stationId,
      stationName: stationId === BAR ? "Bar" : stationId === GRILL ? "Grill" : null,
      destination: "KITCHEN_BOARD" as const,
      modifiers: [],
    })),
    tickets: [],
    ...overrides,
  };
}

it("matches every order for all stations, and the default station only for an unassigned line", () => {
  expect(servesStation(order([BAR]), "all")).toBe(true);
  expect(servesStation(order([null]), "default")).toBe(true);
  expect(servesStation(order([BAR]), "default")).toBe(false);
  expect(servesStation(order([null]), BAR)).toBe(false);
});

it("keeps an order whose lines span two stations on both boards", () => {
  const spanning = order([BAR, GRILL]);

  expect(servesStation(spanning, BAR)).toBe(true);
  expect(servesStation(spanning, GRILL)).toBe(true);
  expect(servesStation(spanning, "default")).toBe(false);
});

it("applies the station filter beside the search and the fulfillment filter", () => {
  const bar = order([BAR]);

  expect(matchesKitchenOrder(bar, "", "all", BAR)).toBe(true);
  expect(matchesKitchenOrder(bar, "", "all", GRILL)).toBe(false);
  // The station filter never rescues an order the search or the fulfillment filter already excluded.
  expect(matchesKitchenOrder(bar, "sushi", "all", BAR)).toBe(false);
  expect(matchesKitchenOrder(bar, "", "takeaway", BAR)).toBe(false);
  // Omitting the station is the old two-filter behaviour.
  expect(matchesKitchenOrder(bar, "", "all")).toBe(true);
});
