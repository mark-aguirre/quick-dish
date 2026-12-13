import { DEFAULT_ORDERING_PAUSED_MESSAGE } from "../../lib/ordering-paused";
import { statutoryClaimLabel } from "../order/order-model";
import type { StatutoryClaimType } from "../order/order-model";
import type { CheckoutFailure } from "./checkout-client";

interface MessageOptions {
  retryAfterSeconds?: number;
  /** `resume` is the order page, where the order already exists. */
  context?: "checkout" | "resume";
  /** The claim this checkout carries, which is what names the benefit of a refused discount choice. */
  claimType?: StatutoryClaimType | null;
  /** The restaurant's own message while ordering is paused, already bounded and cleaned by the client. */
  pausedMessage?: string;
}

/** What the diner reads when payment cannot start: what happened, that the order is safe, and what to do. Never internal text. */
export function checkoutFailureMessage(failure: CheckoutFailure, { retryAfterSeconds, context = "checkout", claimType = null, pausedMessage }: MessageOptions = {}): string {
  switch (failure) {
    case "invalid":
      return "We couldn’t place this order. Check your order, then try again.";
    case "not-found":
      return "This table link isn’t working. Scan the QR code on your table again, or ask your server for help.";
    case "conflict":
      return context === "resume"
        ? "This order isn’t waiting for payment any more. We’re checking its status."
        : "Something in your order has changed, or it can no longer be paid. Go back to the menu to review it.";
    // Nothing was created and the same request will be refused again, so this says what to change instead
    // of telling the diner their order is saved and to try again in a moment.
    case "discount-choice-refused":
      return `Today’s deal costs more than your ${claimType === null ? "Senior / PWD" : statutoryClaimLabel(claimType)} discount, so it can’t be used on this order. Edit your discount details and choose your discount, or let us pick the better one. Your order hasn’t been placed.`;
    // The restaurant stopped taking new orders, so trying again will be refused the same way. The cart is
    // kept: ordering works again the moment staff resume it.
    case "ordering-paused":
      return pausedMessage ?? DEFAULT_ORDERING_PAUSED_MESSAGE;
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
