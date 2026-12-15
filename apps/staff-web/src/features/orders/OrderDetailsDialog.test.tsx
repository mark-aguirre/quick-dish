import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OrderDetailsDialog } from "./OrderDetailsDialog";
import { detail, refund } from "./refund-fixtures";

const fetchMock = vi.fn<typeof fetch>();
const onClose = vi.fn();

beforeEach(() => {
  fetchMock.mockReset();
  onClose.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa") });
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

function open(overrides = {}) {
  return render(<OrderDetailsDialog detail={detail(overrides)} onClose={onClose} />);
}

describe("OrderDetailsDialog", () => {
  describe("the refund history", () => {
    it("lists each refund with its amount, status, mode, reason and who asked for it", () => {
      open({
        refunds: [
          refund({ mode: "LINES", amountCentavos: 14286, reasonCode: "ITEM_UNAVAILABLE", note: "Sisig ran out." }),
          refund({ id: "99999999-9999-4999-8999-999999999999", mode: "AMOUNT", status: "PENDING", amountCentavos: 5000, reasonCode: "PRICE_DISPUTE", settledAt: null }),
        ],
      });

      const refunds = screen.getByRole("region", { name: "Refunds" });
      expect(refunds).toHaveTextContent("₱142.86");
      expect(refunds).toHaveTextContent("Sent");
      expect(refunds).toHaveTextContent("Refund items · An item wasn't available");
      expect(refunds).toHaveTextContent("Ana Reyes");
      expect(refunds).toHaveTextContent("Note: Sisig ran out.");
      expect(refunds).toHaveTextContent("₱50.00");
      expect(refunds).toHaveTextContent("On its way");
      expect(refunds).toHaveTextContent("Refund an amount · Price dispute");
    });

    it("shows no refunds section at all on an order that has none", () => {
      open();

      expect(screen.queryByRole("region", { name: "Refunds" })).not.toBeInTheDocument();
    });

    it("shows the failed-refund notice with the provider's own sentence where there is one", () => {
      open({ refunds: [refund({ status: "FAILED", failureCode: "BALANCE_INSUFFICIENT", settledAt: null, providerRefundId: null })] });

      const alert = screen.getByRole("alert");
      expect(alert).toHaveTextContent("This refund failed. The order stays cancelled and the diner hasn't been paid back.");
      expect(alert).toHaveTextContent("Your PayMongo balance is too low to send this refund.");
      expect(screen.getByRole("button", { name: "Try again" })).toBeInTheDocument();
    });

    it("shows the failed-refund notice alone for a code it does not recognise", () => {
      open({ refunds: [refund({ status: "FAILED", failureCode: "SOME_NEW_CODE" })] });

      const alert = screen.getByRole("alert");
      expect(alert).toHaveTextContent("This refund failed.");
      expect(alert.textContent).not.toContain("SOME_NEW_CODE");
    });

    it("offers no retry when the payment cannot be refunded here at all", () => {
      open({ refunds: [refund({ status: "FAILED" })], refundsUnavailable: "EXTERNAL_REFUND" });

      expect(screen.queryByRole("button", { name: "Try again" })).not.toBeInTheDocument();
    });
  });

  describe("the owed-money notice (D47)", () => {
    it("shows the amount and keeps Refund… enabled with FULL preselected", () => {
      open({ status: "CANCELLED", cancelledAt: "2026-03-23T12:00:00Z", refundableCentavos: 45000, refunds: [] });

      expect(screen.getByRole("alert")).toHaveTextContent(
        "This order is cancelled, but ₱450.00 hasn't been refunded yet. Refund it once the earlier refund finishes.");
      const action = screen.getByRole("button", { name: "Refund…" });
      expect(action).toBeEnabled();

      fireEvent.click(action);
      expect(screen.getByRole("heading", { name: "Refund this order" })).toBeInTheDocument();
      expect(screen.getByRole("radio", { name: "Refund in full" })).toBeChecked();
    });

    it("tells the restaurant to settle a sub-peso remainder with the diner instead", () => {
      open({ status: "CANCELLED", refundableCentavos: 60, refunds: [] });

      expect(screen.getByRole("alert")).toHaveTextContent(
        "₱0.60 is left over, which is below PayMongo's ₱1.00 minimum, so settle it with the diner directly.");
    });

    it("shows neither notice on a cancelled order that owes nothing", () => {
      open({ status: "CANCELLED", refundableCentavos: 0, refunds: [refund()] });

      expect(screen.queryByRole("alert")).not.toBeInTheDocument();
      expect(screen.queryByText(/hasn't been refunded yet/)).not.toBeInTheDocument();
      expect(screen.queryByText(/settle it with the diner/)).not.toBeInTheDocument();
    });

    it("shows no owed notice while a refund is still in flight", () => {
      open({ status: "CANCELLED", refundableCentavos: 45000, refunds: [refund({ status: "REQUESTED", settledAt: null })] });

      expect(screen.queryByText(/hasn't been refunded yet/)).not.toBeInTheDocument();
    });
  });

  describe("the actions", () => {
    it("offers Cancel order and Refund… on a live paid order", () => {
      open();

      expect(screen.getByRole("button", { name: "Cancel order" })).toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Refund…" })).toBeEnabled();
    });

    it("hides Cancel order on a CANCELLED order in both of the owed states", () => {
      open({ status: "CANCELLED", refundableCentavos: 45000, refunds: [] });
      expect(screen.queryByRole("button", { name: "Cancel order" })).not.toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Refund…" })).toBeInTheDocument();

      cleanup();
      open({ status: "CANCELLED", refundableCentavos: 0, refunds: [refund()] });
      expect(screen.queryByRole("button", { name: "Cancel order" })).not.toBeInTheDocument();
      expect(screen.queryByRole("button", { name: "Refund…" })).not.toBeInTheDocument();
    });

    it("hides Cancel order on a completed order while still offering a refund", () => {
      open({ status: "COMPLETED" });

      expect(screen.queryByRole("button", { name: "Cancel order" })).not.toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Refund…" })).toBeEnabled();
    });

    it("hides every money action from a payload that carries no refundable amount", () => {
      const kitchen = detail();
      delete (kitchen as Record<string, unknown>).refundableCentavos;

      render(<OrderDetailsDialog detail={kitchen} onClose={onClose} />);

      expect(screen.queryByRole("button", { name: "Refund…" })).not.toBeInTheDocument();
      expect(screen.queryByRole("region", { name: "Refunds" })).not.toBeInTheDocument();
      // The one action left is the fulfilment one, which a cook's payload still allows.
      expect(screen.getByRole("button", { name: "Cancel order" })).toBeInTheDocument();
    });

    it.each([
      ["EXTERNAL_REFUND", "This payment was refunded in PayMongo, so QuickDish can't tell what is left. Check your dashboard."],
      ["NO_PROVIDER_PAYMENT_ID", "PayMongo didn't send a payment reference for this order, so it can't be refunded here. Contact PayMongo support."],
    ])("disables Refund… with its own sentence for %s while Cancel order stays enabled", (reason, sentence) => {
      open({ refundsUnavailable: reason as "EXTERNAL_REFUND" });

      expect(screen.getByRole("button", { name: "Refund…" })).toBeDisabled();
      expect(screen.getByRole("button", { name: "Cancel order" })).toBeEnabled();
      expect(screen.getAllByText(sentence).length).toBeGreaterThan(0);
    });

    it("offers the receipt on a paid order and opens it", () => {
      open();

      fireEvent.click(screen.getByTestId("staff-receipt-open"));

      expect(screen.getByRole("heading", { name: "Receipt" })).toBeInTheDocument();
    });

    it("offers no receipt while the payment is not confirmed", () => {
      open({ status: "AWAITING_PAYMENT" });

      expect(screen.queryByTestId("staff-receipt-open")).not.toBeInTheDocument();
    });

    it("keeps one clientRequestId for the cancel dialog's lifetime", () => {
      open();

      fireEvent.click(screen.getByRole("button", { name: "Cancel order" }));

      expect(screen.getByRole("heading", { name: "Cancel this order" })).toBeInTheDocument();
      expect(crypto.randomUUID).toHaveBeenCalledTimes(1);
    });
  });

  describe("the cancelled units", () => {
    it("names the units a refund took off the ticket", () => {
      open({ items: detail().items.map((item, index) => index === 0 ? { ...item, cancelledQuantity: 1, refundableQuantity: 1 } : item) });

      expect(screen.getByText("1 cancelled")).toBeInTheDocument();
    });

    it("says the refund failed where the units left the ticket but the money did not move", () => {
      // cancelledQuantity counts what the cook must not make; refundableQuantity counts what is still owed.
      open({ items: detail().items.map((item, index) => index === 0 ? { ...item, cancelledQuantity: 1, refundableQuantity: 2 } : item) });

      expect(screen.getByText("1 cancelled, refund failed")).toBeInTheDocument();
    });

    it("shows the cancelled entry in the order activity", () => {
      open({ status: "CANCELLED", refundableCentavos: 0, timeline: [{ status: "NEW", at: "2026-03-23T11:30:00Z" }, { status: "CANCELLED", at: "2026-03-23T12:00:00Z" }] });

      const activity = screen.getByRole("region", { name: "Order activity" });
      expect(activity).toHaveTextContent("Payment confirmed");
      expect(activity).toHaveTextContent("Order cancelled");
    });
  });

  it("never shows a credential, a provider payload or a checkout URL", () => {
    open({ refunds: [refund({ claimLink: "https://transfer.paymongo.test/claim/abc" })] });

    expect(document.body.textContent).not.toMatch(/sk_|checkout\.paymongo|Basic /);
  });
});
