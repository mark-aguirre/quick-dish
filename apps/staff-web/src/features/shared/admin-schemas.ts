import type { components } from "@quickdish/api-client";
import { z } from "zod";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const uuid = z.string().regex(UUID);
const pageFields = { page: z.number().int().min(0), size: z.number().int().min(1), totalElements: z.number().int().min(0), totalPages: z.number().int().min(0) };
// stationId and stationName are always present and null when the category prints on the default kitchen ticket.
export const categorySchema: z.ZodType<components["schemas"]["Category"]> = z.object({ id: uuid, name: z.string(), position: z.number().int(), available: z.boolean(), stationId: uuid.nullable(), stationName: z.string().nullable() });
export const categoryPageSchema: z.ZodType<components["schemas"]["CategoryPage"]> = z.object({ items: z.array(categorySchema), ...pageFields });
const optionSchema = z.object({ id: uuid, name: z.string(), priceDeltaCentavos: z.number().int().min(0), position: z.number().int(), available: z.boolean() });
const groupSchema = z.object({ id: uuid, name: z.string(), minSelections: z.number().int().min(0), maxSelections: z.number().int().min(1), required: z.boolean(), position: z.number().int(), options: z.array(optionSchema) });
// stockQuantity null means the restaurant does not count this product; lowStock and soldOut are always present.
// stationOverride and stationId carry the product's kitchen routing. Both default, the way cancelledQuantity does
// on a kitchen line, so a server that has not shipped them yet reads as "follows its category" rather than failing
// the whole page.
export const productSchema: z.ZodType<components["schemas"]["Product"]> = z.object({ id: uuid, categoryId: uuid, name: z.string(), description: z.string().nullable().optional(), priceCentavos: z.number().int().min(0), currency: z.literal("PHP"), taxTreatment: z.enum(["VATABLE", "VAT_EXEMPT", "ZERO_RATED"]), statutoryDiscountEligible: z.boolean(), position: z.number().int(), available: z.boolean(), chefRecommended: z.boolean(), stockQuantity: z.number().int().min(0).max(99999).nullable().optional(), lowStockThreshold: z.number().int().min(0).max(99999).nullable().optional(), lowStock: z.boolean(), soldOut: z.boolean(), imageId: uuid.nullable().optional(), imageUrl: z.string().nullable().optional(), stationOverride: z.boolean().default(false), stationId: uuid.nullable().default(null), modifierGroups: z.array(groupSchema) });
export const productPageSchema: z.ZodType<components["schemas"]["ProductPage"]> = z.object({ items: z.array(productSchema), ...pageFields });
export const productImageSchema: z.ZodType<components["schemas"]["ProductImage"]> = z.object({ id: uuid, url: z.string(), contentType: z.enum(["image/jpeg", "image/png", "image/webp"]), sizeBytes: z.number().int().min(0), width: z.number().int().min(1), height: z.number().int().min(1) });
export const chairSchema: z.ZodType<components["schemas"]["Chair"]> = z.object({ id: uuid, label: z.string(), displayOrder: z.number().int().min(0), orderingEnabled: z.boolean(), internalNote: z.string().nullable().optional(), archived: z.boolean(), tokenIssuedAt: z.string(), tokenExpiresAt: z.string().nullable(), createdAt: z.string() });
export const tableSchema: z.ZodType<components["schemas"]["Table"]> = z.object({ id: uuid, label: z.string(), active: z.boolean(), tokenIssuedAt: z.string(), tokenExpiresAt: z.string().nullable(), createdAt: z.string(), chairCount: z.number().int().min(1).max(20), enabledChairCount: z.number().int().min(0).max(20), chairs: z.array(chairSchema) });
export const tablePageSchema: z.ZodType<components["schemas"]["TablePage"]> = z.object({ items: z.array(tableSchema), ...pageFields });
const orderStatus = z.enum(["AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED"]);
const refundState = z.enum(["NONE", "PENDING", "PARTIALLY_REFUNDED", "FULLY_REFUNDED"]);
const orderActionReason = z.enum(["CUSTOMER_CANCELLED", "ITEM_UNAVAILABLE", "WRONG_ORDER", "KITCHEN_ERROR", "DUPLICATE_ORDER", "PRICE_DISPUTE", "OTHER"]);
const orderAction = z.enum(["CANCEL_UNPAID", "CANCEL_PAID", "REFUND_FULL", "REFUND_AMOUNT", "REFUND_LINES"]);
const refundsUnavailableReason = z.enum(["EXTERNAL_REFUND", "NO_PROVIDER_PAYMENT_ID"]);
// Which rail an order's money was taken on, which decides the act a refund of it is: cash out of the drawer is
// PAYMENT_CASH_VOID and a provider reversal is ORDER_REFUND. Absent for a KITCHEN caller and for a server that
// has not shipped it yet, which reads the same as a provider sale, the sale every order used to be.
const orderPaymentMethod: z.ZodType<components["schemas"]["OrderPaymentMethod"]> = z.enum(["CASH", "PROVIDER"]);
// The rail a settled payment arrived on. `cash` belongs here and not in PaymentMethodName, which is what a
// restaurant's PayMongo setup offers: a hosted page is never asked for cash.
export const settledPaymentMethodName: z.ZodType<components["schemas"]["SettledPaymentMethodName"]> = z.enum(["card", "gcash", "paymaya", "qrph", "cash"]);
// Where an order came from. It defaults to DINE_IN_QR, like every other field added after the first release, so
// a server that has not shipped it yet reads as the diner order every order used to be.
export const orderChannelSchema: z.ZodType<components["schemas"]["OrderChannel"]> = z.enum(["DINE_IN_QR", "DINE_IN_STAFF", "TAKEOUT"]);
// A KITCHEN caller receives none of the refund money and no last action at all: the field is absent, not null.
// `.nullish()` matches both halves of that contract shape, so one schema parses an administrator's and a cook's payload.
const orderSummarySchema = z.object({ id: uuid, orderNumber: z.string(), tableNumber: z.string(), chairNumber: z.string().nullable(), channel: orderChannelSchema.default("DINE_IN_QR"), status: orderStatus, version: z.number().int(), totalCentavos: z.number().int().min(0), currency: z.literal("PHP"), createdAt: z.string(), updatedAt: z.string(), cancelledAt: z.string().nullable().default(null), refundState: refundState.nullish(), refundedCentavos: z.number().int().min(0).nullish() });
export const orderRefundLineSchema: z.ZodType<components["schemas"]["OrderRefundLine"]> = z.object({ orderItemId: uuid, name: z.string(), quantity: z.number().int().min(1), grossCentavos: z.number().int().min(0), amountCentavos: z.number().int().min(0) });
export const orderRefundSchema: z.ZodType<components["schemas"]["OrderRefund"]> = z.object({ id: uuid, orderId: uuid, paymentId: uuid, mode: z.enum(["FULL", "AMOUNT", "LINES"]), status: z.enum(["REQUESTED", "PENDING", "SUCCEEDED", "FAILED"]), reasonCode: orderActionReason, note: z.string().nullable(), amountCentavos: z.number().int().min(0), grossCentavos: z.number().int().min(0), merchantDiscountCentavos: z.number().int().min(0), vatExemptCentavos: z.number().int().min(0), statutoryDiscountCentavos: z.number().int().min(0), serviceChargeCentavos: z.number().int().min(0), currency: z.literal("PHP"), lines: z.array(orderRefundLineSchema).max(50), providerRefundId: z.string().nullable(), claimLink: z.string().nullable(), failureCode: z.string().nullable(), requestedBy: uuid, requestedByName: z.string(), requestedAt: z.string(), settledAt: z.string().nullable(), createdAt: z.string(), updatedAt: z.string() });
const staffOrderLastActionSchema: z.ZodType<components["schemas"]["StaffOrderLastAction"]> = z.object({ action: orderAction, reasonCode: orderActionReason, note: z.string().max(280).nullable(), actorName: z.string(), at: z.string() });
export const staffOrderPageSchema: z.ZodType<components["schemas"]["StaffOrderPage"]> = z.object({ items: z.array(orderSummarySchema), ...pageFields });
export const staffOrderDetailSchema: z.ZodType<components["schemas"]["StaffOrderDetail"]> = orderSummarySchema.extend({ serviceChargeCentavos: z.number().int().min(0).default(0), items: z.array(z.object({ name: z.string(), quantity: z.number().int().min(1), unitPriceCentavos: z.number().int().min(0), note: z.string().nullable(), lineTotalCentavos: z.number().int().min(0), merchantDiscountCentavos: z.number().int().min(0), netLineTotalCentavos: z.number().int().min(0), cancelledQuantity: z.number().int().min(0).default(0), orderItemId: uuid, refundableQuantity: z.number().int().min(0), promotionLabel: z.string().nullable().optional(), bundleLabel: z.string().nullable().optional(), modifiers: z.array(z.object({ group: z.string(), name: z.string(), priceDeltaCentavos: z.number().int().min(0) })) })), timeline: z.array(z.object({ status: orderStatus, at: z.string() })), refunds: z.array(orderRefundSchema).max(10).default([]), refundableCentavos: z.number().int().min(0).nullish(), refundPendingCentavos: z.number().int().min(0).nullish(), refundsUnavailable: refundsUnavailableReason.nullish(), lastAction: staffOrderLastActionSchema.nullish(), receiptNumber: z.string().max(40).nullable().default(null), tabNumber: z.number().int().min(1).nullable().default(null), roundSequence: z.number().int().min(1).nullable().default(null), paymentMethod: orderPaymentMethod.nullish() });
// A cash payment is a payment like any other: CASH names the rail that reached no provider, NONE the credential
// set it belongs to, and the tender, the change and the collector are null on every provider row.
const cashCollectorSchema: z.ZodType<components["schemas"]["CashCollector"]> = z.object({ id: uuid, displayName: z.string() });
const paymentSchema = z.object({ id: uuid, orderId: uuid.nullable(), orderNumber: z.string().nullable(), tableNumber: z.string(), chairNumber: z.string().nullable(), restaurantName: z.string(), provider: z.enum(["PAYMONGO", "FAKE", "CASH"]), environment: z.enum(["TEST", "LIVE", "NONE"]), status: z.enum(["CREATING", "PENDING", "PAID", "FAILED", "EXPIRED"]), amountCentavos: z.number().int().min(0), currency: z.literal("PHP"), paymentMethod: settledPaymentMethodName.nullable(), providerSessionId: z.string().nullable(), providerPaymentId: z.string().nullable(), paidAt: z.string().nullable(), reconciliationCode: z.enum(["STALE_UNPAID", "ABANDONED_CREATING", "EXTERNAL_REFUND"]).nullable(), lastFailureCode: z.string().nullable(), createdAt: z.string(), updatedAt: z.string(), refundState: refundState.default("NONE"), refundedCentavos: z.number().int().min(0).default(0), refundPendingCentavos: z.number().int().min(0).default(0), refundableCentavos: z.number().int().min(0).default(0), refundCount: z.number().int().min(0).default(0), tenderedCentavos: z.number().int().min(0).nullable().default(null), changeCentavos: z.number().int().min(0).nullable().default(null), collectedBy: cashCollectorSchema.nullable().default(null) });
const paymentSummarySchema = z.object({ totalCount: z.number().int().min(0), successfulCount: z.number().int().min(0), collectedCentavos: z.number().int().min(0), pendingCount: z.number().int().min(0), pendingCentavos: z.number().int().min(0), failedCount: z.number().int().min(0), refundedCentavos: z.number().int().min(0).default(0), netCollectedCentavos: z.number().int().default(0) });
export const staffPaymentPageSchema: z.ZodType<components["schemas"]["StaffPaymentPage"]> = z.object({ items: z.array(paymentSchema), ...pageFields, summary: paymentSummarySchema });

// The payments nobody has resolved, and what one of the three safe acts produced. `availableActions` is the
// server's own decision about this row, so the screen disables what cannot be done rather than guessing at it.
const paymentAttentionActionSchema: z.ZodType<components["schemas"]["PaymentAttentionAction"]> = z.enum(["COLLECT_CASH", "CANCEL_UNPAID_ORDER", "RECREATE_ORDER"]);
const paymentAttentionRowSchema: z.ZodType<components["schemas"]["PaymentAttentionRow"]> = z.object({ paymentId: uuid, reason: z.enum(["STALE_CREATING", "STALE_PENDING", "FAILED_UNSETTLED", "EXPIRED_UNSETTLED"]), subjectKind: z.enum(["ORDER", "TAB_SHARE"]), subjectId: uuid, subjectLabel: z.string().max(120), status: z.enum(["CREATING", "PENDING", "PAID", "FAILED", "EXPIRED"]), amountCentavos: z.number().int().min(1), method: settledPaymentMethodName.nullable(), createdAt: z.string(), lastFailureCode: z.string().max(40).nullable(), reconciliationCode: z.string().max(40).nullable(), availableActions: z.array(paymentAttentionActionSchema) });
export const paymentAttentionPageSchema: z.ZodType<components["schemas"]["PaymentAttentionPage"]> = z.object({ items: z.array(paymentAttentionRowSchema), ...pageFields });
export const paymentAttentionOutcomeSchema: z.ZodType<components["schemas"]["PaymentAttentionOutcome"]> = z.object({ paymentId: uuid, action: paymentAttentionActionSchema, paymentStatus: z.enum(["CREATING", "PENDING", "PAID", "FAILED", "EXPIRED"]), orderId: uuid.nullable(), heldCartId: uuid.nullable(), changeCentavos: z.number().int().min(0).nullable() });

// Tabs. Every field the contract declares is named here, because Zod drops what it does not know and a dropped
// amount would read as missing on a screen that has to add up to the bill the diners are looking at.
export const tabStatusSchema: z.ZodType<components["schemas"]["TabStatus"]> = z.enum(["OPEN", "SETTLING", "CLOSED"]);
export const tabCloseReasonSchema: z.ZodType<components["schemas"]["TabCloseReason"]> = z.enum(["PAID", "STAFF_CLOSED", "WALKOUT", "SETTLED_OFFLINE", "VOIDED"]);
export const tabSplitModeSchema: z.ZodType<components["schemas"]["TabSplitMode"]> = z.enum(["FULL", "EVEN", "ITEMS", "SEATS"]);
export const tabShareStatusSchema: z.ZodType<components["schemas"]["TabShareStatus"]> = z.enum(["PLANNED", "PAYING", "PAID", "VOID"]);
const tabShareSchema = z.object({ id: uuid, shareIndex: z.number().int().min(0).max(19), label: z.string().max(60), status: tabShareStatusSchema, payableCentavos: z.number().int().min(0), merchantDiscountCentavos: z.number().int().min(0), statutoryDiscountCentavos: z.number().int().min(0), serviceChargeCentavos: z.number().int().min(0), amountDueCentavos: z.number().int().min(0), receiptAvailable: z.boolean(), statutoryClaim: z.object({ type: z.enum(["SENIOR_CITIZEN", "PWD"]), status: z.enum(["PENDING", "VERIFIED", "REJECTED", "CANCELLED"]), maskedIdReference: z.string(), rejectionReason: z.string().nullable() }).nullable() });
export const tabSplitSchema: z.ZodType<components["schemas"]["TabSplit"]> = z.object({ id: uuid, mode: tabSplitModeSchema, shareCount: z.number().int().min(1).max(20), amountDueCentavos: z.number().int().min(0), shares: z.array(tabShareSchema).max(20) });
const staffTabSummaryFields = { id: uuid, tabNumber: z.number().int().min(1), tableLabel: z.string().max(40), status: tabStatusSchema, closedReason: tabCloseReasonSchema.nullable(), openedAt: z.string(), closedAt: z.string().nullable(), flaggedAt: z.string().nullable(), roundCount: z.number().int().min(0), shareCount: z.number().int().min(0), paidShareCount: z.number().int().min(0), amountDueCentavos: z.number().int().min(0), paidCentavos: z.number().int().min(0), unpaidCentavos: z.number().int().min(0), currency: z.literal("PHP") };
export const staffTabSummarySchema: z.ZodType<components["schemas"]["StaffTabSummary"]> = z.object(staffTabSummaryFields);
export const staffTabPageSchema: z.ZodType<components["schemas"]["StaffTabPage"]> = z.object({ items: z.array(staffTabSummarySchema), ...pageFields });
// A round's own lines, which is what a by-item split is assigned from. Every field the contract declares is named
// here, because Zod drops what it does not know and a dropped amount would read as missing on a screen that has to
// add up to the bill the diners are looking at.
const tabRoundItemSchema: z.ZodType<components["schemas"]["TabRoundItem"]> = z.object({ orderItemId: uuid, name: z.string(), quantity: z.number().int().min(1), unitPriceCentavos: z.number().int().min(0), note: z.string().nullable(), lineTotalCentavos: z.number().int().min(0), merchantDiscountCentavos: z.number().int().min(0), netLineTotalCentavos: z.number().int().min(0), promotionLabel: z.string().nullable().optional(), bundleLabel: z.string().nullable().optional(), modifiers: z.array(z.object({ group: z.string(), name: z.string(), priceDeltaCentavos: z.number().int().min(0) })), cancelledQuantity: z.number().int().min(0).default(0) });
const staffTabRoundSchema: z.ZodType<components["schemas"]["StaffTabRound"]> = z.object({ orderId: uuid, publicId: uuid, orderNumber: z.string().max(20), roundSequence: z.number().int().min(1), chairLabel: z.string().max(40).nullable(), status: orderStatus, placedAt: z.string(), netCentavos: z.number().int().min(0), lines: z.array(tabRoundItemSchema).max(200), cancellable: z.boolean() });
// A staff share is the diner's share plus what the console needs to settle, void or refund it. paymentReference
// is the restaurant's own reference, never a provider identifier, so it is shown rather than masked.
const staffTabShareSchema = tabShareSchema.extend({ paymentReference: z.string().max(20), paidAt: z.string().nullable(), receiptNumber: z.string().max(20).nullable(), refunds: z.array(orderRefundSchema).max(10).default([]) });
export const staffTabDetailSchema: z.ZodType<components["schemas"]["StaffTabDetail"]> = z.object({ ...staffTabSummaryFields, serviceChargeRateBasisPoints: z.number().int().min(0).max(2000), serviceChargeCentavos: z.number().int().min(0), grossCentavos: z.number().int().min(0), merchantDiscountCentavos: z.number().int().min(0), payableCentavos: z.number().int().min(0), split: tabSplitSchema.nullable(), rounds: z.array(staffTabRoundSchema).max(50), shares: z.array(staffTabShareSchema).max(20) });

// A tender taken at the counter, for an order or for one share of a tab. `changeCentavos` of zero is an exact
// tender and not a missing figure, so nothing here is defaulted away; the subject's new status is an order
// status for an order and a share status for a share, which is why it is a union of the two.
export const cashPaymentViewSchema: z.ZodType<components["schemas"]["CashPaymentView"]> = z.object({
  paymentId: uuid,
  subjectKind: z.enum(["ORDER", "TAB_SHARE"]),
  orderNumber: z.string().max(40).nullable(),
  paymentReference: z.string().max(20).nullable(),
  amountDueCentavos: z.number().int().min(1),
  tenderedCentavos: z.number().int().min(1),
  changeCentavos: z.number().int().min(0),
  paidAt: z.string(),
  subjectStatus: z.union([orderStatus, tabShareStatusSchema]),
  receiptAvailable: z.boolean(),
});

// One bill and every tender against it. An undivided sale answers with exactly one allocation, which is why
// nothing about one changes: mixed tender is several of these, not a different shape. `remainingCentavos` is the
// server's own subtraction and is the only figure the split-tender screen draws a balance from.
export const paymentAllocationSchema: z.ZodType<components["schemas"]["PaymentAllocation"]> = z.object({
  paymentId: uuid,
  status: z.enum(["CREATING", "PENDING", "PAID", "FAILED", "EXPIRED"]),
  method: settledPaymentMethodName.nullable(),
  amountCentavos: z.number().int().min(1),
  tenderedCentavos: z.number().int().min(0).nullable(),
  changeCentavos: z.number().int().min(0).nullable(),
  collectedBy: cashCollectorSchema.nullable(),
  createdAt: z.string(),
  paidAt: z.string().nullable(),
});
export const subjectSettlementSchema: z.ZodType<components["schemas"]["SubjectSettlement"]> = z.object({
  subjectKind: z.enum(["ORDER", "TAB_SHARE"]),
  subjectId: uuid,
  subjectLabel: z.string().max(120),
  amountDueCentavos: z.number().int().min(0),
  settledCentavos: z.number().int().min(0),
  remainingCentavos: z.number().int().min(0),
  status: z.enum(["OPEN", "SETTLED"]),
  allocations: z.array(paymentAllocationSchema),
});
export const cashAllocationViewSchema: z.ZodType<components["schemas"]["CashAllocationView"]> = z.object({
  allocation: paymentAllocationSchema,
  settlement: subjectSettlementSchema,
});
export const onlineAllocationStartSchema: z.ZodType<components["schemas"]["OnlineAllocationStart"]> = z.object({
  paymentId: uuid,
  amountCentavos: z.number().int().min(1),
  checkoutUrl: z.string(),
  expiresAt: z.string(),
  settlement: subjectSettlementSchema,
});

const paymentMethodName = z.enum(["card", "gcash", "paymaya", "qrph"]);
const openingHourSchema: z.ZodType<components["schemas"]["OpeningHour"]> = z.object({ dayOfWeek: z.number().int().min(1).max(7), opensAt: z.string(), closesAt: z.string() });
export const orderingStateSchema: z.ZodType<components["schemas"]["OrderingState"]> = z.object({ acceptingOrders: z.boolean(), pausedAt: z.string().nullable(), note: z.string().nullable(), updatedAt: z.string() });
const paymentMethodSettingsSchema: z.ZodType<components["schemas"]["PaymentMethodSettings"]> = z.object({ supported: z.array(paymentMethodName), selected: z.array(paymentMethodName).nullable(), effective: z.array(paymentMethodName) });
// Every field of the tax identity is named here: Zod drops what it does not know, and a field dropped on the
// way in would be cleared by the next whole-document save.
const taxSettingsSchema: z.ZodType<components["schemas"]["TaxSettings"]> = z.object({ vatRegistration: z.enum(["VAT_REGISTERED", "NON_VAT"]), registeredName: z.string().max(200), tin: z.string().max(20).nullable(), businessAddress: z.string().max(300).nullable(), branchCode: z.string().max(5).nullable(), birPermit: z.string().max(300).nullable(), invoiceSeries: z.string().max(300).nullable(), birPermitNumber: z.string().max(60).nullable(), birPermitIssuedOn: z.string().max(10).nullable(), birPermitValidUntil: z.string().max(10).nullable(), birMin: z.string().max(40).nullable(), birSerialNumber: z.string().max(40).nullable(), birAccreditationNumber: z.string().max(60).nullable(), invoiceSeriesPrefix: z.string().max(8).nullable(), invoiceSeriesStart: z.number().int().min(1), invoiceSeriesEnd: z.number().int().min(1).nullable(), invoiceSeriesLocked: z.boolean(), invoiceSeriesExhausted: z.boolean(), official: z.boolean() });
// orderingMode is which payment model the restaurant runs. It is named here like every other field, because Zod
// drops what it does not know and a dropped mode would read as pay-per-order on a screen whose whole job is to
// show which of the two is on.
export const orderingModeSchema: z.ZodType<components["schemas"]["OrderingMode"]> = z.enum(["PAY_PER_ORDER", "TABLE_TAB"]);
// The Data Privacy Act program. Every field is named here for the same reason the tax identity is: a field Zod
// dropped on the way in would be cleared by the next whole-document save, and these are retention periods.
export const privacyDpoContactSchema: z.ZodType<components["schemas"]["PrivacyDpoContact"]> = z.object({ name: z.string().max(120), email: z.string().max(254), phone: z.string().max(32).nullable() });
const privacySettingsSchema: z.ZodType<components["schemas"]["PrivacySettings"]> = z.object({ claimEvidenceRetentionDays: z.number().int().min(1), staffChangeRetentionDays: z.number().int().min(1), dsrRecordRetentionDays: z.number().int().min(1), dpo: privacyDpoContactSchema.nullable(), npcRegistrationNumber: z.string().max(60).nullable(), consentRequiredFrom: z.string(), noticeVersion: z.string().max(40).nullable(), noticePublishedAt: z.string().nullable(), claimsWithoutConsentCount: z.number().int().min(0), claimsWithPurgedEvidenceCount: z.number().int().min(0), auditTrailRetention: z.string().max(120) });
export const restaurantSettingsSchema: z.ZodType<components["schemas"]["RestaurantSettings"]> = z.object({ name: z.string(), slug: z.string(), logoImageId: uuid.nullable(), openingHours: z.array(openingHourSchema), timeZone: z.literal("Asia/Manila"), openNow: z.boolean(), paymentMethods: paymentMethodSettingsSchema, ordering: orderingStateSchema, orderingMode: orderingModeSchema, serviceChargeRateBasisPoints: z.number().int().min(0).max(2000), tax: taxSettingsSchema, privacy: privacySettingsSchema, updatedAt: z.string() });

const staffRoleName = z.enum(["ADMIN", "MANAGER", "CASHIER", "KITCHEN"]);
export const staffMemberSchema: z.ZodType<components["schemas"]["StaffMember"]> = z.object({ id: uuid, email: z.string(), displayName: z.string(), roles: z.array(staffRoleName), status: z.enum(["INVITED", "ACTIVE", "DEACTIVATED"]), inviteExpiresAt: z.string().nullable(), createdAt: z.string(), updatedAt: z.string() });
// The contract caps a staff page at 100 members, so a larger page is not this API answering.
export const staffMemberPageSchema: z.ZodType<components["schemas"]["StaffMemberPage"]> = z.object({ items: z.array(staffMemberSchema), ...pageFields, size: z.number().int().min(1).max(100) });

// Manager override. The token is 43 URL-safe Base64 characters and is present only in the 201 that minted the
// grant; a replayed clientRequestId answers 200 with null, which the dialog reads as "ask again".
export const overridablePermissionSchema: z.ZodType<components["schemas"]["OverridablePermission"]> = z.enum(["ORDER_CANCEL_PAID", "ORDER_REFUND", "TAB_SHARE_VOID", "TAB_SHARE_REFUND", "PAYMENT_CASH_VOID", "CASH_DRAWER_ADJUST"]);
export const managerOverrideGrantSchema: z.ZodType<components["schemas"]["ManagerOverrideGrant"]> = z.object({ grantId: uuid, permission: overridablePermissionSchema, grantedByDisplayName: z.string().max(200), expiresAt: z.string(), token: z.string().regex(/^[A-Za-z0-9_-]{43}$/).nullable() });

const claimStatus = z.enum(["PENDING", "VERIFIED", "REJECTED", "CANCELLED"]);
const claimType = z.enum(["SENIOR_CITIZEN", "PWD"]);
// What the reader may see of a claim's evidence. PURGED is a state rather than something a screen infers from a
// null name: the retention policy destroyed the name and the full identification number, and the claim itself
// stays for ever because it is the BIR register.
export const claimEvidenceStateSchema: z.ZodType<components["schemas"]["ClaimEvidenceState"]> = z.enum(["AVAILABLE", "MASKED", "PURGED"]);
export const discountClaimSummarySchema = z.object({ id: uuid, orderId: uuid, orderNumber: z.string(), tableNumber: z.string(), chairNumber: z.string().nullable(), type: claimType, status: claimStatus, version: z.number().int().min(0), customerName: z.string().nullable(), evidenceState: claimEvidenceStateSchema, idType: z.string(), idReferenceMasked: z.string(), submittedAt: z.string(), payableCentavos: z.number().int().min(0), currency: z.literal("PHP") });
export const discountClaimPageSchema: z.ZodType<components["schemas"]["DiscountClaimPage"]> = z.object({ items: z.array(discountClaimSummarySchema), ...pageFields });
const discountSelectionSchema = z.object({ selectionVersion: z.string(), selectedOption: z.enum(["MERCHANT", "STATUTORY"]), reason: z.enum(["MERCHANT_LOWER_PAYABLE", "STATUTORY_LOWER_PAYABLE", "EQUAL_PAYABLE_STATUTORY_PREFERRED", "NO_STATUTORY_BENEFIT", "CLAIM_REJECTED", "CUSTOMER_SELECTED_STATUTORY", "CUSTOMER_SELECTED_MERCHANT"]), merchantPayableCentavos: z.number().int().min(0), statutoryPayableCentavos: z.number().int().min(0), merchantDiscountForgoneCentavos: z.number().int().min(0), statutoryBenefitForgoneCentavos: z.number().int().min(0), excludedRewardLineCount: z.number().int().min(0), provisional: z.boolean(), customerPreference: z.enum(["BEST", "STATUTORY", "MERCHANT"]).nullable() });
const discountCalculationSchema = z.object({ calculationVersion: z.string(), policyVersion: z.string(), provisional: z.boolean(), grossCentavos: z.number().int().min(0), merchantDiscountCentavos: z.number().int().min(0), postPromotionGrossCentavos: z.number().int().min(0), eligibleGrossCentavos: z.number().int().min(0), eligibleBaseCentavos: z.number().int().min(0), vatExemptCentavos: z.number().int().min(0), discountCentavos: z.number().int().min(0), nonEligibleCentavos: z.number().int().min(0), payableCentavos: z.number().int().min(0), selection: discountSelectionSchema.nullable() });
export const discountClaimDetailSchema: z.ZodType<components["schemas"]["DiscountClaimDetail"]> = discountClaimSummarySchema.extend({ decidedAt: z.string().nullable(), decidedBy: uuid.nullable(), rejectionReason: z.string().nullable(), calculation: discountCalculationSchema, items: z.array(z.object({ name: z.string(), quantity: z.number().int().min(1), lineTotalCentavos: z.number().int().min(0), taxTreatment: z.enum(["VATABLE", "VAT_EXEMPT", "ZERO_RATED"]), statutoryDiscountEligible: z.boolean() })) });

// Reports. Every field the contract declares is named here: Zod drops what it does not know, and a dropped amount
// would silently read as missing on a screen whose whole job is to add up.
const reportRangeSchema: z.ZodType<components["schemas"]["ReportRange"]> = z.object({ from: z.string(), to: z.string(), timeZone: z.literal("Asia/Manila"), days: z.number().int().min(1).max(366) });
const salesTotalsSchema: z.ZodType<components["schemas"]["SalesTotals"]> = z.object({ grossCentavos: z.number().int().min(0), merchantDiscountCentavos: z.number().int().min(0), statutoryDiscountCentavos: z.number().int().min(0), seniorDiscountCentavos: z.number().int().min(0), pwdDiscountCentavos: z.number().int().min(0), serviceChargeCentavos: z.number().int().min(0), vatableSalesCentavos: z.number().int().min(0), vatAmountCentavos: z.number().int().min(0), vatExemptSalesCentavos: z.number().int().min(0), zeroRatedSalesCentavos: z.number().int().min(0), nonVatSalesCentavos: z.number().int().min(0), refundedCentavos: z.number().int().min(0), refundPendingCentavos: z.number().int().min(0), netSalesCentavos: z.number().int(), paidOrderCount: z.number().int().min(0), averageOrderValueCentavos: z.number().int(), tabsSettledCentavos: z.number().int().min(0), tabsUnsettledCentavos: z.number().int().min(0), openTabCount: z.number().int().min(0) });
const salesDaySchema: z.ZodType<components["schemas"]["SalesDay"]> = z.object({ date: z.string(), totals: salesTotalsSchema });
export const salesReportSchema: z.ZodType<components["schemas"]["SalesReport"]> = z.object({ range: reportRangeSchema, totals: salesTotalsSchema, days: z.array(salesDaySchema).max(366), receiptedOrderCount: z.number().int().min(0), pendingReceiptCount: z.number().int().min(0), serviceChargeSupported: z.literal(true), currency: z.literal("PHP") });
export const salesDimensionSchema: z.ZodType<components["schemas"]["SalesDimension"]> = z.enum(["ITEM", "CATEGORY", "HOUR", "TABLE", "CHAIR", "PAYMENT_METHOD"]);
const salesBreakdownRowSchema: z.ZodType<components["schemas"]["SalesBreakdownRow"]> = z.object({ label: z.string().max(160), paidOrderCount: z.number().int().min(0), quantity: z.number().int().nullable(), grossCentavos: z.number().int().min(0), discountCentavos: z.number().int().min(0), netCentavos: z.number().int(), shareBasisPoints: z.number().int().min(0).max(10000) });
export const salesBreakdownPageSchema: z.ZodType<components["schemas"]["SalesBreakdownPage"]> = z.object({ range: reportRangeSchema, dimension: salesDimensionSchema, rows: z.array(salesBreakdownRowSchema).max(100), page: z.number().int().min(0), size: z.number().int().min(1).max(100), totalRows: z.number().int().min(0), totalPages: z.number().int().min(0), netCentavos: z.number().int(), currency: z.literal("PHP") });
const paymentStatusRowSchema: z.ZodType<components["schemas"]["PaymentStatusRow"]> = z.object({ status: z.enum(["CREATING", "PENDING", "PAID", "FAILED", "EXPIRED"]), count: z.number().int().min(0), amountCentavos: z.number().int().min(0) });
const paymentMethodRowSchema: z.ZodType<components["schemas"]["PaymentMethodRow"]> = z.object({ method: z.string().nullable(), paidCount: z.number().int().min(0), collectedCentavos: z.number().int().min(0), refundedCentavos: z.number().int().min(0), netCentavos: z.number().int() });
const refundStatusRowSchema: z.ZodType<components["schemas"]["RefundStatusRow"]> = z.object({ status: z.enum(["REQUESTED", "PENDING", "SUCCEEDED", "FAILED"]), count: z.number().int().min(0), amountCentavos: z.number().int().min(0) });
export const paymentReportSchema: z.ZodType<components["schemas"]["PaymentReport"]> = z.object({ range: reportRangeSchema, statuses: z.array(paymentStatusRowSchema).max(5), methods: z.array(paymentMethodRowSchema).max(5), refunds: z.array(refundStatusRowSchema).max(4), attemptCount: z.number().int().min(0), collectedCentavos: z.number().int().min(0), refundedCentavos: z.number().int().min(0), refundPendingCentavos: z.number().int().min(0), netCollectedCentavos: z.number().int(), providerFeesAvailable: z.literal(false), payoutDataAvailable: z.literal(false), currency: z.literal("PHP") });
const statutoryTotalsSchema: z.ZodType<components["schemas"]["StatutoryTotals"]> = z.object({ claimCount: z.number().int().min(0), verifiedCount: z.number().int().min(0), pendingCount: z.number().int().min(0), rejectedCount: z.number().int().min(0), discountCentavos: z.number().int().min(0), vatExemptCentavos: z.number().int().min(0) });
const statutoryClaimRowSchema: z.ZodType<components["schemas"]["StatutoryClaimRow"]> = z.object({ claimType: z.enum(["SENIOR_CITIZEN", "PWD"]), status: z.enum(["PENDING", "VERIFIED", "REJECTED", "CANCELLED"]), claimCount: z.number().int().min(0), discountCentavos: z.number().int().min(0), vatExemptCentavos: z.number().int().min(0) });
const statutoryDaySchema: z.ZodType<components["schemas"]["StatutoryDay"]> = z.object({ date: z.string(), totals: statutoryTotalsSchema });
export const statutoryReportSchema: z.ZodType<components["schemas"]["StatutoryReport"]> = z.object({ range: reportRangeSchema, totals: statutoryTotalsSchema, claims: z.array(statutoryClaimRowSchema).max(8), days: z.array(statutoryDaySchema).max(366), currency: z.literal("PHP") });
