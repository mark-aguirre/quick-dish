import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { TabDetailPanel } from "./TabDetailPanel";
import type { StaffTabDetail, StaffTabRound } from "./tabs-view";

afterEach(cleanup);

/** One round of the production bill: a Pork Sisig at ₱295.00 under a 10% whole-order promotion. */
function round(sequence: number, overrides: Partial<StaffTabRound> = {}): StaffTabRound {
  return {
    orderId: `1111111${sequence}-1111-4111-8111-111111111111`,
    publicId: `2222222${sequence}-2222-4222-8222-222222222222`,
    orderNumber: `A-00${sequence}`,
    roundSequence: sequence,
    chairLabel: "Chair 01",
    status: "NEW",
    placedAt: "2026-03-23T12:00:00Z",
    netCentavos: 26550,
    lines: [{
      orderItemId: `3333333${sequence}-3333-4333-8333-333333333333`,
      name: "Pork Sisig",
      quantity: 1,
      unitPriceCentavos: 29500,
      note: null,
      lineTotalCentavos: 29500,
      merchantDiscountCentavos: 2950,
      netLineTotalCentavos: 26550,
      promotionLabel: null,
      bundleLabel: null,
      modifiers: [],
      cancelledQuantity: 0,
    }],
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

function panel(tab: StaffTabDetail, onPrepareBill: () => void = () => undefined) {
  return (
    <TabDetailPanel
      detail={tab}
      busy={false}
      onClose={() => undefined}
      onCloseTab={() => undefined}
      onMoveTab={() => undefined}
      onPrepareBill={onPrepareBill}
      onVoidShare={() => undefined}
      onTakeCash={() => undefined}
      onRefundShare={() => undefined}
      onViewReceipt={() => undefined}
    />
  );
}

/** The live plan a settling tab carries, with one share of the whole bill. */
function split(): NonNullable<StaffTabDetail["split"]> {
  return {
    id: "66666666-6666-4666-8666-666666666666",
    mode: "FULL",
    shareCount: 1,
    amountDueCentavos: 79650,
    shares: [],
  };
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

describe("serving the table from the counter", () => {
  it("offers Add items and Prepare bill while the tab is open and takes food", () => {
    const prepare = vi.fn();
    render(panel(detail(), prepare));

    expect(screen.getByTestId("tab-add-items")).toHaveAttribute("href", "/order-entry?tab=55555555-5555-4555-8555-555555555555");

    fireEvent.click(screen.getByTestId("tab-prepare-bill"));

    expect(prepare).toHaveBeenCalledOnce();
  });

  it("stops offering the bill once a plan is live, because the shares are what is paid then", () => {
    render(panel(detail({ status: "SETTLING", split: split(), shareCount: 1 })));

    expect(screen.queryByTestId("tab-prepare-bill")).not.toBeInTheDocument();
    // A settling tab takes no more food, so there is nowhere to add it either.
    expect(screen.queryByTestId("tab-add-items")).not.toBeInTheDocument();
  });

  it("offers neither on a closed tab, which takes no food and owes no new share", () => {
    render(panel(detail({ status: "CLOSED", closedReason: "WALKOUT", closedAt: "2026-03-23T14:00:00Z" })));

    expect(screen.queryByTestId("tab-add-items")).not.toBeInTheDocument();
    expect(screen.queryByTestId("tab-prepare-bill")).not.toBeInTheDocument();
  });

  it("has nothing to split while no round is on the bill", () => {
    render(panel(detail({ rounds: [], roundCount: 0 })));

    expect(screen.getByTestId("tab-add-items")).toBeVisible();
    expect(screen.queryByTestId("tab-prepare-bill")).not.toBeInTheDocument();
  });
});
