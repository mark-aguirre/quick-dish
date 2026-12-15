import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ReceiptDialog } from "./ReceiptDialog";
import { creditNote, printRecord, receipt, staffReceipt, RECEIPT_NUMBER } from "./receipt-fixtures";
import { json, ORDER_ID, problem } from "./refund-fixtures";
import type { StaffReceipt } from "./receipt-schema";

const fetchMock = vi.fn<typeof fetch>();
const onClose = vi.fn();
const print = vi.fn();

const RECEIPT_PATH = `/api/orders/${ORDER_ID}/receipt`;
const PRINTS_PATH = `${RECEIPT_PATH}/prints`;

function routeFetch(loaded: StaffReceipt = staffReceipt(), printReply: Response = json(printRecord({ reprint: false }), 201)) {
  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    if (url === PRINTS_PATH) return Promise.resolve(printReply.clone());
    if (url === RECEIPT_PATH && (init?.method ?? "GET") === "GET") return Promise.resolve(json(loaded));
    return Promise.resolve(json({ title: "unexpected" }, 500));
  });
}

const callsTo = (path: string, method = "GET") =>
  fetchMock.mock.calls.filter(([input, init]) => String(input) === path && (init?.method ?? "GET") === method);

function open() {
  return render(<ReceiptDialog orderId={ORDER_ID} orderNumber="20260323-0007" onClose={onClose} print={print} />);
}

beforeEach(() => {
  fetchMock.mockReset();
  onClose.mockReset();
  print.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("the staff receipt", () => {
  it("reads the receipt once and shows the document", async () => {
    routeFetch();
    open();

    expect(await screen.findByTestId("staff-receipt-document")).toBeInTheDocument();
    expect(screen.getByTestId("staff-receipt-number")).toHaveTextContent(RECEIPT_NUMBER);
    expect(screen.getByRole("heading", { level: 2, name: "System-generated receipt" })).toBeInTheDocument();
    expect(screen.getByTestId("staff-receipt-notice")).toHaveTextContent("not a BIR-accredited receipt or invoice");
    expect(screen.getByTestId("staff-receipt-amount-vatAmount")).toHaveTextContent("VAT (12%)");
    expect(callsTo(RECEIPT_PATH)).toHaveLength(1);
  });

  it("heads a receipt as official once the restaurant entered its permit", async () => {
    const base = receipt();
    routeFetch(staffReceipt({ receipt: { ...base, official: true, restaurant: { ...base.restaurant, birPermit: "Permit 0123-456-789" } } }));
    open();

    expect(await screen.findByRole("heading", { level: 2, name: "Official receipt" })).toBeInTheDocument();
    expect(screen.getByTestId("staff-receipt-permit")).toHaveTextContent("Permit 0123-456-789");
  });

  it("records the print before printing, and marks the document a reprint", async () => {
    routeFetch();
    open();
    fireEvent.click(await screen.findByTestId("staff-receipt-print"));

    await waitFor(() => expect(callsTo(PRINTS_PATH, "POST")).toHaveLength(1));
    expect(print).toHaveBeenCalledOnce();
    expect(fetchMock.mock.calls.findIndex(([input]) => String(input) === PRINTS_PATH)).toBeGreaterThan(-1);
    expect(await screen.findByTestId("staff-receipt-reprint")).toHaveTextContent("Reprint");
    expect(within(screen.getByTestId("staff-receipt-prints")).getByText(/Ana Reyes/)).toBeInTheDocument();
  });

  it("prints nothing when the print could not be recorded", async () => {
    routeFetch(staffReceipt(), problem("staff-unavailable", 502));
    open();
    fireEvent.click(await screen.findByTestId("staff-receipt-print"));

    expect(await screen.findByTestId("staff-receipt-print-failed")).toHaveTextContent("nothing was printed");
    expect(print).not.toHaveBeenCalled();
  });

  it("marks a receipt that was printed before as a reprint without printing again", async () => {
    routeFetch(staffReceipt({ reprint: true, prints: [printRecord()] }));
    open();

    const badge = await screen.findByTestId("staff-receipt-reprint");
    expect(badge).toHaveAttribute("title", expect.stringContaining(`A copy of receipt ${RECEIPT_NUMBER}, first printed`));
    expect(print).not.toHaveBeenCalled();
  });

  it("shows no reprint badge on a receipt nobody printed", async () => {
    routeFetch();
    open();

    await screen.findByTestId("staff-receipt-document");
    expect(screen.queryByTestId("staff-receipt-reprint")).not.toBeInTheDocument();
  });

  it("shows the credit notes a refund left behind", async () => {
    routeFetch(staffReceipt({
      receipt: receipt({
        creditNotes: [creditNote()],
        amounts: { ...receipt().amounts, refundedCentavos: 5000, netOfRefundsCentavos: 40000 },
      }),
    }));
    open();

    const notes = await screen.findByTestId("staff-receipt-credit-notes");
    expect(within(notes).getByTestId("staff-receipt-credit-note")).toHaveTextContent(`${RECEIPT_NUMBER}-CN1`);
    expect(notes).toHaveTextContent("An item wasn't available");
    expect(notes).toHaveTextContent("Sent");
    expect(screen.getByTestId("staff-receipt-amount-netOfRefunds")).toHaveTextContent("₱400.00");
  });

  it("shows the claim holder's name, which only the restaurant's own copy carries", async () => {
    routeFetch(staffReceipt({
      receipt: receipt({ statutoryDiscount: { type: "SENIOR_CITIZEN", status: "VERIFIED", maskedIdReference: "••••7788", idType: "Senior citizen ID", vatExemptCentavos: 4821, discountCentavos: 8036 } }),
      statutoryCustomerName: "Lolita Mercado",
    }));
    open();

    expect(await screen.findByTestId("staff-receipt-customer-name")).toHaveTextContent("Lolita Mercado");
    expect(screen.getByTestId("staff-receipt-statutory")).toHaveTextContent("••••7788");
  });

  it("says a non-VAT sale is non-VAT and prints no VAT row", async () => {
    const base = receipt();
    routeFetch(staffReceipt({
      receipt: {
        ...base,
        restaurant: { ...base.restaurant, vatRegistration: "NON_VAT" },
        amounts: { ...base.amounts, vatableSalesCentavos: 0, vatAmountCentavos: 0, nonVatSalesCentavos: 45000 },
      },
    }));
    open();

    expect(await screen.findByTestId("staff-receipt-non-vat")).toHaveTextContent("This restaurant is not VAT-registered.");
    expect(screen.queryByTestId("staff-receipt-amount-vatAmount")).not.toBeInTheDocument();
  });

  it("says a receipt waits for the payment to be confirmed, and offers no print", async () => {
    routeFetch();
    fetchMock.mockImplementation(() => Promise.resolve(problem("receipt-not-available", 409)));
    open();

    expect(await screen.findByTestId("staff-receipt-unavailable")).toHaveTextContent("ready once the payment is confirmed");
    expect(screen.queryByTestId("staff-receipt-print")).not.toBeInTheDocument();
  });

  it("explains a receipt it could not read at all", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(problem("staff-unavailable", 502)));
    open();

    expect(await screen.findByRole("alert")).toHaveTextContent("We couldn't open this receipt. Try again.");
  });
});
