"use client";

import { useEffect, useRef } from "react";
import { isApprovedCheckoutUrl } from "../../lib/checkout-policy";
import type { CheckoutPolicy } from "../../lib/checkout-policy";
import { checkoutFailureMessage } from "./checkout-messages";

interface PaymentRedirectProps {
  checkoutUrl: string;
  policy: CheckoutPolicy;
  /** Opens the hosted checkout. Defaults to a full-page navigation; tests pass their own. */
  navigate?: (url: string) => void;
}

function navigateTo(url: string) {
  window.location.assign(url);
}

/**
 * Sends the diner to the hosted checkout, and only after the URL passes the approved-destination check.
 * The page keeps a plain link as well, in case the browser blocks the automatic navigation.
 */
export function PaymentRedirect({ checkoutUrl, policy, navigate = navigateTo }: PaymentRedirectProps) {
  const approved = isApprovedCheckoutUrl(checkoutUrl, policy);
  const sent = useRef(false);

  useEffect(() => {
    if (!approved || sent.current) return;
    sent.current = true;
    navigate(checkoutUrl);
  }, [approved, checkoutUrl, navigate]);

  if (!approved) {
    return (
      <p className="cm-notice-card cm-notice-card--danger" role="alert">
        {checkoutFailureMessage("unsafe-url")}
      </p>
    );
  }
  return (
    <div className="cm-notice-card" role="status">
      <p>Taking you to PayMongo to pay…</p>
      <a className="cm-link" href={checkoutUrl} rel="noreferrer noopener">
        Continue to payment
      </a>
    </div>
  );
}
