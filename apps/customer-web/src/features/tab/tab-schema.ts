import { z } from "zod";
import type { components } from "@quickdish/api-client";

export type Tab = components["schemas"]["Tab"];
export type TabSession = components["schemas"]["TabSession"];
export type TabRound = components["schemas"]["TabRound"];
export type TabRoundItem = components["schemas"]["TabRoundItem"];
export type TabSplit = components["schemas"]["TabSplit"];
export type TabShare = components["schemas"]["TabShare"];
export type TabShareCheckoutStart = components["schemas"]["TabShareCheckoutStart"];
export type TabStatusName = Tab["status"];
export type TabShareStatusName = TabShare["status"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const centavos = z.number().int().min(0).max(Number.MAX_SAFE_INTEGER);

/** The contract's tab token: 32 URL-safe Base64 characters. */
export const TAB_TOKEN_PATTERN = /^[A-Za-z0-9_-]{32}$/;
export const tabIdSchema = z.string().regex(UUID);

const orderStatus = z.enum([
  "AWAITING_PAYMENT",
  "PAYMENT_FAILED",
  "NEW",
  "ACCEPTED",
  "PREPARING",
  "READY",
  "COMPLETED",
  "CANCELLED",
]);

/**
 * One line of a round: the shape the order status page already renders, plus the stored line id a split
 * assignment names. The id is listed like every other field because Zod drops what it does not know, and a
 * dropped id would leave the split sheet unable to say which units belong to which share.
 */
const roundLineSchema = z.object({
  orderItemId: z.string().regex(UUID),
  name: z.string().max(500),
  quantity: z.number().int().min(1).max(99),
  unitPriceCentavos: centavos,
  note: z.string().max(500).nullable(),
  lineTotalCentavos: centavos,
  merchantDiscountCentavos: centavos,
  netLineTotalCentavos: centavos,
  cancelledQuantity: z.number().int().min(0).max(99).default(0),
  promotionLabel: z.string().max(120).nullable().optional(),
  bundleLabel: z.string().max(120).nullable().optional(),
  modifiers: z
    .array(z.object({ group: z.string().max(500), name: z.string().max(500), priceDeltaCentavos: centavos }))
    .max(200),
});

export const tabRoundSchema: z.ZodType<TabRound> = z.object({
  publicId: z.string().regex(UUID),
  roundSequence: z.number().int().min(1).max(50),
  placedAt: z.string().max(64),
  status: orderStatus,
  chairLabel: z.string().max(40).nullable(),
  lines: z.array(roundLineSchema).max(200),
  netCentavos: centavos,
});

/**
 * One payer's part of the bill. The two discount amounts are the selected candidate's, so a claimant sees which
 * of the two lawful options they were given and never both; both are listed here because Zod strips what it does
 * not know and a dropped amount would leave the share card unable to explain its own total.
 */
export const tabShareSchema: z.ZodType<TabShare> = z.object({
  id: z.string().regex(UUID),
  shareIndex: z.number().int().min(0).max(19),
  label: z.string().max(60),
  status: z.enum(["PLANNED", "PAYING", "PAID", "VOID"]),
  payableCentavos: centavos,
  merchantDiscountCentavos: centavos,
  statutoryDiscountCentavos: centavos,
  serviceChargeCentavos: centavos,
  amountDueCentavos: centavos,
  receiptAvailable: z.boolean(),
  statutoryClaim: z
    .object({
      type: z.enum(["SENIOR_CITIZEN", "PWD"]),
      status: z.enum(["PENDING", "VERIFIED", "REJECTED", "CANCELLED"]),
      maskedIdReference: z.string().max(100),
      rejectionReason: z.string().max(500).nullable(),
    })
    .nullable(),
});

export const tabSplitSchema: z.ZodType<TabSplit> = z.object({
  id: z.string().regex(UUID),
  mode: z.enum(["FULL", "EVEN", "ITEMS", "SEATS"]),
  shareCount: z.number().int().min(1).max(20),
  amountDueCentavos: centavos,
  shares: z.array(tabShareSchema).max(20),
});

/** The tab as the contract defines it. Unknown fields are dropped, so nothing extra is ever passed on. */
export const tabSchema: z.ZodType<Tab> = z.object({
  publicId: z.string().regex(UUID),
  tabNumber: z.number().int().min(1),
  tableLabel: z.string().max(40),
  status: z.enum(["OPEN", "SETTLING", "CLOSED"]),
  openedAt: z.string().max(64),
  rounds: z.array(tabRoundSchema).max(50),
  grossCentavos: centavos,
  merchantDiscountCentavos: centavos,
  payableCentavos: centavos,
  serviceChargeRateBasisPoints: z.number().int().min(0).max(2000),
  serviceChargeCentavos: centavos,
  amountDueCentavos: centavos,
  paidCentavos: centavos,
  split: tabSplitSchema.nullable(),
});

/**
 * The tab and the capability that reads it. `tabToken` never reaches the browser: the proxy route puts it in an
 * HttpOnly cookie and sends on the tab only, exactly as the order access token already works.
 */
export const tabSessionSchema: z.ZodType<TabSession> = z.object({
  tabToken: z.string().regex(TAB_TOKEN_PATTERN),
  tab: tabSchema,
});

/** What starting a share payment answers. There is no access token here: the caller already holds the tab's. */
export const tabShareCheckoutStartSchema: z.ZodType<TabShareCheckoutStart> = z.object({
  state: z.enum(["READY_FOR_PAYMENT", "AWAITING_VERIFICATION", "ORDER_CONFIRMED"]),
  shareId: z.string().regex(UUID),
  checkoutUrl: z.string().min(1).max(2048).nullable(),
  amountCentavos: centavos,
  currency: z.literal("PHP"),
});
