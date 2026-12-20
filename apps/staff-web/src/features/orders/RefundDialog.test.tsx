import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { RefundDialog } from "./RefundDialog";
import { ADOBO_ID, DRINK_ID, ORDER_ID, detail, json, problem, refund } from "./refund-fixtures";

const fetchMock = vi.fn<typeof fetch>();
const onClose = vi.fn();
const onSettled = vi.fn();

beforeEach(() => {
  fetchMock.mockReset();
  onClose.mockReset();
  onSettled.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa") });
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

function openRefund(overrides = {}, props = {}) {
  return render(
    <RefundDialog detail={detail(overrides)} intent="refund" onClose={onClose} onSettled={onSettled} {...props} />,
  );
}

function bodyOf(call = -1) {
  return JSON.parse(String(fetchMock.mock.calls.at(call)?.[1]?.body)) as Record<string, unknown>;
}

describe("RefundDialog", () => {
  it("requires a reason before it will send anything", async () => {
    openRefund();
    const confirm = screen.getByRole("button", { name: "Refund ₱450.00" });

    expect(confirm).toBeDisabled();

    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });

    expect(confirm).toBeEnabled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("requires a note when the reason is Other, and relabels the field to say so", () => {
    openRefund();
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "OTHER" } });

    expect(screen.getByLabelText("Add a note (required)")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Refund ₱450.00" })).toBeDisabled();

    fireEvent.change(screen.getByLabelText("Add a note (required)"), { target: { value: "   " } });
    expect(screen.getByRole("button", { name: "Refund ₱450.00" })).toBeDisabled();

    fireEvent.change(screen.getByLabelText("Add a note (required)"), { target: { value: "The diner changed their mind" } });
    expect(screen.getByRole("button", { name: "Refund ₱450.00" })).toBeEnabled();
  });

  it("bounds a stated amount by the provider minimum and what is left to refund", () => {
    openRefund();
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "PRICE_DISPUTE" } });
    fireEvent.click(screen.getByRole("radio", { name: "Refund an amount" }));
    // The label carries its own hint, so the accessible name is the whole of it.
    const amount = screen.getByLabelText(/Amount to refund/);

    fireEvent.change(amount, { target: { value: "0.60" } });
    expect(screen.getByText("Enter an amount between ₱1.00 and ₱450.00.")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Refund ₱0.60" })).toBeDisabled();

    fireEvent.change(amount, { target: { value: "460" } });
    expect(screen.getByRole("button", { name: "Refund ₱460.00" })).toBeDisabled();

    fireEvent.change(amount, { target: { value: "1" } });
    expect(screen.getByRole("button", { name: "Refund ₱1.00" })).toBeEnabled();

    fireEvent.change(amount, { target: { value: "450" } });
    expect(screen.getByRole("button", { name: "Refund ₱450.00" })).toBeEnabled();
    expect(screen.getByText("You can refund up to ₱450.00.")).toBeInTheDocument();
  });

  it("bounds each line stepper by the units that are still refundable", () => {
    openRefund();
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
    fireEvent.click(screen.getByRole("radio", { name: "Refund items" }));

    const less = screen.getByRole("button", { name: "One less Chicken adobo" });
    const more = screen.getByRole("button", { name: "One more Chicken adobo" });
    expect(less).toBeDisabled();
    expect(screen.getByRole("button", { name: "Refund ₱0.00" })).toBeDisabled();

    fireEvent.click(more);
    expect(screen.getByLabelText("Chicken adobo units to refund")).toHaveTextContent("1");
    expect(screen.getByRole("button", { name: "Refund ₱200.00" })).toBeEnabled();

    fireEvent.click(more);
    expect(screen.getByLabelText("Chicken adobo units to refund")).toHaveTextContent("2");
    expect(more).toBeDisabled();

    fireEvent.click(less);
    expect(screen.getByLabelText("Chicken adobo units to refund")).toHaveTextContent("1");
    expect(more).toBeEnabled();
  });

  it("sends one clientRequestId for the dialog's whole lifetime, so a double tap is a replay", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(json(refund(), 201)));
    openRefund();
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });

    const confirm = screen.getByRole("button", { name: "Refund ₱450.00" });
    fireEvent.click(confirm);
    fireEvent.click(confirm);

    await screen.findByRole("status");
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(bodyOf()).toMatchObject({
      clientRequestId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      expectedVersion: 3,
      reasonCode: "ITEM_UNAVAILABLE",
      mode: "FULL",
    });
    expect(String(fetchMock.mock.calls[0]?.[0])).toBe(`/api/orders/${ORDER_ID}/refunds`);
  });

  it("disables confirm while the request is in flight and says so", async () => {
    let release: (value: Response) => void = () => {};
    fetchMock.mockImplementation(() => new Promise<Response>((resolve) => { release = resolve; }));
    openRefund();
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
    fireEvent.click(screen.getByRole("button", { name: "Refund ₱450.00" }));

    const sending = await screen.findByRole("button", { name: "Sending…" });
    expect(sending).toBeDisabled();
    expect(sending).toHaveAttribute("aria-busy", "true");
    expect(screen.getByLabelText("Reason")).toBeDisabled();

    release(json(refund(), 201));
    await screen.findByRole("status");
  });

  it("sends the named lines and their units in line mode", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(json(refund({ mode: "LINES", amountCentavos: 25000 }), 201)));
    openRefund();
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
    fireEvent.click(screen.getByRole("radio", { name: "Refund items" }));
    fireEvent.click(screen.getByRole("button", { name: "One more Chicken adobo" }));
    fireEvent.click(screen.getByRole("button", { name: "One more Soft drink" }));
    fireEvent.click(screen.getByRole("button", { name: "Refund ₱250.00" }));

    await screen.findByRole("status");
    expect(bodyOf()).toMatchObject({
      mode: "LINES",
      lines: [{ orderItemId: ADOBO_ID, quantity: 1 }, { orderItemId: DRINK_ID, quantity: 1 }],
    });
  });

  it("offers only the mode this order has already established, with the reason beside it", () => {
    openRefund({ refunds: [refund({ mode: "LINES", amountCentavos: 20000 })] });

    expect(screen.getByRole("radio", { name: "Refund items" })).toBeEnabled();
    expect(screen.getByRole("radio", { name: "Refund in full" })).toBeEnabled();
    expect(screen.getByRole("radio", { name: /Refund an amount/ })).toBeDisabled();
    expect(screen.getByText("This order already has item refunds, so amounts aren't available.")).toBeInTheDocument();
  });

  it("ignores a failed attempt when it works out the established mode", () => {
    openRefund({ refunds: [refund({ mode: "LINES", status: "FAILED", failureCode: "BALANCE_INSUFFICIENT" })] });

    expect(screen.getByRole("radio", { name: "Refund an amount" })).toBeEnabled();
    expect(screen.getByRole("radio", { name: "Refund items" })).toBeEnabled();
  });

  describe("the three success codes", () => {
    it("shows the settled amount on 201", async () => {
      fetchMock.mockImplementation(() => Promise.resolve(json(refund({ amountCentavos: 14286 }), 201)));
      openRefund();
      fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
      fireEvent.click(screen.getByRole("button", { name: "Refund ₱450.00" }));

      expect(await screen.findByRole("status")).toHaveTextContent("Refund sent.");
      expect(screen.getByText("₱142.86")).toBeInTheDocument();
      expect(onSettled).toHaveBeenCalledTimes(1);
    });

    it("shows the confirming sentence on 202 with the refund still pending", async () => {
      fetchMock.mockImplementation(() => Promise.resolve(json(refund({ status: "REQUESTED", settledAt: null, providerRefundId: null }), 202)));
      openRefund();
      fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
      fireEvent.click(screen.getByRole("button", { name: "Refund ₱450.00" }));

      expect(await screen.findByRole("status")).toHaveTextContent("We're confirming this refund with PayMongo.");
      expect(onSettled).toHaveBeenCalledTimes(1);
    });

    it("says the refund already existed on 200 without creating another", async () => {
      fetchMock.mockImplementation(() => Promise.resolve(json(refund(), 200)));
      openRefund();
      fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
      fireEvent.click(screen.getByRole("button", { name: "Refund ₱450.00" }));

      expect(await screen.findByRole("status")).toHaveTextContent("This refund was already sent.");
      expect(fetchMock).toHaveBeenCalledTimes(1);
    });
  });

  describe("each problem code maps to its own sentence", () => {
    const cases: readonly (readonly [string, string])[] = [
      ["order-changed", "The order changed. Refresh and try again."],
      ["order-not-cancellable", "This order can't be cancelled any more."],
      ["order-not-paid", "This order has no confirmed payment. Cancel it instead."],
      ["refund-window-closed", "This payment is too old to refund."],
      ["refund-not-supported-for-method", "This payment method can't be refunded."],
      ["partial-refund-not-supported-for-method", "This payment method allows full refunds only."],
      ["refund-exceeds-refundable", "You can only refund up to ₱450.00."],
      ["refund-in-progress", "A refund for this order is still being processed. Wait for it to finish."],
      ["refund-below-provider-minimum", "A refund has to be at least ₱1.00. Refund more items or cancel the order."],
      ["refund-provider-rejected", "PayMongo refused this refund. Nothing was sent back to the diner."],
      ["refund-order-too-large", "This order is too large to refund here. Ask your administrator to contact support."],
      ["refund-calculation-unavailable", "We can't work out this order's refund. Ask your administrator to contact support."],
      ["request-key-reused", "That request was already used. Refresh and try again."],
      ["refund-rate-limited", "That's too many refunds for now. Try again later."],
      ["refund-unavailable", "Something went wrong. Refresh and try again."],
    ];

    it.each(cases)("renders its own sentence for %s", async (code, sentence) => {
      fetchMock.mockImplementation(() => Promise.resolve(problem(code)));
      openRefund();
      fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
      fireEvent.click(screen.getByRole("button", { name: "Refund ₱450.00" }));

      expect(await screen.findByRole("alert")).toHaveTextContent(sentence);
      expect(onSettled).not.toHaveBeenCalled();
      // No backend prose ever reaches the screen.
      expect(document.body.textContent).not.toContain("urn:quickdish:problem");
    });
  });

  describe("when the API answers that a manager has to approve", () => {
    // The 43-character shape the contract gives a grant token; a shorter one is refused before it is spent.
    const GRANT_TOKEN = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFG";

    function grant(permission: string) {
      return json({
        grantId: "88888888-9999-4aaa-8bbb-cccccccccccc",
        permission,
        grantedByDisplayName: "Cris Lim",
        expiresAt: "2026-03-23T12:35:00Z",
        token: GRANT_TOKEN,
      });
    }

    async function approve(overrides: Record<string, unknown>) {
      openRefund(overrides);
      fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
      fireEvent.click(screen.getByRole("button", { name: "Refund ₱450.00" }));

      await waitFor(() => expect(screen.getByRole("heading", { name: "Ask a manager to approve" })).toBeInTheDocument());
      fireEvent.change(screen.getByLabelText("Manager email"), { target: { value: "lead@casa-verde.test" } });
      fireEvent.change(screen.getByLabelText("Manager password"), { target: { value: "a-manager-password" } });
      fireEvent.click(screen.getByRole("button", { name: "Approve" }));
    }

    it("asks for the refund of a provider sale and spends the grant on the one request", async () => {
      fetchMock
        .mockReturnValueOnce(Promise.resolve(problem("override-required", 403)))
        .mockReturnValueOnce(Promise.resolve(grant("ORDER_REFUND")))
        .mockReturnValueOnce(Promise.resolve(json(refund(), 201)));

      await approve({});

      await screen.findByRole("status");
      expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body))).toMatchObject({ permission: "ORDER_REFUND" });
      expect(bodyOf()).toMatchObject({ managerOverrideToken: GRANT_TOKEN });
      // The first attempt carried no token: only the server can say this act needs a manager.
      expect(bodyOf(0)).not.toHaveProperty("managerOverrideToken");
    });

    it("asks for the cash void of a counter sale, which is the act the server requires of it", async () => {
      fetchMock
        .mockReturnValueOnce(Promise.resolve(problem("override-required", 403)))
        .mockReturnValueOnce(Promise.resolve(grant("PAYMENT_CASH_VOID")))
        .mockReturnValueOnce(Promise.resolve(json(refund({ providerRefundId: null }), 201)));

      await approve({ paymentMethod: "CASH" });

      await screen.findByRole("status");
      expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body)))
        .toMatchObject({ permission: "PAYMENT_CASH_VOID" });
      expect(bodyOf()).toMatchObject({ managerOverrideToken: GRANT_TOKEN });
    });

    it("tells the manager that a counter sale's approval is about the drawer", async () => {
      fetchMock.mockReturnValueOnce(Promise.resolve(problem("override-required", 403)));
      openRefund({ paymentMethod: "CASH" });
      fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
      fireEvent.click(screen.getByRole("button", { name: "Refund ₱450.00" }));

      expect(await screen.findByText("Approves voiding one cash payment. The manager signs in here; you stay signed in."))
        .toBeInTheDocument();
    });
  });

  it("shows the claim link and copies it, without ever putting it in a log", async () => {
    const claimLink = "https://transfer.paymongo.test/claim/abc";
    const writeText = vi.fn(() => Promise.resolve());
    vi.stubGlobal("navigator", { ...globalThis.navigator, clipboard: { writeText } });
    fetchMock.mockImplementation(() => Promise.resolve(json(refund({ status: "PENDING", claimLink, amountCentavos: 14286 }), 202)));
    openRefund();
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "ITEM_UNAVAILABLE" } });
    fireEvent.click(screen.getByRole("button", { name: "Refund ₱450.00" }));

    const link = await screen.findByRole("link", { name: "Open the claim link" });
    expect(link).toHaveAttribute("href", claimLink);
    expect(link).toHaveAttribute("rel", expect.stringContaining("noreferrer"));
    expect(screen.getByText("Send this link to the diner so they can claim ₱142.86. It works for 3 days.")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Copy link" }));
    await waitFor(() => expect(writeText).toHaveBeenCalledWith(claimLink));
    expect(await screen.findByRole("button", { name: "Link copied" })).toBeInTheDocument();
  });

  describe("as the cancel dialog", () => {
    function openCancel(overrides = {}) {
      return render(
        <RefundDialog detail={detail(overrides)} intent="cancel" onClose={onClose} onSettled={onSettled} />,
      );
    }

    it("offers no mode chooser and names the amount it will send back", () => {
      openCancel();

      expect(screen.queryByRole("radio")).not.toBeInTheDocument();
      expect(screen.getByRole("heading", { name: "Cancel this order" })).toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Cancel order and refund ₱450.00" })).toBeInTheDocument();
    });

    it("says only that the order will be cancelled when there is nothing to refund", () => {
      openCancel({ refundableCentavos: 0, status: "AWAITING_PAYMENT" });

      expect(screen.getByRole("button", { name: "Cancel order" })).toBeInTheDocument();
    });

    it("keeps one clientRequestId for its lifetime so a double tap replays the cancel", async () => {
      fetchMock.mockImplementation(() => Promise.resolve(json(detail({ status: "CANCELLED", refundableCentavos: 0, refunds: [refund()] }), 200)));
      openCancel();
      fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "KITCHEN_ERROR" } });
      const confirm = screen.getByRole("button", { name: "Cancel order and refund ₱450.00" });
      fireEvent.click(confirm);
      fireEvent.click(confirm);

      expect(await screen.findByRole("status")).toHaveTextContent("Order cancelled.");
      expect(fetchMock).toHaveBeenCalledTimes(1);
      expect(String(fetchMock.mock.calls[0]?.[0])).toBe(`/api/orders/${ORDER_ID}/cancel`);
      expect(bodyOf()).toMatchObject({ clientRequestId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", reasonCode: "KITCHEN_ERROR" });
      expect(bodyOf().mode).toBeUndefined();
    });

    it("says the refund is being confirmed when the cancel answers 202 with one in flight", async () => {
      fetchMock.mockImplementation(() => Promise.resolve(json(
        detail({ status: "CANCELLED", refundableCentavos: 45000, refunds: [refund({ status: "REQUESTED", settledAt: null })] }), 202)));
      openCancel();
      fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "KITCHEN_ERROR" } });
      fireEvent.click(screen.getByRole("button", { name: "Cancel order and refund ₱450.00" }));

      expect(await screen.findByRole("status")).toHaveTextContent("Order cancelled. We're confirming this refund with PayMongo.");
    });

    it("says what is still owed when the cancel answers 202 with no refund at all", async () => {
      fetchMock.mockImplementation(() => Promise.resolve(json(
        detail({ status: "CANCELLED", refundableCentavos: 45000, refunds: [] }), 202)));
      openCancel();
      fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "KITCHEN_ERROR" } });
      fireEvent.click(screen.getByRole("button", { name: "Cancel order and refund ₱450.00" }));

      expect(await screen.findByRole("status")).toHaveTextContent("₱450.00 hasn't been refunded yet");
    });
  });
});
