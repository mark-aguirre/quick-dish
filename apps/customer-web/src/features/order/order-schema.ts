import { z } from "zod";
import type { components } from "@quickdish/api-client";

export type PublicOrder = components["schemas"]["PublicOrder"];
export type OrderStatusName = PublicOrder["status"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The public order as the contract defines it. Unknown fields are dropped, so nothing extra is ever passed on. */
export const publicOrderSchema: z.ZodType<PublicOrder> = z.object({
  id: z.string().regex(UUID),
  orderNumber: z.string().min(1).max(40),
  status: z.enum(["AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED"]),
  totalCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  serviceChargeCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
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
        merchantDiscountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
        netLineTotalCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
        cancelledQuantity: z.number().int().min(0).max(99).default(0),
        promotionLabel: z.string().max(120).nullable().optional(),
        bundleLabel: z.string().max(120).nullable().optional(),
        modifiers: z
          .array(z.object({ group: z.string().max(500), name: z.string().max(500), priceDeltaCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER) }))
          .max(200),
      }),
    )
    .max(200),
  timeline: z
    .array(
      z.object({
        status: z.enum(["AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED"]),
        at: z.string().max(64),
      }),
    )
    .max(50),
  promotions: z
    .array(
      z.object({
        name: z.string().max(500),
        type: z.enum(["PERCENTAGE", "FIXED_AMOUNT", "BUY_X_GET_Y", "FREE_ITEM", "BUNDLE"]),
        activation: z.enum(["AUTOMATIC", "PROMO_CODE"]),
        discountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
        granted: z.boolean(),
      }),
    )
    .max(50),
  statutoryClaim: z.object({
    type: z.enum(["SENIOR_CITIZEN", "PWD"]),
    status: z.enum(["PENDING", "VERIFIED", "REJECTED", "CANCELLED"]),
    maskedIdReference: z.string().max(100),
    rejectionReason: z.string().max(500).nullable(),
  }).nullable(),
  calculation: z.object({
    version: z.string().max(100),
    grossCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
    merchantDiscountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
    postPromotionGrossCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
    eligibleBaseCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
    vatExemptCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
    statutoryDiscountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
    payableCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
    serviceChargeRateBasisPoints: z.number().int().min(0).max(2000),
    serviceChargeCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
    amountDueCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
    provisional: z.boolean(),
    selection: z.object({
      selectionVersion: z.string().max(100),
      selectedOption: z.enum(["MERCHANT", "STATUTORY"]),
      reason: z.enum([
        "MERCHANT_LOWER_PAYABLE",
        "STATUTORY_LOWER_PAYABLE",
        "EQUAL_PAYABLE_STATUTORY_PREFERRED",
        "NO_STATUTORY_BENEFIT",
        "CLAIM_REJECTED",
        "CUSTOMER_SELECTED_STATUTORY",
        "CUSTOMER_SELECTED_MERCHANT",
      ]),
      merchantPayableCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
      statutoryPayableCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
      merchantDiscountForgoneCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
      statutoryBenefitForgoneCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
      excludedRewardLineCount: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
      provisional: z.boolean(),
      customerPreference: z.enum(["BEST", "STATUTORY", "MERCHANT"]).nullable(),
    }).nullable(),
  }).nullable(),
  refund: z
    .object({
      state: z.enum(["NONE", "PENDING", "PARTIALLY_REFUNDED", "FULLY_REFUNDED"]),
      refundedCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
      refundPendingCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
      currency: z.literal("PHP"),
      cancelledAt: z.string().max(64).nullable(),
      reason: z.string().max(280).nullable(),
      claimLink: z.string().max(512).nullable(),
    })
    .default({ state: "NONE", refundedCentavos: 0, refundPendingCentavos: 0, currency: "PHP", cancelledAt: null, reason: null, claimLink: null }),
  // Required by the contract, defaulted here the way the refund block is: an answer that somehow carried no
  // flag offers no receipt rather than a link that cannot open.
  receiptAvailable: z.boolean().default(false),
});
