import { cleanup, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ORDER_ID } from "../checkout/checkout.fixture";
import { Receipt } from "./Receipt";
import { nonVatReceiptFixture, receiptFixture, RECEIPT_NUMBER } from "./receipt.fixture";
import type { Receipt as ReceiptData } from "./receipt-schema";

const fetchMock = vi.fn<typeof fetch>();
const print = vi.fn();

function replies(body: unknown, status = 200) {
  fetchMock.mockResolvedValue(new Response(JSON.stringify(body), { status, headers: { "content-type": status === 200 ? "application/json" : "application/problem+json" } }));
}

async function open(receipt: ReceiptData = receiptFixture()) {
  replies(receipt);
  render(<Receipt orderId={ORDER_ID} print={print} />);
  return screen.findByTestId("receipt-document");
}

beforeEach(() => {
  fetchMock.mockReset();
  print.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("the diner's receipt", () => {
  it("reads it from the same-origin route with the order cookie and nothing else", async () => {
    await open();

    expect(fetchMock).toHaveBeenCalledOnce();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`/api/orders/${ORDER_ID}/receipt`);
    expect(init.credentials).toBe("same-origin");
    expect(init.cache).toBe("no-store");
  });

  it("heads an unregistered receipt as system-generated and always prints the notice", async () => {
    await open();

    expect(screen.getByTestId("receipt-heading")).toHaveTextContent("System-generated receipt");
    expect(screen.getByTestId("receipt-notice")).toHaveTextContent("not a BIR-accredited receipt or invoice");
    expect(screen.getByTestId("receipt-number")).toHaveTextContent(RECEIPT_NUMBER);
  });

  it("heads a receipt as official and prints the permit verbatim once the restaurant entered one", async () => {
    const base = receiptFixture();
    await open({ ...base, official: true, restaurant: { ...base.restaurant, birPermit: "Permit 0123-456-789", invoiceSeries: "OR 0001 to 5000" } });

    expect(screen.getByTestId("receipt-heading")).toHaveTextContent("Official receipt");
    expect(screen.getByTestId("receipt-permit")).toHaveTextContent("Permit 0123-456-789");
    expect(screen.getByText("OR 0001 to 5000")).toBeInTheDocument();
    expect(screen.getByTestId("receipt-notice")).toBeInTheDocument();
  });

  it("shows the VAT breakdown, the legal identity and the payment method", async () => {
    await open();

    const amounts = screen.getByTestId("receipt-amounts");
    expect(within(amounts).getByTestId("receipt-amount-vatableSales")).toHaveTextContent("₱892.86");
    expect(within(amounts).getByTestId("receipt-amount-vatAmount")).toHaveTextContent("VAT (12%)");
    expect(within(amounts).getByTestId("receipt-amount-totalDue")).toHaveTextContent("₱1,000.00");
    expect(screen.getByText("TIN 123-456-789-000")).toBeInTheDocument();
    expect(screen.getByText("Casa Verde Food Corporation")).toBeInTheDocument();
    expect(screen.getByTestId("receipt-payment-method")).toHaveTextContent("GCash");
  });

  it("says non-VAT on a non-VAT restaurant and prints no VAT row", async () => {
    await open(nonVatReceiptFixture());

    expect(screen.getByTestId("receipt-non-vat")).toHaveTextContent("This restaurant is not VAT-registered.");
    expect(screen.getByTestId("receipt-amount-nonVatSales")).toHaveTextContent("₱1,000.00");
    expect(screen.queryByTestId("receipt-amount-vatAmount")).not.toBeInTheDocument();
  });

  it("shows the Senior citizen discount with its reference and its two amounts", async () => {
    await open();

    const statutory = screen.getByTestId("receipt-statutory");
    expect(within(statutory).getByRole("heading", { name: "Senior citizen discount" })).toBeInTheDocument();
    expect(statutory).toHaveTextContent("Staff verified this claim.");
    expect(statutory).toHaveTextContent("••••7788");
    expect(statutory).toHaveTextContent("₱107.14");
    expect(statutory).toHaveTextContent("₱178.57");
  });

  it("lists every credit note with its number, reason and state", async () => {
    await open();

    const notes = screen.getAllByTestId("receipt-credit-note");
    expect(notes).toHaveLength(1);
    expect(notes[0]).toHaveTextContent(`${RECEIPT_NUMBER}-CN1`);
    expect(notes[0]).toHaveTextContent("An item wasn't available");
    expect(notes[0]).toHaveTextContent("Sent");
    expect(notes[0]).toHaveTextContent("₱200.00");
  });

  it("prints through the browser's own dialog, which is what offers Save as PDF", async () => {
    await open();

    screen.getByTestId("receipt-print").click();

    expect(print).toHaveBeenCalledOnce();
  });

  it("tells the diner a receipt waits for the payment to be confirmed", async () => {
    replies({ type: "urn:quickdish:problem:receipt-not-available", title: "Not yet." }, 409);
    render(<Receipt orderId={ORDER_ID} print={print} />);

    expect(await screen.findByTestId("receipt-unavailable")).toHaveTextContent("Your receipt is ready once the payment is confirmed.");
  });

  it("says a receipt cannot be opened in another browser, naming no cookie", async () => {
    replies({ type: "urn:quickdish:problem:order-not-found", title: "No." }, 404);
    render(<Receipt orderId={ORDER_ID} print={print} />);

    expect(await screen.findByRole("heading", { name: "We can’t open this receipt" })).toBeInTheDocument();
    expect(document.body.textContent).not.toContain("qd_order_");
  });

  it("offers one way out when the receipt cannot be read right now", async () => {
    replies({ title: "nope" }, 502);
    render(<Receipt orderId={ORDER_ID} print={print} />);

    expect(await screen.findByRole("alert")).toHaveTextContent("We can’t open your receipt right now.");
    replies(receiptFixture());
    screen.getByRole("button", { name: "Try again" }).click();
    await waitFor(() => expect(screen.getByTestId("receipt-document")).toBeInTheDocument());
  });

  it("never shows a token, a provider payload or an unmasked reference", async () => {
    await open();

    expect(document.body.textContent).not.toMatch(/sk_|Bearer |X-Order-Token/);
  });
});
