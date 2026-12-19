import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { RegisterReadView } from "./RegisterReadView";
import { NOTICE, registerRead, zRead } from "./shift-fixtures";

afterEach(cleanup);

/** The blocks every read carries, named by the headings an owner reads down the page. */
const BLOCKS = ["Sales", "VAT", "Tenders", "Where sales came from", "Refunds and voids", "Drawer", "Invoices", "Open tabs"];

describe("RegisterReadView", () => {
  it("renders the same blocks for an X-read and for a Z-read", () => {
    const { unmount } = render(<RegisterReadView document={registerRead()} />);
    for (const block of BLOCKS) expect(screen.getByRole("heading", { name: block, level: 3 })).toBeInTheDocument();
    expect(screen.getByTestId("register-read-kind")).toHaveTextContent("X-READ");
    expect(screen.queryByRole("heading", { name: "Accumulated totals" })).not.toBeInTheDocument();
    unmount();

    render(<RegisterReadView document={zRead()} />);
    for (const block of BLOCKS) expect(screen.getByRole("heading", { name: block, level: 3 })).toBeInTheDocument();
    expect(screen.getByTestId("register-read-kind")).toHaveTextContent("Z-READ");
    expect(screen.getByRole("heading", { name: "Accumulated totals", level: 3 })).toBeInTheDocument();
  });

  it("prints the non-accreditation notice on both documents", () => {
    const { unmount } = render(<RegisterReadView document={registerRead()} />);
    expect(screen.getByTestId("register-read-notice")).toHaveTextContent(NOTICE);
    unmount();

    render(<RegisterReadView document={zRead()} />);
    expect(screen.getByTestId("register-read-notice")).toHaveTextContent(NOTICE);
  });

  it("prints the frozen permit identity and the day's invoice numbers on a Z-read", () => {
    render(<RegisterReadView document={zRead()} />);

    expect(screen.getByText("Permit FP-012-2026")).toBeInTheDocument();
    expect(screen.getByText("MIN MIN-0098")).toBeInTheDocument();
    expect(screen.getByText("Serial SN-4477")).toBeInTheDocument();
    expect(screen.getByText("Accreditation AN-2026-001")).toBeInTheDocument();
    expect(screen.getByText("OR-0000000031")).toBeInTheDocument();
    expect(screen.getByText("OR-0000000042")).toBeInTheDocument();
    expect(screen.getByTestId("register-read-grand-total")).toHaveTextContent("₱4,500.00");
  });

  it("states the drawer's over or short rather than folding it into the figures", () => {
    render(<RegisterReadView document={registerRead()} />);
    const drawer = within(screen.getByTestId("register-read-drawer"));

    expect(drawer.getByText("Expected in drawer")).toBeInTheDocument();
    expect(screen.getByTestId("register-read-variance")).toHaveTextContent("Short");
    expect(screen.getByTestId("register-read-variance")).toHaveTextContent("₱50.00");
    expect(drawer.getByText("Waiting for a manager’s approval")).toBeInTheDocument();
  });

  it("names cash with no shift and sales with no receipt, and hides both when there are none", () => {
    const { unmount } = render(<RegisterReadView document={registerRead()} />);
    expect(screen.queryByTestId("register-read-unattributed")).not.toBeInTheDocument();
    expect(screen.queryByTestId("register-read-unreceipted")).not.toBeInTheDocument();
    unmount();

    render(<RegisterReadView document={registerRead({
      drawer: { ...registerRead().drawer, unattributedCashCount: 2, unattributedCashCentavos: 35_000 },
      receipts: { ...registerRead().receipts, unreceiptedSaleCount: 1, unreceiptedSalesCentavos: 20_000 },
    })} />);

    expect(screen.getByTestId("register-read-unattributed")).toHaveTextContent("₱350.00");
    expect(screen.getByTestId("register-read-unreceipted")).toHaveTextContent("₱200.00");
  });

  it("renders a negative net as the figure it is, not as an error", () => {
    render(<RegisterReadView document={zRead({
      sales: { saleCount: 0, grossCentavos: 0, serviceChargeCentavos: 0, receiptedSalesCentavos: 0, refundedCentavos: 10_000, netSalesCentavos: -10_000 },
      refunds: { refundCount: 1, refundedCentavos: 10_000, priorPeriodRefundedCentavos: 10_000 },
    })} />);

    expect(screen.getByText("Net sales").parentElement).toHaveTextContent("-₱100.00");
    expect(screen.getByText("Reversing an earlier window").parentElement).toHaveTextContent("₱100.00");
  });
});
