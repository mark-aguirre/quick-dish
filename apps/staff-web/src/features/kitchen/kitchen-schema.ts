import { z } from "zod";

export const kitchenStatusSchema = z.enum(["NEW", "ACCEPTED", "PREPARING", "READY"]);
const kitchenEventStatusSchema = z.enum(["NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED"]);
const modifier = z.object({ group: z.string(), name: z.string() });
// Where a line is prepared and acknowledged: the one kitchen board, the station's own board, or no board at all
// because the line is ready as soon as the order is released.
export const stationDestinationSchema = z.enum(["KITCHEN_BOARD", "SEPARATE_BOARD", "NO_TICKET"]);
const item = z.object({
  name: z.string(),
  quantity: z.number().int().positive(),
  note: z.string().nullable(),
  // How many units of this line a refund took back. The cook must not make them; nothing about money is sent here.
  cancelledQuantity: z.number().int().nonnegative().default(0),
  // Present only on a line a promotion added; it names the campaign and changes nothing about preparing the item.
  promotionLabel: z.string().nullable().optional(),
  // Present only on a line a guest chose inside a bundle; it groups the lines of one meal deal on the ticket.
  bundleLabel: z.string().nullable().optional(),
  // Which station makes this line. Null is the restaurant's default station, which is also what a line whose
  // category points at a removed station reads as.
  // Both default to null, the same way cancelledQuantity defaults to 0: a server that has not shipped the
  // field yet reads as the default station rather than failing the whole board.
  stationId: z.string().uuid().nullable().default(null),
  stationName: z.string().nullable().default(null),
  // Which board the line belongs to, frozen on the order when it was placed. It defaults for the same reason as
  // the two fields above, and the default is the one kitchen board every line used to go to.
  destination: stationDestinationSchema.default("KITCHEN_BOARD"),
  modifiers: z.array(modifier),
});
// One destination's work on an order. A null stationId is the kitchen-board ticket; it is what the transition
// request names to move this ticket rather than another of the same order.
const ticketSchema = z.object({
  stationId: z.string().uuid().nullable(),
  stationName: z.string().nullable(),
  status: z.enum(["NEW", "PREPARING", "COMPLETED"]),
});
export const kitchenOrderSchema = z.object({
  id: z.string().uuid(),
  orderNumber: z.string(),
  tableNumber: z.string(),
  chairNumber: z.string().nullable(),
  // Which round of a table's tab this ticket is, such as "Round 2", and null for an ordinary order. It
  // defaults to null, like the station fields, so a server that has not shipped it yet still reads as a
  // board rather than failing it.
  roundLabel: z.string().nullable().default(null),
  // Where the order came from. A cook reads TAKEOUT as the badge on the board and the word on the printed
  // ticket: that food is bagged rather than plated. It defaults, like the fields above, so a server that has
  // not shipped it yet reads as the diner order every order used to be.
  channel: z.enum(["DINE_IN_QR", "DINE_IN_STAFF", "TAKEOUT"]).default("DINE_IN_QR"),
  status: kitchenStatusSchema,
  version: z.number().int().nonnegative(),
  totalCentavos: z.number().int().nonnegative(),
  currency: z.literal("PHP"),
  releasedAt: z.string().nullable(),
  statusChangedAt: z.string().nullable(),
  items: z.array(item),
  // One entry per destination this order has work at. It defaults to an empty list, which the board reads as the
  // single kitchen ticket an order used to be, so a server that has not shipped tickets still yields a board.
  tickets: z.array(ticketSchema).default([]),
});
export const kitchenBoardSchema = z.object({
  orders: z.array(kitchenOrderSchema),
  truncated: z.boolean(),
});
export const kitchenEventSchema = z.object({
  orderId: z.string().uuid(),
  status: kitchenEventStatusSchema,
  version: z.number().int().nonnegative(),
});

/**
 * The ticket route reads one order through getKitchenOrder, which answers for every paid status including
 * COMPLETED, because a reprint after completion is the point of the endpoint. The board schema stays narrow,
 * so a COMPLETED order inside a board snapshot is still the parse failure it should be.
 */
export const kitchenTicketStatusSchema = z.enum(["NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED"]);
export const kitchenTicketOrderSchema = kitchenOrderSchema.extend({ status: kitchenTicketStatusSchema });

export const kitchenStationSchema = z.object({
  id: z.string().uuid(),
  name: z.string(),
  displayPosition: z.number().int().min(0).max(10_000),
  // Where this station's work is acknowledged. It defaults to the kitchen board, which is what every station
  // meant before destinations existed.
  destination: stationDestinationSchema.default("KITCHEN_BOARD"),
});
export const kitchenStationListSchema = z.object({ stations: z.array(kitchenStationSchema) });

export type KitchenOrder = z.infer<typeof kitchenOrderSchema>;
export type KitchenBoardSnapshot = z.infer<typeof kitchenBoardSchema>;
export type KitchenEventHint = z.infer<typeof kitchenEventSchema>;
export type KitchenTicketOrder = z.infer<typeof kitchenTicketOrderSchema>;
export type KitchenStation = z.infer<typeof kitchenStationSchema>;
export type KitchenDestinationTicket = z.infer<typeof ticketSchema>;
export type StationDestination = z.infer<typeof stationDestinationSchema>;
