import { z } from "zod";
import type { components } from "@quickdish/api-client";

export type PublicOrder = components["schemas"]["PublicOrder"];
export type OrderStatusName = PublicOrder["status"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The public order as the contract defines it. Unknown fields are dropped, so nothing extra is ever passed on. */
export const publicOrderSchema: z.ZodType<PublicOrder> = z.object({
  id: z.string().regex(UUID),
  orderNumber: z.string().min(1).max(40),
  status: z.enum(["AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED"]),
  totalCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  currency: z.literal("PHP"),
  restaurant: z.object({ name: z.string().max(500) }),
  table: z.object({ label: z.string().max(500) }),
  chair: z.object({ label: z.string().max(500) }).nullable(),
  createdAt: z.string().max(64),
  items: z
    .array(
      z.object({
        name: z.string().max(500),
        quantity: z.number().int().min(1).max(99),
        unitPriceCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
        note: z.string().max(500).nullable(),
        lineTotalCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
        modifiers: z
          .array(z.object({ group: z.string().max(500), name: z.string().max(500), priceDeltaCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER) }))
          .max(200),
      }),
    )
    .max(200),
  timeline: z
    .array(
      z.object({
        status: z.enum(["AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED"]),
        at: z.string().max(64),
      }),
    )
    .max(50),
});
