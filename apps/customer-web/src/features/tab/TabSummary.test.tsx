import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { round, tab } from "./tab.fixture";
import { TabSummary } from "./TabSummary";

afterEach(cleanup);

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

  it("offers the bill only while the tab is open", () => {
    const settling = tab({ status: "SETTLING" });

    render(<TabSummary scene="abcdefghijklmnopqrstuvwxyz012345" tab={settling} onAskForBill={() => undefined} />);

    expect(screen.queryByRole("button", { name: "Ask for the bill" })).not.toBeInTheDocument();
  });
});
