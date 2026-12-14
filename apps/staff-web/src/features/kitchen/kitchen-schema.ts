import { z } from "zod";

export const kitchenStatusSchema = z.enum(["NEW", "ACCEPTED", "PREPARING", "READY"]);
const kitchenEventStatusSchema = z.enum(["NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED"]);
const modifier = z.object({ group: z.string(), name: z.string() });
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
  modifiers: z.array(modifier),
});
export const kitchenOrderSchema = z.object({
  id: z.string().uuid(),
  orderNumber: z.string(),
  tableNumber: z.string(),
  chairNumber: z.string().nullable(),
  status: kitchenStatusSchema,
  version: z.number().int().nonnegative(),
  totalCentavos: z.number().int().nonnegative(),
  currency: z.literal("PHP"),
  releasedAt: z.string().nullable(),
  statusChangedAt: z.string().nullable(),
  items: z.array(item),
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

export type KitchenOrder = z.infer<typeof kitchenOrderSchema>;
export type KitchenBoardSnapshot = z.infer<typeof kitchenBoardSchema>;
export type KitchenEventHint = z.infer<typeof kitchenEventSchema>;
