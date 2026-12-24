import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { TenderAllocationPanel } from "./TenderAllocationPanel";
import type { PaymentAllocation } from "./TenderAllocationPanel";

const onAmountChange = vi.fn();

function allocation(overrides: Partial<PaymentAllocation> = {}): PaymentAllocation {
  return {
    paymentId: "66666666-6666-4666-8666-666666666666",
    status: "PAID",
    method: "cash",
    amountCentavos: 20_000,
    tenderedCentavos: 20_000,
    changeCentavos: 0,
    collectedBy: null,
    createdAt: "2026-03-23T11:40:00Z",
    paidAt: "2026-03-23T11:40:00Z",
    ...overrides,
  };
}

function openPanel(props: Partial<Parameters<typeof TenderAllocationPanel>[0]> = {}) {
  return render(
    <TenderAllocationPanel
      amountDueCentavos={45_000}
      remainingCentavos={25_000}
      allocations={[allocation()]}
      amount=""
      allocatedCentavos={undefined}
      disabled={false}
      onAmountChange={onAmountChange}
      {...props}
    />,
  );
}

afterEach(() => { cleanup(); onAmountChange.mockReset(); });

describe("the split-tender panel", () => {
  it("shows the balance the server answered, not a subtraction of its own", () => {
    openPanel();

    expect(screen.getByTestId("allocation-remaining")).toHaveTextContent("₱250.00");
    const tenders = screen.getByTestId("allocation-tenders");
    expect(tenders).toHaveTextContent("Bill");
    expect(tenders).toHaveTextContent("₱450.00");
    expect(tenders).toHaveTextContent("Cash");
    expect(tenders).toHaveTextContent("₱200.00");
  });

  it("settles the whole balance when the cashier types nothing", () => {
    openPanel();

    expect(screen.getByText("Leave this to settle the whole ₱250.00 balance.")).toBeInTheDocument();
  });

  it("says what a typed allocation settles", () => {
    openPanel({ amount: "100", allocatedCentavos: 10_000 });

    expect(screen.getByText("Settling ₱100.00 of this bill.")).toBeInTheDocument();
    expect(screen.getByRole("textbox")).toHaveAttribute("aria-invalid", "false");
  });

  it("refuses an allocation above what the bill still owes", () => {
    openPanel({ amount: "300", allocatedCentavos: 30_000 });

    expect(screen.getByText("This bill only has ₱250.00 left to pay.")).toBeInTheDocument();
    expect(screen.getByRole("textbox")).toHaveAttribute("aria-invalid", "true");
  });

  it("takes digits from the keypad and hands the field back to the dialog", () => {
    openPanel({ amount: "10" });

    fireEvent.keyDown(screen.getByRole("textbox"), { key: "5" });

    expect(onAmountChange).toHaveBeenCalledWith("105");
  });

  it("names a tender that has not settled, so a pending row is never read as money taken", () => {
    openPanel({ allocations: [allocation(), allocation({ paymentId: "88888888-8888-4888-8888-888888888888", status: "PENDING", method: "gcash", amountCentavos: 25_000 })] });

    expect(screen.getByTestId("allocation-tenders")).toHaveTextContent("GCash · Waiting for payment");
  });

  it("draws no tender list for a bill nothing has been taken against", () => {
    openPanel({ allocations: [], remainingCentavos: 45_000 });

    expect(screen.queryByTestId("allocation-tenders")).not.toBeInTheDocument();
    expect(screen.getByTestId("allocation-remaining")).toHaveTextContent("₱450.00");
  });
});
