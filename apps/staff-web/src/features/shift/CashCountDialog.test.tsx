import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CashCountDialog } from "./CashCountDialog";
import { SHIFT_ID, closedShift } from "./shift-fixtures";

const fetchMock = vi.fn<typeof fetch>();
const onClose = vi.fn();
const onClosed = vi.fn();
const REQUEST_KEY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const problem = (code: string, status = 409) =>
  Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Refused", status }), { status, headers: { "content-type": "application/problem+json" } }));

/** The close answers the shift and the drawer block it computed: expected PHP 3,500.00, counted PHP 3,450.00. */
const CLOSED = {
  ...closedShift(),
  drawer: {
    openingFloatCentavos: 200_000,
    cashSalesCentavos: 200_000,
    cashSaleCount: 8,
    cashRefundedCentavos: 0,
    paidInCentavos: 0,
    paidOutCentavos: 50_000,
    expectedCentavos: 350_000,
    countedCentavos: 345_000,
    varianceCentavos: -5_000,
    withinTolerance: false,
    varianceApproved: false,
    toleranceCentavos: 2_000,
    shiftCount: 1,
    unattributedCashCount: 0,
    unattributedCashCentavos: 0,
  },
};

function openDialog() {
  return render(<CashCountDialog shiftId={SHIFT_ID} onClosed={onClosed} onClose={onClose} />);
}

function bodyOf() {
  return JSON.parse(String(fetchMock.mock.calls.at(-1)?.[1]?.body)) as Record<string, unknown>;
}

beforeEach(() => {
  fetchMock.mockReset();
  onClose.mockReset();
  onClosed.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => REQUEST_KEY) });
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("CashCountDialog", () => {
  it("keeps the expected total out of the page until the count is submitted", async () => {
    fetchMock.mockReturnValueOnce(json(CLOSED));
    const { container } = openDialog();

    // The blind count: nothing on screen states the figure the count will be judged against.
    expect(container.textContent).not.toContain("3,500.00");
    expect(screen.queryByTestId("cash-count-expected")).not.toBeInTheDocument();
    expect(screen.getByText("The expected total is shown once you submit the count, never before it.")).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText(/Counted total/), { target: { value: "3450" } });
    expect(container.textContent).not.toContain("3,500.00");

    fireEvent.click(screen.getByRole("button", { name: "Submit count and close" }));

    await waitFor(() => expect(screen.getByTestId("cash-count-expected")).toHaveTextContent("₱3,500.00"));
    expect(screen.getByTestId("cash-count-counted")).toHaveTextContent("₱3,450.00");
    expect(screen.getByTestId("cash-count-verdict")).toHaveTextContent("Short");
    expect(screen.getByTestId("cash-count-verdict")).toHaveTextContent("₱50.00");
    expect(screen.getByTestId("cash-count-approval-needed")).toBeInTheDocument();
  });

  it("sends the counted total and the note under one request key, and names no expected amount", async () => {
    fetchMock.mockReturnValueOnce(json(CLOSED));
    openDialog();

    fireEvent.change(screen.getByLabelText(/Counted total/), { target: { value: "3450.50" } });
    fireEvent.change(screen.getByLabelText(/Note/), { target: { value: "  Coins in the tray  " } });
    fireEvent.click(screen.getByRole("button", { name: "Submit count and close" }));

    await waitFor(() => expect(onClosed).toHaveBeenCalledWith(CLOSED));
    expect(fetchMock.mock.calls[0][0]).toBe(`/api/shifts/${SHIFT_ID}/close`);
    expect(bodyOf()).toEqual({ clientRequestId: REQUEST_KEY, countedCentavos: 345_050, note: "Coins in the tray" });
  });

  it("will not submit a count it cannot send, and says why", () => {
    openDialog();
    const submit = screen.getByRole("button", { name: "Submit count and close" });

    expect(submit).toBeDisabled();

    fireEvent.change(screen.getByLabelText(/Counted total/), { target: { value: "three thousand" } });
    expect(submit).toBeDisabled();
    expect(screen.getByText("Enter an amount in pesos, such as 2000 or 1500.50.")).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText(/Counted total/), { target: { value: "0" } });
    expect(submit).toBeEnabled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("explains a shift that is already closed without closing anything", async () => {
    fetchMock.mockReturnValueOnce(problem("shift-not-closable"));
    openDialog();

    fireEvent.change(screen.getByLabelText(/Counted total/), { target: { value: "3450" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit count and close" }));

    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent("This shift is already closed."));
    expect(onClosed).not.toHaveBeenCalled();
  });
});
