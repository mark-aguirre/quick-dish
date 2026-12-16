import type { CartItem } from "../cart/cart-reducer";
import type { StatutoryComparison } from "../promotions/promotion-schema";
import type { DiscountSelection } from "./checkout-client";

export const SCENE = "Ab1_-".repeat(6) + "Ab";
export const MENU_VERSION = 7;
export const ORDER_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
export const ORDER_TOKEN = "Zm9vYmFyYmF6cXV4MTIzNDU2Nzg5MDEyMzQ1Njc4OTA";
export const CLIENT_REQUEST_ID = "0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90";
export const CHECKOUT_URL = "https://checkout.paymongo.com/cs_test_1234#c2tfdGVzdF9zZWNyZXQ";

const id = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
export const SISIG_ID = id(1);
export const RICE_ID = id(2);
export const SIZE_GROUP_ID = id(50);
export const LARGE_OPTION_ID = id(51);
export const EGG_GROUP_ID = id(53);
export const EGG_OPTION_ID = id(52);
export const SISIG_IMAGE_URL = `/api/public/v1/tables/${SCENE}/product-images/${id(900)}`;

/** Two lines: a dish with a modifier and a note, and a plain one. Local total: 2 x 18500 + 1 x 3000 = 40000. */
export function cartItems(): CartItem[] {
  return [
    {
      productId: SISIG_ID,
      productName: "Pork sisig",
      imageUrl: SISIG_IMAGE_URL,
      unitPriceCentavos: 18500,
      quantity: 2,
      note: "No onions",
      selectedModifiers: [
        { groupId: SIZE_GROUP_ID, optionId: LARGE_OPTION_ID, name: "Large", priceDeltaCentavos: 2000 },
        { groupId: EGG_GROUP_ID, optionId: EGG_OPTION_ID, name: "Egg", priceDeltaCentavos: 0 },
      ],
    },
    { productId: RICE_ID, productName: "Garlic rice", unitPriceCentavos: 3000, quantity: 1, note: "", selectedModifiers: [] },
  ];
}

export const LOCAL_TOTAL = 40000;

/** The checkout calculation as the contract defines it, with the selection every response carries. */
export interface CheckoutCalculation {
  grossCentavos: number;
  merchantDiscountCentavos: number;
  postPromotionGrossCentavos: number;
  eligibleGrossCentavos: number;
  eligibleBaseCentavos: number;
  vatExemptCentavos: number;
  discountCentavos: number;
  nonEligibleCentavos: number;
  payableCentavos: number;
  /** The rate the order snapshotted, in basis points. Zero when the restaurant charges no service charge. */
  serviceChargeRateBasisPoints: number;
  serviceChargeCentavos: number;
  /** `payableCentavos + serviceChargeCentavos`: what the diner pays. */
  amountDueCentavos: number;
  selection: DiscountSelection | null;
}

type CheckoutStartOverrides = Partial<{
  state: "READY_FOR_PAYMENT" | "AWAITING_VERIFICATION";
  amountCentavos: number;
  checkoutUrl: string | null;
  calculation: Partial<CheckoutCalculation>;
}>;

/** The same body an API that has not been deployed yet would answer with: no `selection` key at all. */
export function withoutSelection<T extends { selection: unknown }>(calculation: T): Omit<T, "selection"> {
  const remaining = { ...calculation } as Record<string, unknown>;
  delete remaining.selection;
  return remaining as Omit<T, "selection">;
}

export function checkoutStart(overrides: CheckoutStartOverrides = {}) {
  const amount = overrides.amountCentavos ?? LOCAL_TOTAL;
  return {
    state: overrides.state ?? "READY_FOR_PAYMENT",
    orderPublicId: ORDER_ID,
    orderAccessToken: ORDER_TOKEN,
    checkoutUrl: Object.hasOwn(overrides, "checkoutUrl") ? overrides.checkoutUrl ?? null : CHECKOUT_URL,
    amountCentavos: amount,
    currency: "PHP",
    calculation: calculationFixture(amount, overrides.calculation),
  };
}

/** No claim by default, so no selection was made. */
function calculationFixture(amount: number, overrides: Partial<CheckoutCalculation> = {}): CheckoutCalculation {
  return {
    grossCentavos: LOCAL_TOTAL,
    merchantDiscountCentavos: 0,
    postPromotionGrossCentavos: LOCAL_TOTAL,
    eligibleGrossCentavos: 0,
    eligibleBaseCentavos: 0,
    vatExemptCentavos: 0,
    discountCentavos: 0,
    nonEligibleCentavos: LOCAL_TOTAL,
    payableCentavos: amount,
    // A restaurant that charges no service charge, which is where every restaurant starts.
    serviceChargeRateBasisPoints: 0,
    serviceChargeCentavos: 0,
    amountDueCentavos: amount,
    selection: null,
    ...overrides,
  };
}

/**
 * The recorded choice between the two lawful options, as every response carries it. The default is design
 * E2: the statutory benefit left less to pay, so the deal it bettered was forgone. Release 1 records no
 * customer preference, so `customerPreference` is null on every selection the server writes.
 */
export function selectionFixture(overrides: Partial<DiscountSelection> = {}): DiscountSelection {
  return {
    selectionVersion: "QUICKDISH_DISCOUNT_SELECTION_1.0",
    selectedOption: "STATUTORY",
    reason: "STATUTORY_LOWER_PAYABLE",
    merchantPayableCentavos: 90000,
    statutoryPayableCentavos: 71429,
    merchantDiscountForgoneCentavos: 10000,
    statutoryBenefitForgoneCentavos: 0,
    excludedRewardLineCount: 0,
    provisional: false,
    customerPreference: null,
    ...overrides,
  };
}

/**
 * What each of the two lawful options would cost the quoted cart, as the advisory comparison carries it.
 * The default is the release-2 case the choice control exists for: today's deal pays less, so it is the
 * recommendation and the diner may lawfully keep it.
 */
export function comparisonFixture(overrides: Partial<StatutoryComparison> = {}): StatutoryComparison {
  return {
    merchantPayableCentavos: 20000,
    statutoryPayableCentavos: 21429,
    recommendedOption: "MERCHANT",
    merchantSelectable: true,
    excludedRewardLineCount: 0,
    ...overrides,
  };
}

/**
 * Design E2 on the order page: the statutory benefit superseded the only deal, so the order's stored
 * merchant discount is zero and the campaign is listed as not granted. The deal must still be listed,
 * because the breakdown names it as not applied.
 */
export function supersededDealOrder() {
  return {
    promotions: [{ name: "Merienda 10", type: "PERCENTAGE", activation: "AUTOMATIC", discountCentavos: 10000, granted: false }],
    statutoryClaim: { type: "SENIOR_CITIZEN", status: "VERIFIED", maskedIdReference: "••••1234", rejectionReason: null },
    totalCentavos: 71429,
    calculation: {
      version: "QUICKDISH_CALCULATION_3.0",
      grossCentavos: 100000,
      merchantDiscountCentavos: 0,
      postPromotionGrossCentavos: 100000,
      eligibleBaseCentavos: 89286,
      vatExemptCentavos: 10714,
      statutoryDiscountCentavos: 17857,
      payableCentavos: 71429,
      serviceChargeRateBasisPoints: 0,
      serviceChargeCentavos: 0,
      amountDueCentavos: 71429,
      provisional: false,
      selection: selectionFixture(),
    },
  };
}

export function publicOrder(status: string, overrides: Record<string, unknown> = {}) {
  return {
    id: ORDER_ID,
    orderNumber: "20261124-0007",
    status,
    totalCentavos: LOCAL_TOTAL,
    serviceChargeCentavos: 0,
    currency: "PHP",
    restaurant: { name: "Mang Tomas Grill" },
    table: { label: "Table 12" },
    chair: { label: "Chair 03" },
    createdAt: "2026-11-24T04:15:00Z",
    items: [
      {
        name: "Pork sisig",
        quantity: 2,
        unitPriceCentavos: 16500,
        note: "No onions",
        lineTotalCentavos: 37000,
        merchantDiscountCentavos: 0,
        netLineTotalCentavos: 37000,
        promotionLabel: null,
        bundleLabel: null,
        modifiers: [{ group: "Size", name: "Large", priceDeltaCentavos: 2000 }],
      },
      {
        name: "Garlic rice",
        quantity: 1,
        unitPriceCentavos: 3000,
        note: null,
        lineTotalCentavos: 3000,
        merchantDiscountCentavos: 0,
        netLineTotalCentavos: 3000,
        promotionLabel: null,
        bundleLabel: null,
        modifiers: [],
      },
    ],
    timeline: [{ status: "AWAITING_PAYMENT", at: "2026-11-24T04:15:00Z" }],
    promotions: [],
    statutoryClaim: null,
    calculation: {
      version: "QUICKDISH_CALCULATION_2.0",
      grossCentavos: LOCAL_TOTAL,
      merchantDiscountCentavos: 0,
      postPromotionGrossCentavos: LOCAL_TOTAL,
      eligibleBaseCentavos: 0,
      vatExemptCentavos: 0,
      statutoryDiscountCentavos: 0,
      payableCentavos: LOCAL_TOTAL,
      serviceChargeRateBasisPoints: 0,
      serviceChargeCentavos: 0,
      amountDueCentavos: LOCAL_TOTAL,
      provisional: false,
      selection: null,
    },
    ...overrides,
  };
}

/** What the same-origin checkout route answers the browser on success. */
export function bffStarted(overrides: CheckoutStartOverrides & { orderId?: string } = {}): Response {
  const amount = overrides.amountCentavos ?? LOCAL_TOTAL;
  return Response.json({
    state: overrides.state ?? "READY_FOR_PAYMENT",
    orderId: overrides.orderId ?? ORDER_ID,
    checkoutUrl: Object.hasOwn(overrides, "checkoutUrl") ? overrides.checkoutUrl ?? null : CHECKOUT_URL,
    amountCentavos: amount,
    currency: "PHP",
    calculation: calculationFixture(amount, overrides.calculation),
  });
}

/** What the same-origin quote route answers while the diner is on the checkout page. */
export function bffQuote(
  overrides: Partial<{ merchantDiscountCentavos: number; promotions: { name: string; type: string; activation: string; offer: string; discountCentavos: number }[]; promoCode: { outcome: string; code: string | null }; statutoryComparison: StatutoryComparison | null; serviceChargeRateBasisPoints: number; serviceChargeCentavos: number }> = {},
): Response {
  const discount = overrides.merchantDiscountCentavos ?? 0;
  return Response.json({
    grossCentavos: LOCAL_TOTAL,
    merchantDiscountCentavos: discount,
    postPromotionSubtotalCentavos: LOCAL_TOTAL - discount,
    serviceChargeRateBasisPoints: overrides.serviceChargeRateBasisPoints ?? 0,
    serviceChargeCentavos: overrides.serviceChargeCentavos ?? 0,
    amountDueCentavos: LOCAL_TOTAL - discount + (overrides.serviceChargeCentavos ?? 0),
    currency: "PHP",
    lines: [
      { position: 0, grossCentavos: 37000, merchantDiscountCentavos: discount, netCentavos: 37000 - discount },
      { position: 1, grossCentavos: 3000, merchantDiscountCentavos: 0, netCentavos: 3000 },
    ],
    promotions: overrides.promotions ?? [],
    rewardLines: [],
    promoCode: overrides.promoCode ?? { outcome: "NOT_ENTERED", code: null },
    statutoryComparison: overrides.statutoryComparison ?? null,
  });
}

/** A fixed problem document like the ones the BFF routes send. */
export function bffProblem(status: number, code: string, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Fixed title", status, requestId: "req-1" }), {
    status,
    headers: { "Content-Type": "application/problem+json", ...headers },
  });
}
