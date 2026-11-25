import { StrictMode } from "react";
import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { PaymentRedirect } from "./PaymentRedirect";
import { CHECKOUT_URL } from "./checkout.fixture";

const PRODUCTION = { fakeCheckoutBase: null };

describe("PaymentRedirect", () => {
  it("navigates once to an approved URL, even in StrictMode, and keeps a plain link as a fallback", () => {
    const navigate = vi.fn();
    render(
      <StrictMode>
        <PaymentRedirect checkoutUrl={CHECKOUT_URL} policy={PRODUCTION} navigate={navigate} />
      </StrictMode>,
    );
    expect(navigate).toHaveBeenCalledOnce();
    expect(navigate).toHaveBeenCalledWith(CHECKOUT_URL);
    expect(screen.getByRole("status")).toHaveTextContent(/taking you to paymongo/i);
    const link = screen.getByRole("link", { name: /continue to payment/i });
    expect(link).toHaveAttribute("href", CHECKOUT_URL);
    expect(link).toHaveAttribute("rel", expect.stringContaining("noreferrer"));
  });

  it.each(["https://evil.example/pay", "http://checkout.paymongo.com/cs_1", "javascript:alert(1)", "https://checkout.paymongo.com.evil.example/cs_1"])("never navigates to or links %s", (checkoutUrl) => {
    const navigate = vi.fn();
    render(<PaymentRedirect checkoutUrl={checkoutUrl} policy={PRODUCTION} navigate={navigate} />);
    expect(navigate).not.toHaveBeenCalled();
    expect(screen.queryByRole("link")).toBeNull();
    expect(screen.getByRole("alert")).toHaveTextContent(/couldn.t open the payment page/i);
  });

  it("accepts the configured local fake checkout only when the policy carries it", () => {
    const url = "http://localhost:3000/fake-checkout/cs_1";
    const refused = vi.fn();
    const { unmount } = render(<PaymentRedirect checkoutUrl={url} policy={PRODUCTION} navigate={refused} />);
    expect(refused).not.toHaveBeenCalled();
    unmount();
    const allowed = vi.fn();
    render(<PaymentRedirect checkoutUrl={url} policy={{ fakeCheckoutBase: "http://localhost:3000/fake-checkout" }} navigate={allowed} />);
    expect(allowed).toHaveBeenCalledWith(url);
  });
});