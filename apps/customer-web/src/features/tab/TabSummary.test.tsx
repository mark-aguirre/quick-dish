import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { line, round, tab } from "./tab.fixture";
import { TabSummary } from "./TabSummary";

afterEach(cleanup);

const SCENE = "abcdefghijklmnopqrstuvwxyz012345";

/** One Pork Sisig at ₱295.00 under a 10% whole-order promotion: the round the production bill was made of. */
function sisigRound(sequence: number, overrides: { status?: ReturnType<typeof round>["status"] } = {}) {
  return round({
    publicId: `1111111${sequence}-1111-4111-8111-111111111111`,
    roundSequence: sequence,
    chairLabel: "Chair 01",
    lines: [
      line({
        orderItemId: `aaaaaaa${sequence}-1111-4111-8111-aaaaaaaaaaaa`,
        name: "Pork Sisig",
        quantity: 1,
        unitPriceCentavos: 29500,
        lineTotalCentavos: 29500,
        merchantDiscountCentavos: 2950,
        netLineTotalCentavos: 26550,
        promotionLabel: "10% off the whole order",
      }),
    ],
    netCentavos: 26550,
    ...overrides,
  });
}

describe("the tab summary", () => {
  it("shows the running total, the service charge and every round", () => {
    render(
      <TabSummary
        scene="abcdefghijklmnopqrstuvwxyz012345"
        tab={tab({
          serviceChargeRateBasisPoints: 1000,
          serviceChargeCentavos: 4800,
          amountDueCentavos: 52800,
          rounds: [round(), round({ publicId: "66666666-6666-4666-8666-666666666666", roundSequence: 2, chairLabel: "Chair 02" })],
        })}
      />,
    );

    expect(screen.getByRole("heading", { name: "Tab 7" })).toBeInTheDocument();
    expect(within(screen.getByTestId("tab-totals")).getByText("Service charge")).toBeInTheDocument();
    expect(screen.getByTestId("tab-amount-due")).toHaveTextContent("528.00");
    expect(screen.getByText("Round 1")).toBeInTheDocument();
    expect(screen.getByText("Round 2")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Add another round" })).toBeInTheDocument();
  });

  it("states what is paid and what is left once a share has paid", () => {
    render(<TabSummary scene="abcdefghijklmnopqrstuvwxyz012345" tab={tab({ paidCentavos: 24000 })} />);

    expect(screen.getByTestId("tab-paid")).toHaveTextContent("240.00");
    expect(screen.getByTestId("tab-outstanding")).toHaveTextContent("240.00");
  });

  it("states the food and drink at menu value, so the totals read down to the running total", () => {
    render(
      <TabSummary
        scene={SCENE}
        tab={tab({
          rounds: [sisigRound(1), sisigRound(2), sisigRound(3)],
          grossCentavos: 88500,
          merchantDiscountCentavos: 8850,
          payableCentavos: 79650,
          amountDueCentavos: 79650,
        })}
      />,
    );

    const totals = within(screen.getByTestId("tab-totals"));
    expect(screen.getByTestId("tab-gross")).toHaveTextContent("885.00");
    expect(screen.getByTestId("tab-merchant-discount")).toHaveTextContent("88.50");
    expect(screen.getByTestId("tab-amount-due")).toHaveTextContent("796.50");
    // 885.00 - 88.50 = 796.50: what the lines say is what the running total is.
    expect(totals.getByText("Food and drink")).toBeInTheDocument();
    // The rounds are listed at the same menu value, so they sum to the food and drink line.
    expect(screen.getAllByTestId("tab-round")).toHaveLength(3);
    for (const listed of screen.getAllByTestId("tab-round")) {
      expect(within(listed).getAllByText("295.00", { exact: false }).length).toBeGreaterThan(0);
    }
  });

  it("names a cancelled round and keeps its money off the bill", () => {
    render(
      <TabSummary
        scene={SCENE}
        tab={tab({
          rounds: [sisigRound(1, { status: "CANCELLED" }), sisigRound(2)],
          grossCentavos: 29500,
          merchantDiscountCentavos: 2950,
          payableCentavos: 26550,
          amountDueCentavos: 26550,
        })}
      />,
    );

    const [cancelled, live] = screen.getAllByTestId("tab-round");
    expect(within(cancelled!).getByText("Cancelled")).toBeVisible();
    expect(within(cancelled!).getByText("This round was cancelled and is not on the bill.")).toBeVisible();
    expect(within(cancelled!).getByText("Not on the bill")).toBeVisible();
    expect(within(cancelled!).queryByText("0.00", { exact: false })).not.toBeInTheDocument();
    expect(within(live!).getByText("With the kitchen")).toBeVisible();
    // Only the live round is on the bill, exactly as the server counted it.
    expect(screen.getByTestId("tab-gross")).toHaveTextContent("295.00");
    expect(screen.getByTestId("tab-amount-due")).toHaveTextContent("265.50");
  });

  it("lists the items of every round, not only the latest one", () => {
    render(
      <TabSummary
        scene={SCENE}
        tab={tab({
          rounds: [
            round({ lines: [line({ name: "Chicken Adobo" })] }),
            round({
              publicId: "66666666-6666-4666-8666-666666666666",
              roundSequence: 2,
              lines: [line({ orderItemId: "bbbbbbbb-1111-4111-8111-bbbbbbbbbbbb", name: "Garlic Rice" })],
            }),
            sisigRound(3),
          ],
          grossCentavos: 125500,
          payableCentavos: 122550,
          merchantDiscountCentavos: 2950,
          amountDueCentavos: 122550,
        })}
      />,
    );

    expect(screen.getByText("Chicken Adobo")).toBeVisible();
    expect(screen.getByText("Garlic Rice")).toBeVisible();
    expect(screen.getByText("Pork Sisig")).toBeVisible();
    expect(screen.getByText("10% off the whole order")).toBeVisible();
  });

  it("offers the bill only while the tab is open", () => {
    const settling = tab({ status: "SETTLING" });

    render(<TabSummary scene="abcdefghijklmnopqrstuvwxyz012345" tab={settling} onAskForBill={() => undefined} />);

    expect(screen.queryByRole("button", { name: "Ask for the bill" })).not.toBeInTheDocument();
  });
});
