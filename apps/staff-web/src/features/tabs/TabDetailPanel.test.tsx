import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { TabDetailPanel } from "./TabDetailPanel";
import type { StaffTabDetail, StaffTabRound } from "./tabs-view";

afterEach(cleanup);

/** One round of the production bill: a Pork Sisig at ₱295.00 under a 10% whole-order promotion. */
function round(sequence: number, overrides: Partial<StaffTabRound> = {}): StaffTabRound {
  return {
    orderId: `1111111${sequence}-1111-4111-8111-111111111111`,
    orderNumber: `A-00${sequence}`,
    roundSequence: sequence,
    chairLabel: "Chair 01",
    status: "NEW",
    placedAt: "2026-03-23T12:00:00Z",
    netCentavos: 26550,
    cancellable: true,
    ...overrides,
  };
}

function detail(overrides: Partial<StaffTabDetail> = {}): StaffTabDetail {
  return {
    id: "55555555-5555-4555-8555-555555555555",
    tabNumber: 1,
    tableLabel: "Demo Table 01",
    status: "OPEN",
    closedReason: null,
    openedAt: "2026-03-23T12:00:00Z",
    closedAt: null,
    flaggedAt: null,
    roundCount: 3,
    shareCount: 0,
    paidShareCount: 0,
    serviceChargeRateBasisPoints: 0,
    serviceChargeCentavos: 0,
    grossCentavos: 88500,
    merchantDiscountCentavos: 8850,
    payableCentavos: 79650,
    amountDueCentavos: 79650,
    paidCentavos: 0,
    unpaidCentavos: 0,
    currency: "PHP",
    rounds: [round(1), round(2), round(3)],
    shares: [],
    split: null,
    ...overrides,
  };
}

function panel(tab: StaffTabDetail) {
  return (
    <TabDetailPanel
      detail={tab}
      busy={false}
      onClose={() => undefined}
      onCloseTab={() => undefined}
      onMoveTab={() => undefined}
      onVoidShare={() => undefined}
      onTakeCash={() => undefined}
      onRefundShare={() => undefined}
      onViewReceipt={() => undefined}
    />
  );
}

describe("one tab in full", () => {
  it("states the food and drink at menu value, so the figures read down to the amount due", () => {
    render(panel(detail()));

    expect(screen.getByTestId("tab-gross")).toHaveTextContent("885.00");
    expect(screen.getByTestId("tab-merchant-discount")).toHaveTextContent("88.50");
    // 885.00 - 88.50 = 796.50: what the figures say is what the tab is owed.
    expect(screen.getByTestId("tab-amount-due")).toHaveTextContent("796.50");
  });

  it("names a cancelled round and keeps its money off the bill", () => {
    render(panel(detail({ rounds: [round(1, { status: "CANCELLED", netCentavos: 0, cancellable: false }), round(2)] })));

    const [cancelled, live] = screen.getAllByTestId("tab-round");
    expect(within(cancelled!).getByText("Cancelled")).toBeVisible();
    expect(within(cancelled!).getByText("Not on the bill")).toBeVisible();
    expect(within(cancelled!).queryByText("₱0.00")).not.toBeInTheDocument();
    expect(within(live!).getByText("New")).toBeVisible();
  });

  it("lists every round the tab carries", () => {
    render(panel(detail()));

    expect(screen.getAllByTestId("tab-round")).toHaveLength(3);
    for (const sequence of [1, 2, 3]) expect(screen.getByText(`Round ${sequence}`)).toBeVisible();
  });
});
