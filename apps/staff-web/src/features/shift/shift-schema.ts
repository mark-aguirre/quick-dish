import type { components } from "@quickdish/api-client";
import { z } from "zod";
import type { CashMovementView, CurrentShiftView, Register, RegisterList, RegisterRead, ShiftCloseView, ShiftPage, ShiftView, ZRead, ZReadPage } from "./shift-view";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const uuid = z.string().regex(UUID);
/** Whole PHP centavos. A figure a drawer or a read states is never negative unless the contract says it is. */
const centavos = () => z.number().int().min(0);
const signedCentavos = () => z.number().int();
const count = () => z.number().int().min(0);
const isoDate = z.string().regex(/^\d{4}-\d{2}-\d{2}$/);
const pageFields = { page: z.number().int().min(0), size: z.number().int().min(1), totalElements: count(), totalPages: count() };

const shiftActorSchema: z.ZodType<components["schemas"]["ShiftActor"]> = z.object({ id: uuid, displayName: z.string().max(200) });

const cashMovementKindSchema: z.ZodType<components["schemas"]["CashMovementKind"]> = z.enum(["PAID_IN", "PAID_OUT"]);
const cashMovementReasonSchema: z.ZodType<components["schemas"]["CashMovementReason"]> = z.enum([
  "BANK_DEPOSIT",
  "PETTY_CASH",
  "SUPPLIER_PAYMENT",
  "FLOAT_TOP_UP",
  "CORRECTION",
  "OTHER",
]);

/**
 * One recorded drawer movement. Every field the contract declares is named here, because Zod drops what it does
 * not know and a dropped actor or reason would read as "money moved, nobody knows why" on the one screen whose
 * job is to account for cash.
 */
export const cashMovementViewSchema: z.ZodType<CashMovementView> = z.object({
  id: uuid,
  kind: cashMovementKindSchema,
  amountCentavos: centavos(),
  reasonCode: cashMovementReasonSchema,
  note: z.string().max(280).nullable(),
  actor: shiftActorSchema,
  approvedBy: shiftActorSchema.nullable(),
  recordedAt: z.string().max(64),
  currency: z.literal("PHP"),
});

const liveDrawerFields = {
  openingFloatCentavos: centavos(),
  cashSalesCentavos: centavos(),
  cashSaleCount: count(),
  cashRefundedCentavos: centavos(),
  paidInCentavos: centavos(),
  paidOutCentavos: centavos(),
};

export const liveDrawerSchema: z.ZodType<components["schemas"]["LiveDrawer"]> = z.object(liveDrawerFields);

/** The drawer as a read states it: what it should hold, what was counted, and the difference the two make. */
export const drawerBlockSchema: z.ZodType<components["schemas"]["DrawerBlock"]> = z.object({
  ...liveDrawerFields,
  // Expected can fall below zero on a day that handed back more cash than it took, so it is signed.
  expectedCentavos: signedCentavos(),
  countedCentavos: centavos().nullable(),
  varianceCentavos: signedCentavos().nullable(),
  withinTolerance: z.boolean().nullable(),
  varianceApproved: z.boolean(),
  toleranceCentavos: centavos(),
  shiftCount: count(),
  unattributedCashCount: count(),
  unattributedCashCentavos: centavos(),
});

/** One named drawer, with the shift trading on it when there is one: what the chooser and the panel read. */
export const registerSchema: z.ZodType<Register> = z.object({
  id: uuid,
  name: z.string().min(1).max(60),
  active: z.boolean(),
  createdAt: z.string().max(64),
  openShiftId: uuid.nullable(),
});

export const registerListSchema: z.ZodType<RegisterList> = z.object({ items: z.array(registerSchema).max(100) });

const shiftFields = {
  id: uuid,
  registerId: uuid,
  registerName: z.string().min(1).max(60),
  businessDate: isoDate,
  status: z.enum(["OPEN", "CLOSED"]),
  openedBy: shiftActorSchema,
  openedAt: z.string().max(64),
  openingFloatCentavos: centavos(),
  closedBy: shiftActorSchema.nullable(),
  closedAt: z.string().max(64).nullable(),
  countedCentavos: centavos().nullable(),
  expectedCentavos: signedCentavos().nullable(),
  varianceCentavos: signedCentavos().nullable(),
  withinTolerance: z.boolean().nullable(),
  varianceApproved: z.boolean(),
  varianceApprovedBy: shiftActorSchema.nullable(),
  varianceApprovedAt: z.string().max(64).nullable(),
  closeNote: z.string().max(280).nullable(),
  movements: z.array(cashMovementViewSchema).max(500),
  currency: z.literal("PHP"),
};

export const shiftViewSchema: z.ZodType<ShiftView> = z.object(shiftFields);
export const shiftCloseViewSchema: z.ZodType<ShiftCloseView> = z.object({ ...shiftFields, drawer: drawerBlockSchema });
export const currentShiftViewSchema: z.ZodType<CurrentShiftView> = z.object({ shift: shiftViewSchema, drawer: liveDrawerSchema });
export const shiftPageSchema: z.ZodType<ShiftPage> = z.object({ items: z.array(shiftViewSchema), ...pageFields });

const settledPaymentMethodName: z.ZodType<components["schemas"]["SettledPaymentMethodName"]> = z.enum(["card", "gcash", "paymaya", "qrph", "cash"]);

const registerReadFields = {
  kind: z.enum(["X", "Z"]),
  shiftId: uuid.nullable().optional(),
  window: z.object({ startAt: z.string().max(64), cutoffAt: z.string().max(64), timeZone: z.literal("Asia/Manila") }),
  sales: z.object({
    saleCount: count(),
    grossCentavos: centavos(),
    serviceChargeCentavos: centavos(),
    receiptedSalesCentavos: centavos(),
    refundedCentavos: centavos(),
    // The one signed sales figure: a quiet morning after a busy night really does refund more than it sells.
    netSalesCentavos: signedCentavos(),
  }),
  discounts: z.object({
    merchantDiscountCentavos: centavos(),
    statutoryDiscountCentavos: centavos(),
    seniorDiscountCentavos: centavos(),
    pwdDiscountCentavos: centavos(),
  }),
  vat: z.object({
    vatableSalesCentavos: centavos(),
    vatAmountCentavos: centavos(),
    vatExemptSalesCentavos: centavos(),
    zeroRatedSalesCentavos: centavos(),
    nonVatSalesCentavos: centavos(),
  }),
  tenders: z.object({
    rows: z.array(z.object({ method: settledPaymentMethodName, count: count(), amountCentavos: centavos() })).max(5),
    cashCentavos: centavos(),
    providerCentavos: centavos(),
  }),
  channels: z.object({ dineInQrCentavos: centavos(), dineInStaffCentavos: centavos(), takeoutCentavos: centavos() }),
  refunds: z.object({ refundCount: count(), refundedCentavos: centavos(), priorPeriodRefundedCentavos: centavos() }),
  voids: z.object({ voidCount: count() }),
  drawer: drawerBlockSchema,
  receipts: z.object({
    receiptCount: count(),
    firstSequenceNumber: count().nullable(),
    lastSequenceNumber: count().nullable(),
    firstReceiptNumber: z.string().max(20).nullable(),
    lastReceiptNumber: z.string().max(20).nullable(),
    unreceiptedSaleCount: count(),
    unreceiptedSalesCentavos: centavos(),
  }),
  openTabs: z.object({ openTabCount: count(), unsettledCentavos: centavos() }),
  takenBy: shiftActorSchema.optional(),
  takenAt: z.string().max(64).optional(),
  notice: z.string().min(1).max(1000),
  currency: z.literal("PHP"),
};

/** The X-read document. The same blocks a Z-read carries, so the two can never disagree about a figure. */
export const registerReadViewSchema: z.ZodType<RegisterRead> = z.object(registerReadFields);

/** The stored Z-read: the same document, numbered, dated, and carrying the legal identity it was taken under. */
export const zReadViewSchema: z.ZodType<ZRead> = z.object({
  ...registerReadFields,
  zReadId: uuid,
  zNumber: z.number().int().min(1),
  businessDate: isoDate,
  takenBy: shiftActorSchema,
  takenAt: z.string().max(64),
  grandTotal: z.object({ grossCentavos: centavos(), netCentavos: signedCentavos() }),
  restaurant: z.object({
    registeredName: z.string().max(200),
    tradeName: z.string().max(120),
    tin: z.string().max(20).nullable(),
    businessAddress: z.string().max(300).nullable(),
    branchCode: z.string().max(5).nullable(),
    birPermit: z.string().max(300).nullable(),
    invoiceSeries: z.string().max(300).nullable(),
    birPermitNumber: z.string().max(60).nullable(),
    birMin: z.string().max(40).nullable(),
    birSerialNumber: z.string().max(40).nullable(),
    birAccreditationNumber: z.string().max(60).nullable(),
    birPermitValidUntil: isoDate.nullable(),
    invoiceSeriesPrefix: z.string().max(8).nullable(),
    vatRegistration: z.enum(["VAT_REGISTERED", "NON_VAT"]),
  }),
  official: z.boolean(),
});

export const zReadPageSchema: z.ZodType<ZReadPage> = z.object({ items: z.array(zReadViewSchema), ...pageFields });
