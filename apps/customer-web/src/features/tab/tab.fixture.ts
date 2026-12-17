import type { Tab, TabRound, TabRoundItem, TabShare, TabSplit } from "./tab-schema";

const LINE = {
  orderItemId: "aaaaaaaa-1111-4111-8111-aaaaaaaaaaaa",
  name: "Chicken Adobo",
  quantity: 2,
  unitPriceCentavos: 24000,
  note: null,
  lineTotalCentavos: 48000,
  merchantDiscountCentavos: 0,
  netLineTotalCentavos: 48000,
  cancelledQuantity: 0,
  promotionLabel: null,
  bundleLabel: null,
  modifiers: [],
};

export function line(overrides: Partial<TabRoundItem> = {}): TabRoundItem {
  return { ...LINE, ...overrides };
}

export function round(overrides: Partial<TabRound> = {}): TabRound {
  return {
    publicId: "11111111-1111-4111-8111-111111111111",
    roundSequence: 1,
    placedAt: "2026-03-23T12:00:00Z",
    status: "NEW",
    chairLabel: "Chair 01",
    lines: [line()],
    netCentavos: 48000,
    ...overrides,
  };
}

export function share(overrides: Partial<TabShare> = {}): TabShare {
  return {
    id: "22222222-2222-4222-8222-222222222222",
    shareIndex: 0,
    label: "Share 1 of 2",
    status: "PLANNED",
    payableCentavos: 24000,
    merchantDiscountCentavos: 0,
    statutoryDiscountCentavos: 0,
    serviceChargeCentavos: 0,
    amountDueCentavos: 24000,
    receiptAvailable: false,
    statutoryClaim: null,
    ...overrides,
  };
}

export function split(overrides: Partial<TabSplit> = {}): TabSplit {
  return {
    id: "33333333-3333-4333-8333-333333333333",
    mode: "EVEN",
    shareCount: 2,
    amountDueCentavos: 48000,
    shares: [share(), share({ id: "44444444-4444-4444-8444-444444444444", shareIndex: 1, label: "Share 2 of 2" })],
    ...overrides,
  };
}

export function tab(overrides: Partial<Tab> = {}): Tab {
  return {
    publicId: "55555555-5555-4555-8555-555555555555",
    tabNumber: 7,
    tableLabel: "Table 12",
    status: "OPEN",
    openedAt: "2026-03-23T12:00:00Z",
    rounds: [round()],
    grossCentavos: 48000,
    merchantDiscountCentavos: 0,
    payableCentavos: 48000,
    serviceChargeRateBasisPoints: 0,
    serviceChargeCentavos: 0,
    amountDueCentavos: 48000,
    paidCentavos: 0,
    split: null,
    ...overrides,
  };
}
