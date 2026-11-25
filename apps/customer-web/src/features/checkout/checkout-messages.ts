import type { CheckoutFailure } from "./checkout-client";

interface MessageOptions {
  retryAfterSeconds?: number;
  /** `resume` is the order page, where the order already exists. */
  context?: "checkout" | "resume";
}

/** What the diner reads when payment cannot start: what happened, that the order is safe, and what to do. Never internal text. */
export function checkoutFailureMessage(failure: CheckoutFailure, { retryAfterSeconds, context = "checkout" }: MessageOptions = {}): string {
  switch (failure) {
    case "invalid":
      return "We couldn’t place this order. Check your order, then try again.";
    case "not-found":
      return "This table link isn’t working. Scan the QR code on your table again, or ask your server for help.";
    case "conflict":
      return context === "resume"
        ? "This order isn’t waiting for payment any more. We’re checking its status."
        : "Something in your order has changed, or it can no longer be paid. Go back to the menu to review it.";
    case "payment-unavailable":
      return "We can’t start payment right now. Your order is saved. Try again in a moment, or ask your server for help.";
    case "rate-limited":
      return "Too many attempts. Wait a moment, then try again.";
    case "busy":
      return `Payment is busy. Your order is saved. Try again ${retryAfterSeconds === undefined ? "in a few seconds" : `in ${retryAfterSeconds} ${retryAfterSeconds === 1 ? "second" : "seconds"}`}.`;
    case "network":
      return "We can’t reach QuickDish. Check your connection and try again. Your order is saved.";
    case "unsafe-url":
      return "We couldn’t open the payment page. Try again, or ask your server for help. Your order is saved.";
    case "unavailable":
      return "We couldn’t start payment. Your order is saved. Try again in a moment.";
  }
}
