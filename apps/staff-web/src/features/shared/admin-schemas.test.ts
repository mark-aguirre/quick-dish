import { describe, expect, it } from "vitest";
import {
  orderRefundSchema,
  orderingStateSchema,
  restaurantSettingsSchema,
  staffMemberPageSchema,
  staffMemberSchema,
  staffOrderDetailSchema,
  staffOrderPageSchema,
  staffPaymentPageSchema,
  staffTabDetailSchema,
} from "./admin-schemas";

/**
 * Zod strips what it does not know, so a field the contract gained but a schema missed would disappear at
 * runtime without any test or type failing. These parse a complete document and compare it field for field.
 */
const SETTINGS = {
  name: "Casa Verde",
  slug: "casa-verde",
  orderingMode: "TABLE_TAB",
  logoImageId: "0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90",
  openingHours: [
    { dayOfWeek: 1, opensAt: "11:00", closesAt: "14:00" },
    { dayOfWeek: 1, opensAt: "17:00", closesAt: "24:00" },
  ],
  timeZone: "Asia/Manila",
  openNow: true,
  paymentMethods: { supported: ["card", "gcash", "paymaya", "qrph"], selected: ["card", "gcash"], effective: ["card", "gcash"] },
  ordering: { acceptingOrders: false, pausedAt: "2026-12-11T11:42:00Z", note: "We're catching up on orders.", updatedAt: "2026-12-11T11:42:00Z" },
  serviceChargeRateBasisPoints: 1000,
  tax: {
    vatRegistration: "VAT_REGISTERED",
    registeredName: "Casa Verde Food Services Inc.",
    tin: "123-456-789",
    businessAddress: "12 Mabini Street, Makati City",
    branchCode: "001",
    birPermit: "Permit to Use CAS No. 000-000-0000",
    invoiceSeries: "OR 000001 to 100000",
    birPermitNumber: "FP-012-2026",
    birPermitIssuedOn: "2026-03-23",
    birPermitValidUntil: "2031-03-23",
    birMin: "MIN-0098",
    birSerialNumber: "SN-4477",
    birAccreditationNumber: "AN-2026-001",
    invoiceSeriesPrefix: "OR-",
    invoiceSeriesStart: 1,
    invoiceSeriesEnd: 100000,
    invoiceSeriesLocked: true,
    invoiceSeriesExhausted: false,
    official: true,
  },
  privacy: {
    claimEvidenceRetentionDays: 1825,
    staffChangeRetentionDays: 1095,
    dsrRecordRetentionDays: 1095,
    dpo: { name: "Ana Reyes", email: "dpo@casaverde.example", phone: "+63 2 8123 4567" },
    npcRegistrationNumber: "NPC-2026-000123",
    consentRequiredFrom: "2026-12-18T03:00:00Z",
    noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0",
    noticePublishedAt: "2026-12-11T03:00:00Z",
    claimsWithoutConsentCount: 4,
    claimsWithPurgedEvidenceCount: 0,
    auditTrailRetention: "kept for ten years",
  },
  updatedAt: "2026-12-11T11:42:00Z",
} as const;

describe("the restaurant settings schema", () => {
  it("keeps every field of a complete document", () => {
    const parsed = restaurantSettingsSchema.parse(structuredClone(SETTINGS));

    expect(parsed).toEqual(SETTINGS);
    expect(Object.keys(parsed).sort()).toEqual([
      "logoImageId", "name", "openNow", "openingHours", "ordering", "orderingMode", "paymentMethods", "privacy",
      "serviceChargeRateBasisPoints", "slug", "tax", "timeZone", "updatedAt",
    ]);
    expect(Object.keys(parsed.ordering).sort()).toEqual(["acceptingOrders", "note", "pausedAt", "updatedAt"]);
    expect(Object.keys(parsed.paymentMethods).sort()).toEqual(["effective", "selected", "supported"]);
  });

  it("accepts a restaurant with no logo, no hours and no choice of its own", () => {
    const bare = { ...SETTINGS, logoImageId: null, openingHours: [], paymentMethods: { supported: [], selected: null, effective: [] } };

    const parsed = restaurantSettingsSchema.parse(structuredClone(bare));

    expect(parsed).toEqual(bare);
  });

  it("refuses a document that is not the contract's", () => {
    expect(restaurantSettingsSchema.safeParse({ ...SETTINGS, timeZone: "Asia/Singapore" }).success).toBe(false);
    expect(restaurantSettingsSchema.safeParse({ ...SETTINGS, logoImageId: "not-a-uuid" }).success).toBe(false);
    expect(restaurantSettingsSchema.safeParse({ ...SETTINGS, openNow: "yes" }).success).toBe(false);
    expect(restaurantSettingsSchema.safeParse({ ...SETTINGS, openingHours: [{ dayOfWeek: 8, opensAt: "11:00", closesAt: "14:00" }] }).success).toBe(false);
    expect(restaurantSettingsSchema.safeParse({
      ...SETTINGS,
      paymentMethods: { supported: ["bitcoin"], selected: null, effective: [] },
    }).success).toBe(false);
    const { ordering, ...withoutOrdering } = SETTINGS;
    expect(ordering.acceptingOrders).toBe(false);
    expect(restaurantSettingsSchema.safeParse(withoutOrdering).success).toBe(false);
  });
});

describe("the ordering state schema", () => {
  it("keeps the whole switch, open or paused", () => {
    const open = { acceptingOrders: true, pausedAt: null, note: null, updatedAt: "2026-12-11T03:00:00Z" };

    expect(orderingStateSchema.parse(structuredClone(open))).toEqual(open);
    expect(orderingStateSchema.parse(structuredClone(SETTINGS.ordering))).toEqual(SETTINGS.ordering);
  });

  it("refuses a half-answered switch", () => {
    expect(orderingStateSchema.safeParse({ acceptingOrders: false }).success).toBe(false);
    expect(orderingStateSchema.safeParse({ acceptingOrders: "false", pausedAt: null, note: null, updatedAt: "x" }).success).toBe(false);
  });
});

const MEMBER = {
  id: "1c2d3e4f-0000-4000-8000-00000000abcd",
  email: "cook@casa-verde.test",
  displayName: "Ben Cruz",
  roles: ["ADMIN", "KITCHEN"],
  status: "ACTIVE",
  inviteExpiresAt: null,
  createdAt: "2027-03-01T02:00:00Z",
  updatedAt: "2027-03-02T05:30:00Z",
} as const;

describe("the staff member schema", () => {
  it("keeps every field of a complete member", () => {
    const parsed = staffMemberSchema.parse(structuredClone(MEMBER));

    expect(parsed).toEqual(MEMBER);
    expect(Object.keys(parsed).sort()).toEqual([
      "createdAt", "displayName", "email", "id", "inviteExpiresAt", "roles", "status", "updatedAt",
    ]);
  });

  it("keeps the expiry of a member who is still waiting", () => {
    const invited = { ...MEMBER, status: "INVITED", roles: ["KITCHEN"], inviteExpiresAt: "2027-03-08T02:00:00Z" };

    expect(staffMemberSchema.parse(structuredClone(invited))).toEqual(invited);
  });

  it("refuses a member that is not the contract's", () => {
    expect(staffMemberSchema.safeParse({ ...MEMBER, id: "not-a-uuid" }).success).toBe(false);
    expect(staffMemberSchema.safeParse({ ...MEMBER, status: "SUSPENDED" }).success).toBe(false);
    expect(staffMemberSchema.safeParse({ ...MEMBER, roles: ["OWNER"] }).success).toBe(false);
    expect(staffMemberSchema.safeParse({ ...MEMBER, inviteExpiresAt: undefined }).success).toBe(false);
    const { updatedAt, ...withoutUpdatedAt } = MEMBER;
    expect(updatedAt).toBeTruthy();
    expect(staffMemberSchema.safeParse(withoutUpdatedAt).success).toBe(false);
  });
});

describe("the staff page schema", () => {
  const page = { items: [MEMBER], page: 0, size: 50, totalElements: 1, totalPages: 1 };

  it("keeps the page and every member in it", () => {
    const parsed = staffMemberPageSchema.parse(structuredClone(page));

    expect(parsed).toEqual(page);
    expect(parsed.items[0]).toEqual(MEMBER);
  });

  it("accepts an empty page", () => {
    expect(staffMemberPageSchema.parse({ ...page, items: [], totalElements: 0, totalPages: 0 }).items).toEqual([]);
  });

  it("refuses a page larger than the contract allows", () => {
    expect(staffMemberPageSchema.safeParse({ ...page, size: 100 }).success).toBe(true);
    expect(staffMemberPageSchema.safeParse({ ...page, size: 101 }).success).toBe(false);
    expect(staffMemberPageSchema.safeParse({ ...page, size: 0 }).success).toBe(false);
    expect(staffMemberPageSchema.safeParse({ ...page, page: -1 }).success).toBe(false);
  });
});

const REFUND = {
  id: "9f3b1c7e-1111-4111-8111-111111111111",
  orderId: "9f3b1c7e-2222-4222-8222-222222222222",
  paymentId: "9f3b1c7e-3333-4333-8333-333333333333",
  mode: "LINES",
  status: "SUCCEEDED",
  reasonCode: "ITEM_UNAVAILABLE",
  note: "Sisig ran out.",
  amountCentavos: 14286,
  grossCentavos: 20000,
  merchantDiscountCentavos: 0,
  vatExemptCentavos: 2142,
  statutoryDiscountCentavos: 3572,
  // An order of a restaurant that charges no service charge, so the amount is the food and drink alone.
  serviceChargeCentavos: 0,
  currency: "PHP",
  lines: [{ orderItemId: "9f3b1c7e-4444-4444-8444-444444444444", name: "Chicken adobo", quantity: 1, grossCentavos: 20000, amountCentavos: 14286 }],
  providerRefundId: "ref_…7890",
  claimLink: "https://transfer.paymongo.test/claim/abc",
  failureCode: null,
  requestedBy: "9f3b1c7e-5555-4555-8555-555555555555",
  requestedByName: "Ana Reyes",
  requestedAt: "2026-03-23T12:00:00Z",
  settledAt: "2026-03-23T12:00:05Z",
  createdAt: "2026-03-23T12:00:00Z",
  updatedAt: "2026-03-23T12:00:05Z",
} as const;

const ORDER_ITEM = {
  name: "Chicken adobo",
  quantity: 2,
  unitPriceCentavos: 20000,
  note: "No garlic",
  lineTotalCentavos: 40000,
  merchantDiscountCentavos: 0,
  netLineTotalCentavos: 40000,
  cancelledQuantity: 1,
  orderItemId: "9f3b1c7e-4444-4444-8444-444444444444",
  refundableQuantity: 1,
  promotionLabel: null,
  bundleLabel: null,
  modifiers: [{ group: "Rice", name: "Garlic rice", priceDeltaCentavos: 2000 }],
} as const;

const ORDER_DETAIL = {
  id: "9f3b1c7e-2222-4222-8222-222222222222",
  orderNumber: "20260323-0007",
  tableNumber: "Table 7",
  chairNumber: "Chair 01",
  channel: "DINE_IN_QR",
  status: "CANCELLED",
  version: 4,
  totalCentavos: 32143,
  serviceChargeCentavos: 0,
  currency: "PHP",
  createdAt: "2026-03-23T11:00:00Z",
  updatedAt: "2026-03-23T12:00:05Z",
  cancelledAt: "2026-03-23T12:00:00Z",
  tabNumber: null,
  roundSequence: null,
  refundState: "PARTIALLY_REFUNDED",
  refundedCentavos: 14286,
  items: [ORDER_ITEM],
  timeline: [{ status: "NEW", at: "2026-03-23T11:00:00Z" }, { status: "CANCELLED", at: "2026-03-23T12:00:00Z" }],
  refunds: [REFUND],
  refundableCentavos: 17857,
  refundPendingCentavos: 0,
  refundsUnavailable: "EXTERNAL_REFUND",
  lastAction: { action: "CANCEL_PAID", reasonCode: "ITEM_UNAVAILABLE", note: "Sisig ran out.", actorName: "Ana Reyes", at: "2026-03-23T12:00:00Z" },
  receiptNumber: "0000000042",
} as const;

describe("the order refund schema", () => {
  it("keeps every field of a complete refund, components and lines included", () => {
    const parsed = orderRefundSchema.parse(structuredClone(REFUND));

    expect(parsed).toEqual(REFUND);
    expect(Object.keys(parsed).sort()).toEqual([
      "amountCentavos", "claimLink", "createdAt", "currency", "failureCode", "grossCentavos", "id", "lines",
      "merchantDiscountCentavos", "mode", "note", "orderId", "paymentId", "providerRefundId", "reasonCode",
      "requestedAt", "requestedBy", "requestedByName", "serviceChargeCentavos", "settledAt", "status",
      "statutoryDiscountCentavos", "updatedAt", "vatExemptCentavos",
    ].sort());
    expect(Object.keys(parsed.lines[0]).sort()).toEqual(["amountCentavos", "grossCentavos", "name", "orderItemId", "quantity"]);
  });

  it("keeps a failed refund's code and a void's missing provider id", () => {
    const failed = { ...REFUND, status: "FAILED", providerRefundId: null, claimLink: null, settledAt: null, failureCode: "BALANCE_INSUFFICIENT" };

    expect(orderRefundSchema.parse(structuredClone(failed))).toEqual(failed);
  });

  it("refuses a refund that is not the contract's", () => {
    expect(orderRefundSchema.safeParse({ ...REFUND, mode: "PARTIAL" }).success).toBe(false);
    expect(orderRefundSchema.safeParse({ ...REFUND, status: "CANCELLED" }).success).toBe(false);
    expect(orderRefundSchema.safeParse({ ...REFUND, reasonCode: "BECAUSE" }).success).toBe(false);
    expect(orderRefundSchema.safeParse({ ...REFUND, currency: "USD" }).success).toBe(false);
    expect(orderRefundSchema.safeParse({ ...REFUND, amountCentavos: -1 }).success).toBe(false);
    expect(orderRefundSchema.safeParse({ ...REFUND, requestedByName: undefined }).success).toBe(false);
  });
});

describe("the staff order detail schema", () => {
  it("keeps every refund field an administrator receives", () => {
    const parsed = staffOrderDetailSchema.parse(structuredClone(ORDER_DETAIL));

    expect(parsed).toEqual(ORDER_DETAIL);
    expect(parsed.refunds).toHaveLength(1);
    expect(parsed.refunds[0]).toEqual(REFUND);
    expect(parsed.refundableCentavos).toBe(17857);
    expect(parsed.refundPendingCentavos).toBe(0);
    expect(parsed.refundsUnavailable).toBe("EXTERNAL_REFUND");
    expect(parsed.lastAction).toEqual(ORDER_DETAIL.lastAction);
    expect(parsed.cancelledAt).toBe("2026-03-23T12:00:00Z");
  });

  it("keeps orderItemId through parsing, because a stripped id makes the line mode unbuildable", () => {
    const parsed = staffOrderDetailSchema.parse(structuredClone(ORDER_DETAIL));

    expect(parsed.items[0].orderItemId).toBe(ORDER_ITEM.orderItemId);
    expect(parsed.items[0].refundableQuantity).toBe(1);
    expect(parsed.items[0].cancelledQuantity).toBe(1);
    expect(Object.keys(parsed.items[0]).sort()).toEqual([
      "bundleLabel", "cancelledQuantity", "lineTotalCentavos", "merchantDiscountCentavos", "modifiers", "name",
      "netLineTotalCentavos", "note", "orderItemId", "promotionLabel", "quantity", "refundableQuantity",
      "unitPriceCentavos",
    ]);
  });

  it("parses a kitchen-shaped payload whose refund keys are genuinely absent rather than null", () => {
    const kitchen = structuredClone(ORDER_DETAIL) as Record<string, unknown>;
    for (const key of ["refundState", "refundedCentavos", "refundableCentavos", "refundPendingCentavos", "refundsUnavailable", "lastAction"]) {
      delete kitchen[key];
    }
    kitchen.refunds = [];

    const parsed = staffOrderDetailSchema.parse(kitchen);

    expect(parsed.refunds).toEqual([]);
    expect(parsed.refundableCentavos).toBeUndefined();
    expect(parsed.refundPendingCentavos).toBeUndefined();
    expect(parsed.refundState).toBeUndefined();
    expect(parsed.refundedCentavos).toBeUndefined();
    expect(parsed.refundsUnavailable).toBeUndefined();
    expect(parsed.lastAction).toBeUndefined();
    // The four a cook does receive are still there.
    expect(parsed.cancelledAt).toBe("2026-03-23T12:00:00Z");
    expect(parsed.items[0].orderItemId).toBe(ORDER_ITEM.orderItemId);
    expect(parsed.items[0].refundableQuantity).toBe(1);
    expect(parsed.items[0].cancelledQuantity).toBe(1);
  });

  it("defaults the fields an older payload omits rather than dropping the order", () => {
    const older = structuredClone(ORDER_DETAIL) as Record<string, unknown>;
    delete older.cancelledAt;
    delete older.refunds;
    (older.items as Record<string, unknown>[])[0].cancelledQuantity = undefined;

    const parsed = staffOrderDetailSchema.parse(older);

    expect(parsed.cancelledAt).toBeNull();
    expect(parsed.refunds).toEqual([]);
    expect(parsed.items[0].cancelledQuantity).toBe(0);
  });

  it("keeps the summary's refund fields on a page and accepts a cancelled order", () => {
    // receiptNumber and the service charge come out too: like the lines and the refunds, they belong to the
    // detail, not to a page row.
    const { items, timeline, refunds, refundableCentavos, refundPendingCentavos, refundsUnavailable, lastAction, receiptNumber, serviceChargeCentavos, tabNumber, roundSequence, ...summary } = ORDER_DETAIL;
    expect(serviceChargeCentavos).toBe(0);
    expect(tabNumber).toBeNull();
    expect(roundSequence).toBeNull();
    expect(receiptNumber).toBe("0000000042");
    expect(items).toHaveLength(1);
    expect(timeline).toHaveLength(2);
    expect(refunds).toHaveLength(1);
    expect(refundableCentavos).toBe(17857);
    expect(refundPendingCentavos).toBe(0);
    expect(refundsUnavailable).toBe("EXTERNAL_REFUND");
    expect(lastAction.action).toBe("CANCEL_PAID");

    const page = staffOrderPageSchema.parse({ items: [structuredClone(summary)], page: 0, size: 50, totalElements: 1, totalPages: 1 });

    expect(page.items[0]).toEqual(summary);
    expect(page.items[0].status).toBe("CANCELLED");
    expect(page.items[0].refundState).toBe("PARTIALLY_REFUNDED");
    expect(page.items[0].refundedCentavos).toBe(14286);
  });
});

const PAYMENT = {
  id: "8a1b2c3d-1111-4111-8111-111111111111",
  orderId: "8a1b2c3d-2222-4222-8222-222222222222",
  orderNumber: "20260323-0007",
  tableNumber: "Table 7",
  chairNumber: "Chair 01",
  restaurantName: "Casa Verde",
  provider: "PAYMONGO",
  environment: "TEST",
  status: "PAID",
  amountCentavos: 32143,
  currency: "PHP",
  paymentMethod: "gcash",
  providerSessionId: "cs_…7890",
  providerPaymentId: "pay_…7890",
  paidAt: "2026-03-23T11:30:00Z",
  reconciliationCode: "EXTERNAL_REFUND",
  lastFailureCode: null,
  createdAt: "2026-03-23T11:00:00Z",
  updatedAt: "2026-03-23T12:00:05Z",
  refundState: "PARTIALLY_REFUNDED",
  refundedCentavos: 14286,
  refundPendingCentavos: 0,
  refundableCentavos: 17857,
  refundCount: 1,
  tenderedCentavos: null,
  changeCentavos: null,
  collectedBy: null,
} as const;

/** The same sale settled at the counter: no session, no provider payment, and the drawer's own three facts. */
const CASH_PAYMENT = {
  ...PAYMENT,
  provider: "CASH",
  environment: "NONE",
  paymentMethod: "cash",
  providerSessionId: null,
  providerPaymentId: null,
  reconciliationCode: null,
  refundState: "NONE",
  refundedCentavos: 0,
  refundableCentavos: 32143,
  refundCount: 0,
  tenderedCentavos: 50000,
  changeCentavos: 17857,
  collectedBy: { id: "8a1b2c3d-3333-4333-8333-333333333333", displayName: "Rosa Dela Cruz" },
} as const;

describe("the staff payment page schema", () => {
  it("keeps a cash payment's tender, change and collector, and refuses a provider rail it does not know", () => {
    const page = staffPaymentPageSchema.parse({
      items: [structuredClone(CASH_PAYMENT)],
      page: 0,
      size: 50,
      totalElements: 1,
      totalPages: 1,
      summary: { totalCount: 1, successfulCount: 1, collectedCentavos: 32143, pendingCount: 0, pendingCentavos: 0, failedCount: 0, refundedCentavos: 0, netCollectedCentavos: 32143 },
    });

    expect(page.items[0]).toEqual(CASH_PAYMENT);
    expect(staffPaymentPageSchema.safeParse({ items: [{ ...CASH_PAYMENT, provider: "STRIPE" }], page: 0, size: 50, totalElements: 1, totalPages: 1, summary: { totalCount: 1, successfulCount: 1, collectedCentavos: 0, pendingCount: 0, pendingCentavos: 0, failedCount: 0 } }).success).toBe(false);
  });

  it("keeps every new refund field on a payment and in the summary", () => {
    const page = staffPaymentPageSchema.parse({
      items: [structuredClone(PAYMENT)],
      page: 0,
      size: 50,
      totalElements: 1,
      totalPages: 1,
      summary: { totalCount: 1, successfulCount: 1, collectedCentavos: 32143, pendingCount: 0, pendingCentavos: 0, failedCount: 0, refundedCentavos: 14286, netCollectedCentavos: 17857 },
    });

    expect(page.items[0]).toEqual(PAYMENT);
    expect(page.summary.refundedCentavos).toBe(14286);
    expect(page.summary.netCollectedCentavos).toBe(17857);
    expect(Object.keys(page.summary).sort()).toEqual([
      "collectedCentavos", "failedCount", "netCollectedCentavos", "pendingCentavos", "pendingCount",
      "refundedCentavos", "successfulCount", "totalCount",
    ]);
  });

  it("accepts the new reconciliation code and defaults the refund fields of an older payment", () => {
    const older = structuredClone(PAYMENT) as Record<string, unknown>;
    for (const key of ["refundState", "refundedCentavos", "refundPendingCentavos", "refundableCentavos", "refundCount"]) {
      delete older[key];
    }

    const page = staffPaymentPageSchema.parse({
      items: [older],
      page: 0,
      size: 50,
      totalElements: 1,
      totalPages: 1,
      summary: { totalCount: 1, successfulCount: 1, collectedCentavos: 32143, pendingCount: 0, pendingCentavos: 0, failedCount: 0 },
    });

    expect(page.items[0].refundState).toBe("NONE");
    expect(page.items[0].refundedCentavos).toBe(0);
    expect(page.items[0].refundableCentavos).toBe(0);
    expect(page.items[0].refundCount).toBe(0);
    expect(page.items[0].reconciliationCode).toBe("EXTERNAL_REFUND");
    expect(page.summary.netCollectedCentavos).toBe(0);
  });
});
/** One round a by-item split is assigned from: the round's public id plus every field of its one line. */
const TAB_ROUND = {
  orderId: "7c1b2a3d-1111-4111-8111-111111111111",
  publicId: "7c1b2a3d-2222-4222-8222-222222222222",
  orderNumber: "20260323-0007",
  roundSequence: 1,
  chairLabel: null,
  status: "NEW",
  placedAt: "2026-03-23T12:00:00Z",
  netCentavos: 36000,
  lines: [{
    orderItemId: "7c1b2a3d-3333-4333-8333-333333333333",
    name: "Chicken adobo",
    quantity: 2,
    unitPriceCentavos: 20000,
    note: "No garlic",
    lineTotalCentavos: 40000,
    merchantDiscountCentavos: 4000,
    netLineTotalCentavos: 36000,
    promotionLabel: "Merienda 10% off",
    bundleLabel: null,
    modifiers: [{ group: "Rice", name: "Garlic rice", priceDeltaCentavos: 2000 }],
    cancelledQuantity: 0,
  }],
  cancellable: true,
} as const;
const TAB_DETAIL = {
  id: "7c1b2a3d-4444-4444-8444-444444444444",
  tabNumber: 7,
  tableLabel: "Table 12",
  status: "OPEN",
  closedReason: null,
  openedAt: "2026-03-23T12:00:00Z",
  closedAt: null,
  flaggedAt: null,
  roundCount: 1,
  shareCount: 0,
  paidShareCount: 0,
  amountDueCentavos: 36000,
  paidCentavos: 0,
  unpaidCentavos: 0,
  currency: "PHP",
  serviceChargeRateBasisPoints: 0,
  serviceChargeCentavos: 0,
  grossCentavos: 40000,
  merchantDiscountCentavos: 4000,
  payableCentavos: 36000,
  split: null,
  rounds: [TAB_ROUND],
  shares: [],
} as const;
describe("the staff tab detail schema", () => {
  it("keeps a round's public id and every field of its lines, which a by-item split is built from", () => {
    const parsed = staffTabDetailSchema.parse(structuredClone(TAB_DETAIL));

    expect(parsed).toEqual(TAB_DETAIL);
    expect(parsed.rounds[0].publicId).toBe(TAB_ROUND.publicId);
    expect(parsed.rounds[0].lines[0].orderItemId).toBe(TAB_ROUND.lines[0].orderItemId);
    expect(Object.keys(parsed.rounds[0]).sort()).toEqual([
      "cancellable", "chairLabel", "lines", "netCentavos", "orderId", "orderNumber", "placedAt", "publicId",
      "roundSequence", "status",
    ]);
    expect(Object.keys(parsed.rounds[0].lines[0]).sort()).toEqual([
      "bundleLabel", "cancelledQuantity", "lineTotalCentavos", "merchantDiscountCentavos", "modifiers", "name",
      "netLineTotalCentavos", "note", "orderItemId", "promotionLabel", "quantity", "unitPriceCentavos",
    ]);
  });
  it("refuses a round with no public id, because a by-item assignment could not name it", () => {
    const round = structuredClone(TAB_ROUND) as Record<string, unknown>;
    delete round.publicId;

    expect(staffTabDetailSchema.safeParse({ ...structuredClone(TAB_DETAIL), rounds: [round] }).success).toBe(false);
  });
});
