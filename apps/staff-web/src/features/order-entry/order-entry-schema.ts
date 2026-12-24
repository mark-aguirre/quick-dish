import type { components } from "@quickdish/api-client";
import { z } from "zod";
import { orderChannelSchema } from "../shared/admin-schemas";

export type StaffOrderCreated = components["schemas"]["StaffOrderCreated"];
export type StaffOrderCorrection = components["schemas"]["StaffOrderCorrection"];
export type HeldCart = components["schemas"]["HeldCart"];
export type HeldCartSummary = components["schemas"]["HeldCartSummary"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const uuid = z.string().regex(UUID);
const centavos = () => z.number().int().min(0);

const discountSelectionSchema: z.ZodType<components["schemas"]["DiscountSelection"]> = z.object({
  selectionVersion: z.string(),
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
  merchantPayableCentavos: centavos(),
  statutoryPayableCentavos: centavos(),
  merchantDiscountForgoneCentavos: centavos(),
  statutoryBenefitForgoneCentavos: centavos(),
  excludedRewardLineCount: z.number().int().min(0),
  provisional: z.boolean(),
  customerPreference: z.enum(["BEST", "STATUTORY", "MERCHANT"]).nullable(),
});

/**
 * The stored calculation of the order, field for field. Zod drops what it does not name, and a dropped amount
 * would read as zero on a screen whose whole job is to show the cashier what the server decided.
 */
const checkoutCalculationSchema: z.ZodType<components["schemas"]["CheckoutCalculation"]> = z.object({
  grossCentavos: centavos(),
  merchantDiscountCentavos: centavos(),
  postPromotionGrossCentavos: centavos(),
  eligibleGrossCentavos: centavos(),
  eligibleBaseCentavos: centavos(),
  vatExemptCentavos: centavos(),
  discountCentavos: centavos(),
  nonEligibleCentavos: centavos(),
  payableCentavos: centavos(),
  serviceChargeRateBasisPoints: z.number().int().min(0).max(2000),
  serviceChargeCentavos: centavos(),
  amountDueCentavos: centavos(),
  selection: discountSelectionSchema.nullable(),
});

/**
 * The order a staff member just entered. It deliberately carries no order access token: the contract does not
 * send one to a staff caller, and this schema would drop it if it ever did.
 */
const staffOrderCreatedFields = {
  orderId: uuid,
  orderNumber: z.string().max(40),
  status: z.enum(["AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED"]),
  channel: orderChannelSchema,
  tableLabel: z.string().max(500),
  payableCentavos: centavos(),
  serviceChargeCentavos: centavos(),
  amountDueCentavos: centavos(),
  calculation: checkoutCalculationSchema,
  claimStatus: z.enum(["PENDING", "VERIFIED", "REJECTED", "CANCELLED"]).nullable(),
  replayed: z.boolean(),
};

export const staffOrderCreatedSchema: z.ZodType<StaffOrderCreated> = z.object(staffOrderCreatedFields);

/**
 * A corrected sale: the order that was cancelled, and the one that replaces it. Both numbers are named, because
 * the counter has to tell the customer which number to listen for.
 */
export const staffOrderCorrectionSchema: z.ZodType<components["schemas"]["StaffOrderCorrection"]> = z.object({
  correctedOrderId: uuid,
  correctedOrderNumber: z.string(),
  order: z.object(staffOrderCreatedFields),
});

const checkoutItemSchema: z.ZodType<components["schemas"]["CheckoutItemRequest"]> = z.object({
  productId: uuid,
  quantity: z.number().int().min(1).max(99),
  note: z.string().max(500).optional(),
  modifierOptionIds: z.array(uuid).max(100).optional(),
});

/** The two channels a cart can be keyed on. A diner's own channel belongs to a diner with a scene token. */
const staffChannelSchema: z.ZodType<components["schemas"]["StaffOrderChannel"]> = z.enum(["DINE_IN_STAFF", "TAKEOUT"]);

const heldBySchema: z.ZodType<components["schemas"]["CashCollector"]> = z.object({ id: uuid, displayName: z.string() });
const heldCartState = z.enum(["HELD", "RECALLED"]);

/**
 * One parked cart in full, as the point of sale reloads it. It carries no amount: a held cart has no price until
 * it is placed, and the lines below are re-priced from the live menu the moment it is.
 */
export const heldCartSchema: z.ZodType<HeldCart> = z.object({
  id: uuid,
  label: z.string().max(60).nullable(),
  state: heldCartState,
  channel: staffChannelSchema,
  tableId: uuid.nullable(),
  tableLabel: z.string().max(40).nullable(),
  lineCount: z.number().int().min(0),
  items: z.array(checkoutItemSchema),
  bundles: z.array(z.object({ promotionId: uuid, revision: z.number().int().min(1), groups: z.array(z.object({ groupPosition: z.number().int().min(0), items: z.array(checkoutItemSchema) })) })),
  promoCode: z.string().max(64).nullable(),
  statutoryClaimId: uuid.nullable(),
  heldBy: heldBySchema,
  heldAt: z.string(),
  recalledAt: z.string().nullable(),
});

export const heldCartPageSchema: z.ZodType<components["schemas"]["HeldCartPage"]> = z.object({
  items: z.array(z.object({
    id: uuid,
    label: z.string().max(60).nullable(),
    state: heldCartState,
    channel: staffChannelSchema,
    tableLabel: z.string().max(40).nullable(),
    lineCount: z.number().int().min(0),
    heldBy: heldBySchema,
    heldAt: z.string(),
  })),
  page: z.number().int().min(0),
  size: z.number().int().min(1),
  totalElements: z.number().int().min(0),
  totalPages: z.number().int().min(0),
});
