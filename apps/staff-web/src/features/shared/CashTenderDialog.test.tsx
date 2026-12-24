import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { REGISTER_ID } from "../shift/shift-fixtures";
import { CashTenderDialog } from "./CashTenderDialog";

/** Which drawer this terminal is bound to, as the printer hook answers it. */
const printerState: { registerId?: string } = {};
vi.mock("../printing/useReceiptPrinter", () => ({
  useReceiptPrinter: () => ({ registerId: printerState.registerId, paper: "80MM", ready: true, refresh: () => undefined }),
}));

const fetchMock = vi.fn<typeof fetch>();
const onClose = vi.fn();
const onCollected = vi.fn();
const REQUEST_KEY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const PAYMENT_ID = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const TENDER_PATH = "/api/orders/cccccccc-cccc-4ccc-8ccc-cccccccccccc/cash-payment";

const json = (body: unknown, status = 201) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const problem = (code: string, status = 409) =>
  Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Refused", status }), { status, headers: { "content-type": "application/problem+json" } }));

function collected(overrides: Record<string, unknown> = {}) {
  return {
    paymentId: PAYMENT_ID,
    subjectKind: "ORDER",
    orderNumber: "20260323-0007",
    paymentReference: null,
    amountDueCentavos: 34_200,
    tenderedCentavos: 50_000,
    changeCentavos: 15_800,
    paidAt: "2026-03-23T04:10:00Z",
    subjectStatus: "NEW",
    receiptAvailable: true,
    ...overrides,
  };
}

function openTender(props: Partial<Parameters<typeof CashTenderDialog>[0]> = {}) {
  return render(
    <CashTenderDialog
      amountDueCentavos={34_200}
      tenderPath={TENDER_PATH}
      subject="Order 20260323-0007"
      onCollected={onCollected}
      onClose={onClose}
      {...props}
    />,
  );
}

/** Only the tender: the dialog also reads which drawer this terminal works, and that read carries no body. */
function tenderCalls() {
  return fetchMock.mock.calls.filter(([input]) => String(input) === TENDER_PATH);
}

function bodyOf(call = -1) {
  return JSON.parse(String(tenderCalls().at(call)?.[1]?.body)) as Record<string, unknown>;
}

/** Answers the tender with one response, leaving the terminal's own reads answering as they do. */
function answerTender(response: Promise<Response>) {
  const answered = fetchMock.getMockImplementation()!;
  fetchMock.mockImplementation((input, init) => (String(input) === TENDER_PATH ? response : answered(input, init)));
}

beforeEach(() => {
  fetchMock.mockReset();
  onClose.mockReset();
  onCollected.mockReset();
  printerState.registerId = undefined;
  // The dialog asks which drawer this terminal is working, so a settled sale can print on that register's
  // printer. These cases run at a terminal with no shift open: no drawer, no paired printer, and the browser's
  // own print dialog is the declared fallback.
  fetchMock.mockImplementation((input) =>
    String(input).startsWith("/api/shifts/current")
      ? Promise.resolve(new Response(null, { status: 204 }))
      : json({ title: "unexpected" }, 500));
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => REQUEST_KEY) });
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("CashTenderDialog", () => {
  it("will not confirm until the tender covers the amount due, and never above the change cap", () => {
    openTender();
    const confirm = screen.getByRole("button", { name: "Confirm cash payment" });
    const field = screen.getByLabelText(/Cash received/);

    expect(confirm).toBeDisabled();

    fireEvent.change(field, { target: { value: "300" } });
    expect(confirm).toBeDisabled();
    expect(screen.getByText("That doesn't cover the ₱342.00 due.")).toBeInTheDocument();

    fireEvent.change(field, { target: { value: "500" } });
    expect(confirm).toBeEnabled();
    expect(screen.getByTestId("cash-change-preview")).toHaveTextContent("₱158.00");

    // Exactly ₱10,000 of change is the cap and is allowed; one centavo more is an extra zero somewhere.
    fireEvent.change(field, { target: { value: "10342" } });
    expect(confirm).toBeEnabled();

    fireEvent.change(field, { target: { value: "10342.01" } });
    expect(confirm).toBeDisabled();
    expect(tenderCalls()).toHaveLength(0);
  });

  it("fills the field from a quick tender and offers no note smaller than the amount due", () => {
    openTender();

    expect(screen.queryByRole("button", { name: "₱20.00" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "₱100.00" })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "₱500.00" }));
    expect(screen.getByLabelText(/Cash received/)).toHaveValue("500.00");

    fireEvent.click(screen.getByRole("button", { name: "Exact" }));
    expect(screen.getByLabelText(/Cash received/)).toHaveValue("342.00");
    expect(screen.getByTestId("cash-change-preview")).toHaveTextContent("₱0.00");
  });

  it("sends the amount it showed with one request key, and reads back the change the server computed", async () => {
    answerTender(json(collected()));
    openTender();

    fireEvent.change(screen.getByLabelText(/Cash received/), { target: { value: "500" } });
    fireEvent.click(screen.getByRole("button", { name: "Confirm cash payment" }));

    await waitFor(() => expect(screen.getByTestId("cash-change")).toHaveTextContent("₱158.00"));
    expect(tenderCalls()).toHaveLength(1);
    expect(bodyOf()).toEqual({ clientRequestId: REQUEST_KEY, tenderedCentavos: 50_000, expectedAmountDueCentavos: 34_200 });
    expect(onCollected).toHaveBeenCalledWith(collected());
  });

  it("names the drawer this terminal is working, so the money is counted where it went", async () => {
    // The terminal owns the drawer, not the person: it sends the register its shift is open on with the tender.
    // Without it the server would have to guess which till the notes went into, and with two registers trading it
    // refuses rather than guessing. The drawer is stubbed here, because which register a terminal is bound to is
    // the printer hook's question and is answered in its own test.
    printerState.registerId = REGISTER_ID;
    answerTender(json(collected()));
    openTender();

    fireEvent.change(screen.getByLabelText(/Cash received/), { target: { value: "500" } });
    fireEvent.click(screen.getByRole("button", { name: "Confirm cash payment" }));

    await waitFor(() => expect(tenderCalls()).toHaveLength(1));
    expect(bodyOf()).toEqual({ clientRequestId: REQUEST_KEY, tenderedCentavos: 50_000, expectedAmountDueCentavos: 34_200, registerId: REGISTER_ID });
  });

  it("clears the tender after a refusal, so nobody confirms a figure they did not read", async () => {
    answerTender(problem("payment-in-progress"));
    openTender();

    fireEvent.change(screen.getByLabelText(/Cash received/), { target: { value: "500" } });
    fireEvent.click(screen.getByRole("button", { name: "Confirm cash payment" }));

    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent("Someone may still be paying for this online."));
    expect(screen.getByLabelText(/Cash received/)).toHaveValue("");
    expect(screen.getByRole("button", { name: "Confirm cash payment" })).toBeDisabled();
    expect(onCollected).not.toHaveBeenCalled();
  });

  it("re-reads the subject when the amount moved, and shows the new figure rather than retrying", async () => {
    answerTender(problem("cash-amount-changed"));
    const onAmountChanged = vi.fn().mockResolvedValue(28_000);
    openTender({ onAmountChanged });

    fireEvent.change(screen.getByLabelText(/Cash received/), { target: { value: "500" } });
    fireEvent.click(screen.getByRole("button", { name: "Confirm cash payment" }));

    await waitFor(() => expect(screen.getByTestId("cash-amount-due")).toHaveTextContent("₱280.00"));
    expect(onAmountChanged).toHaveBeenCalledTimes(1);
    expect(screen.getByRole("alert")).toHaveTextContent("The amount due changed.");
    expect(screen.getByRole("button", { name: "Confirm cash payment" })).toBeDisabled();
    expect(tenderCalls()).toHaveLength(1);
    expect(onCollected).not.toHaveBeenCalled();
  });
});
