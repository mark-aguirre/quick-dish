import { z } from "zod";
import type { components } from "@quickdish/api-client";
export type Receipt = components["schemas"]["Receipt"];
export type ReceiptLine = components["schemas"]["ReceiptLine"];
export type ReceiptCreditNote = components["schemas"]["ReceiptCreditNote"];
export type VatRegistration = components["schemas"]["VatRegistration"];
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/** Whole PHP centavos, the only money representation this product has. */
const centavos = () => z.number().int().min(0).max(Number.MAX_SAFE_INTEGER);
const taxTreatment = z.enum(["VATABLE", "VAT_EXEMPT", "ZERO_RATED"]);
const vatRegistration = z.enum(["VAT_REGISTERED", "NON_VAT"]);
/**
 * The receipt as the contract defines it, field for field. Unknown fields are dropped, so a field the server adds
 * and this schema does not name never reaches the document: every new field of the contract belongs here.
 */
export const receiptSchema: z.ZodType<Receipt> = z.object({
  // The restaurant's own series prefix, when it has entered one, before the ten-digit sequence.
  receiptNumber: z.string().max(20).regex(/^([A-Z0-9-]{1,8})?[0-9]{10,}$/),
  issuedAt: z.string().max(64),
  official: z.boolean(),
  notice: z.string().min(1).max(1000),
  restaurant: z.object({
    registeredName: z.string().max(200),
    tradeName: z.string().max(120),
    tin: z.string().max(20).nullable(),
    businessAddress: z.string().max(300).nullable(),
    branchCode: z.string().max(5).nullable(),
    birPermit: z.string().max(300).nullable(),
    invoiceSeries: z.string().max(300).nullable(),
    // The permit identity frozen on this receipt at issue, printed verbatim and never restated afterwards.
    birPermitNumber: z.string().max(60).nullable(),
    birMin: z.string().max(40).nullable(),
    birSerialNumber: z.string().max(40).nullable(),
    birAccreditationNumber: z.string().max(60).nullable(),
    birPermitValidUntil: z.string().max(10).nullable(),
    invoiceSeriesPrefix: z.string().max(8).nullable(),
    vatRegistration,
  }),
  order: z.object({
    orderNumber: z.string().min(1).max(40),
    placedAt: z.string().max(64),
    tableLabel: z.string().max(500),
    chairLabel: z.string().max(500).nullable(),
    status: z.enum(["AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED"]),
    cancelledAt: z.string().max(64).nullable(),
  }),
  payment: z.object({
    method: z.enum(["card", "gcash", "paymaya", "qrph", "cash"]).nullable(),
    settledAt: z.string().max(64),
    maskedProviderId: z.string().max(120).nullable(),
    // Both are null for a payment that reached a provider and both are present for cash taken at the counter,
    // where zero change is an exact tender rather than a missing figure. They default to null so a receipt
    // issued before cash existed still parses.
    tenderedCentavos: centavos().nullable().default(null),
    changeCentavos: centavos().nullable().default(null),
  }),
  // Every tender that settled the sale, oldest first. A bill may be paid with several, and a document naming
  // only the last would understate what the diner handed over. It defaults to an empty list so a receipt issued
  // before mixed tender existed still parses, and the document falls back to the payment block for it.
  tenders: z
    .array(
      z.object({
        method: z.enum(["card", "gcash", "paymaya", "qrph", "cash"]).nullable(),
        amountCentavos: centavos(),
        tenderedCentavos: centavos().nullable().default(null),
        changeCentavos: centavos().nullable().default(null),
        settledAt: z.string().max(64),
      }),
    )
    .max(20)
    .default([]),
  amounts: z.object({
    grossCentavos: centavos(),
    merchantDiscountCentavos: centavos(),
    serviceChargeCentavos: centavos(),
    vatableSalesCentavos: centavos(),
    vatAmountCentavos: centavos(),
    vatExemptSalesCentavos: centavos(),
    zeroRatedSalesCentavos: centavos(),
    nonVatSalesCentavos: centavos(),
    statutoryDiscountCentavos: centavos(),
    totalDueCentavos: centavos(),
    refundedCentavos: centavos(),
    netOfRefundsCentavos: centavos(),
  }),
  lines: z
    .array(
      z.object({
        name: z.string().max(500),
        quantity: z.number().int().min(1).max(99),
        unitPriceCentavos: centavos(),
        lineTotalCentavos: centavos(),
        merchantDiscountCentavos: centavos(),
        netLineTotalCentavos: centavos(),
        taxTreatment,
        statutoryDiscountEligible: z.boolean(),
        cancelledQuantity: z.number().int().min(0).max(99),
        promotionLabel: z.string().max(120).nullable().optional(),
        bundleLabel: z.string().max(120).nullable().optional(),
        modifiers: z
          .array(z.object({ group: z.string().max(500), name: z.string().max(500), priceDeltaCentavos: centavos() }))
          .max(200),
      }),
    )
    .max(200),
  statutoryDiscount: z
    .object({
      type: z.enum(["SENIOR_CITIZEN", "PWD"]),
      status: z.enum(["PENDING", "VERIFIED", "REJECTED", "CANCELLED"]),
      maskedIdReference: z.string().max(100),
      idType: z.string().max(100).nullable(),
      vatExemptCentavos: centavos(),
      discountCentavos: centavos(),
    })
    .nullable(),
  promotions: z
    .array(
      z.object({
        name: z.string().max(500),
        type: z.enum(["PERCENTAGE", "FIXED_AMOUNT", "BUY_X_GET_Y", "FREE_ITEM", "BUNDLE"]),
        discountCentavos: centavos(),
        granted: z.boolean(),
      }),
    )
    .max(50),
  creditNotes: z
    .array(
      z.object({
        // The receipt's own number, prefix included, and the refund's ordinal over every refund of the order.
        creditNoteNumber: z.string().regex(/^([A-Z0-9-]{1,8})?[0-9]{10,}-CN[0-9]{1,3}$/),
        refundId: z.string().regex(UUID),
        issuedAt: z.string().max(64),
        reasonCode: z.enum([
          "CUSTOMER_CANCELLED",
          "ITEM_UNAVAILABLE",
          "WRONG_ORDER",
          "KITCHEN_ERROR",
          "DUPLICATE_ORDER",
          "PRICE_DISPUTE",
          "OTHER",
        ]),
        amountCentavos: centavos(),
        grossCentavos: centavos(),
        merchantDiscountCentavos: centavos(),
        serviceChargeCentavos: centavos(),
        vatableSalesCentavos: centavos(),
        vatAmountCentavos: centavos(),
        vatExemptSalesCentavos: centavos(),
        zeroRatedSalesCentavos: centavos(),
        nonVatSalesCentavos: centavos(),
        statutoryDiscountCentavos: centavos(),
        status: z.enum(["REQUESTED", "PENDING", "SUCCEEDED", "FAILED"]),
        lines: z
          .array(
            z.object({
              name: z.string().max(500),
              quantity: z.number().int().min(1).max(99),
              amountCentavos: centavos(),
            }),
          )
          .max(200),
      }),
    )
    .max(50),
  currency: z.literal("PHP"),
});
