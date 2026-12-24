import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PaymentAttentionActions } from "./PaymentAttentionActions";
import type { PaymentAttentionAction, PaymentAttentionRow } from "./payment-view";

vi.mock("next/link", () => ({ default: ({ children, href }: { children: React.ReactNode; href: string }) => <a href={href}>{children}</a> }));

const fetchMock = vi.fn<typeof fetch>();
const onActed = vi.fn();
const PAYMENT_ID = "77777777-7777-4777-8777-777777777777";
const ORDER_ID = "22222222-2222-4222-8222-222222222222";
const REQUEST_KEY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

const json = (body: unknown, status = 200) =>
  Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const problem = (code: string, status = 409) =>
  Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Refused", status }),
    { status, headers: { "content-type": "application/problem+json" } }));

function row(overrides: Partial<PaymentAttentionRow> = {}): PaymentAttentionRow {
  return {
    paymentId: PAYMENT_ID,
    reason: "STALE_PENDING",
    subjectKind: "ORDER",
    subjectId: ORDER_ID,
    subjectLabel: "Order 20260323-0007",
    status: "PENDING",
    amountCentavos: 45_000,
    method: "gcash",
    createdAt: "2026-03-23T11:00:00Z",
    lastFailureCode: null,
    reconciliationCode: "STALE_UNPAID",
    availableActions: ["COLLECT_CASH", "CANCEL_UNPAID_ORDER", "RECREATE_ORDER"],
    ...overrides,
  };
}

function outcome(action: PaymentAttentionAction, overrides: Record<string, unknown> = {}) {
  return {
    paymentId: PAYMENT_ID,
    action,
    paymentStatus: "FAILED",
    orderId: ORDER_ID,
    heldCartId: null,
    changeCentavos: null,
    ...overrides,
  };
}

function bodyOf(call = -1) {
  return JSON.parse(String(fetchMock.mock.calls.at(call)?.[1]?.body)) as Record<string, unknown>;
}

beforeEach(() => {
  fetchMock.mockReset();
  onActed.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => REQUEST_KEY) });
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("the Needs attention actions", () => {
  it("offers only the three safe acts, and never a way to mark a payment paid", () => {
    render(<PaymentAttentionActions row={row()} onActed={onActed} />);

    const labels = screen.getAllByRole("button").map((button) => button.textContent);
    expect(labels).toEqual(["Take cash", "Cancel unpaid order", "Recreate order"]);
    // Whether a provider payment arrived is the provider's answer. Nothing here can assert it.
    expect(document.body.textContent).not.toMatch(/mark (as )?paid/i);
  });

  it("says why the payment is in the queue", () => {
    render(<PaymentAttentionActions row={row({ lastFailureCode: "card_declined" })} onActed={onActed} />);

    expect(screen.getByRole("heading", { name: "Needs attention", level: 3 })).toBeInTheDocument();
    expect(document.body.textContent).toContain("card_declined");
    expect(document.body.textContent).toContain("STALE_UNPAID");
  });

  it("takes cash through the shipped counter path and reports the change the server computed", async () => {
    fetchMock.mockImplementation(() => json(outcome("COLLECT_CASH", { paymentStatus: "PAID", changeCentavos: 5_000 })));
    render(<PaymentAttentionActions row={row()} onActed={onActed} />);

    fireEvent.click(screen.getByRole("button", { name: "Take cash" }));
    fireEvent.change(screen.getByLabelText("Cash received"), { target: { value: "500" } });
    fireEvent.click(screen.getByRole("button", { name: "Confirm ₱450.00" }));

    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("Change ₱50.00"));
    expect(String(fetchMock.mock.calls[0]![0])).toBe(`/api/payments/${PAYMENT_ID}/attention-action`);
    expect(bodyOf()).toEqual({ clientRequestId: REQUEST_KEY, action: "COLLECT_CASH", tenderedCentavos: 50_000 });
    expect(onActed).toHaveBeenCalledTimes(1);
  });

  it("will not confirm a tender that does not cover the bill", () => {
    render(<PaymentAttentionActions row={row()} onActed={onActed} />);
    fireEvent.click(screen.getByRole("button", { name: "Take cash" }));

    fireEvent.change(screen.getByLabelText("Cash received"), { target: { value: "100" } });

    expect(screen.getByRole("button", { name: "Confirm ₱450.00" })).toBeDisabled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("cancels the unpaid order with a reason the contract names", async () => {
    fetchMock.mockImplementation(() => json(outcome("CANCEL_UNPAID_ORDER")));
    render(<PaymentAttentionActions row={row()} onActed={onActed} />);

    fireEvent.click(screen.getByRole("button", { name: "Cancel unpaid order" }));

    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("The unpaid order is cancelled."));
    expect(bodyOf()).toEqual({ clientRequestId: REQUEST_KEY, action: "CANCEL_UNPAID_ORDER", reasonCode: "CUSTOMER_CANCELLED" });
  });

  it("parks the lines as a held cart and points at the screen that picks it up", async () => {
    fetchMock.mockImplementation(() => json(outcome("RECREATE_ORDER", { heldCartId: ORDER_ID })));
    render(<PaymentAttentionActions row={row()} onActed={onActed} />);

    fireEvent.click(screen.getByRole("button", { name: "Recreate order" }));

    expect(await screen.findByRole("link", { name: "Open Held orders" })).toHaveAttribute("href", "/order-entry?held=1");
  });

  it("disables an act the server did not offer and says why in full", () => {
    render(<PaymentAttentionActions row={row({ availableActions: ["CANCEL_UNPAID_ORDER"] })} onActed={onActed} />);

    expect(screen.getByRole("button", { name: "Take cash" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Recreate order" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Cancel unpaid order" })).toBeEnabled();
    // Not only a tooltip: a touch screen never shows one.
    expect(document.body.textContent).toContain("This bill can no longer take cash at the counter.");
  });

  it("explains a share of a tab in the words that apply to a tab", () => {
    render(<PaymentAttentionActions row={row({ subjectKind: "TAB_SHARE", availableActions: [] })} onActed={onActed} />);

    expect(document.body.textContent).toContain("voided from the tab");
    expect(document.body.textContent).toContain("re-keyed as a round on its tab");
  });

  it("shows the API's own refusal rather than what the row last said", async () => {
    fetchMock.mockImplementation(() => problem("payment-already-settled"));
    render(<PaymentAttentionActions row={row()} onActed={onActed} />);

    fireEvent.click(screen.getByRole("button", { name: "Cancel unpaid order" }));

    await waitFor(() => expect(screen.getByRole("status")).not.toHaveTextContent(""));
    expect(screen.getByRole("status").textContent).not.toContain("urn:quickdish:problem");
    expect(onActed).not.toHaveBeenCalled();
  });
});
