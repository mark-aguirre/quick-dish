import type { components } from "@quickdish/api-client";
import { z } from "zod";
import { orderChannelSchema } from "../shared/admin-schemas";

export type StaffOrderCreated = components["schemas"]["StaffOrderCreated"];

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
export const staffOrderCreatedSchema: z.ZodType<StaffOrderCreated> = z.object({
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
});
