import type { components } from "@quickdish/api-client";

type Detail = components["schemas"]["StaffOrderDetail"];
type Refund = components["schemas"]["OrderRefund"];

export const ORDER_ID = "22222222-2222-4222-8222-222222222222";
export const ADOBO_ID = "33333333-3333-4333-8333-333333333333";
export const DRINK_ID = "44444444-4444-4444-8444-444444444444";

/** One paid, fully refundable order: 2 x Chicken adobo at P200.00 and 1 x Soft drink at P50.00. */
export function detail(overrides: Partial<Detail> = {}): Detail {
  return {
    id: ORDER_ID,
    orderNumber: "20260323-0007",
    tableNumber: "Table 7",
    chairNumber: "Chair 01",
    status: "NEW",
    version: 3,
    totalCentavos: 45000,
    currency: "PHP",
    createdAt: "2026-03-23T11:00:00Z",
    updatedAt: "2026-03-23T11:30:00Z",
    cancelledAt: null,
    refundState: "NONE",
    refundedCentavos: 0,
    // Paid through the provider, which is the sale a refund reverses; a counter sale overrides this with CASH.
    paymentMethod: "PROVIDER",
    items: [
      {
        name: "Chicken adobo",
        quantity: 2,
        unitPriceCentavos: 20000,
        note: null,
        lineTotalCentavos: 40000,
        merchantDiscountCentavos: 0,
        netLineTotalCentavos: 40000,
        cancelledQuantity: 0,
        orderItemId: ADOBO_ID,
        refundableQuantity: 2,
        promotionLabel: null,
        bundleLabel: null,
        modifiers: [],
      },
      {
        name: "Soft drink",
        quantity: 1,
        unitPriceCentavos: 5000,
        note: null,
        lineTotalCentavos: 5000,
        merchantDiscountCentavos: 0,
        netLineTotalCentavos: 5000,
        cancelledQuantity: 0,
        orderItemId: DRINK_ID,
        refundableQuantity: 1,
        promotionLabel: null,
        bundleLabel: null,
        modifiers: [],
      },
    ],
    timeline: [{ status: "NEW", at: "2026-03-23T11:30:00Z" }],
    refunds: [],
    refundableCentavos: 45000,
    refundPendingCentavos: 0,
    ...overrides,
  } as Detail;
}

export function refund(overrides: Partial<Refund> = {}): Refund {
  return {
    id: "55555555-5555-4555-8555-555555555555",
    orderId: ORDER_ID,
    paymentId: "66666666-6666-4666-8666-666666666666",
    mode: "FULL",
    status: "SUCCEEDED",
    reasonCode: "ITEM_UNAVAILABLE",
    note: null,
    amountCentavos: 45000,
    grossCentavos: 45000,
    merchantDiscountCentavos: 0,
    vatExemptCentavos: 0,
    statutoryDiscountCentavos: 0,
    // A refund of an order that carried no service charge, so the amount is the food and drink alone.
    serviceChargeCentavos: 0,
    currency: "PHP",
    lines: [],
    providerRefundId: "ref_…7890",
    claimLink: null,
    failureCode: null,
    requestedBy: "77777777-7777-4777-8777-777777777777",
    requestedByName: "Ana Reyes",
    requestedAt: "2026-03-23T12:00:00Z",
    settledAt: "2026-03-23T12:00:05Z",
    createdAt: "2026-03-23T12:00:00Z",
    updatedAt: "2026-03-23T12:00:05Z",
    ...overrides,
  } as Refund;
}

/** A refused request as the BFF forwards it: an RFC 9457 problem whose type carries the stable slug. */
export function problem(code: string, status = 409): Response {
  return new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: code, status }), {
    status,
    headers: { "content-type": "application/problem+json" },
  });
}

export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
}
