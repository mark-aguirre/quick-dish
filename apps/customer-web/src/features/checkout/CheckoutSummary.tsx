"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import type { components } from "@quickdish/api-client";
import { Button, Money } from "@quickdish/ui";
import { BackArrowIcon, ForwardArrowIcon, InformationIcon, LockIcon } from "../../components/icons";
import type { CheckoutPolicy } from "../../lib/checkout-policy";
import { DEFAULT_ORDERING_PAUSED_MESSAGE } from "../../lib/ordering-paused";
import { useCart } from "../cart/CartProvider";
import { bundleItems } from "../cart/cart-reducer";
import type { CartBundle } from "../cart/cart-reducer";
import { privacyNoticePath } from "../../lib/privacy-notice";
import type { OrderingNotice, PublicPrivacyNotice } from "../menu/menu-model";
import { PromoCodeField } from "../promotions/PromoCodeField";
import { merchantDealApplies } from "../promotions/promotion-schema";
import { useCartQuote } from "../promotions/use-cart-quote";
import { CheckoutOrderSummary } from "./CheckoutOrderSummary";
import { checkoutFailureMessage } from "./checkout-messages";
import { DEFAULT_DISCOUNT_PREFERENCE, MAX_CHECKOUT_LINES, buildCheckoutRequest, checkoutFingerprint, newClientRequestId } from "./checkout-request";
import type { StatutoryClaimInput } from "./checkout-request";
import { getClientRequestId, getSessionStorage, loadPendingClaimPointer } from "./checkout-storage";
import { PaymentRedirect } from "./PaymentRedirect";
import { PaymentSummary } from "./PaymentSummary";
import { StatutoryClaimForm } from "./StatutoryClaimForm";
import { useCheckoutStart } from "./use-checkout-start";
import { useRoundSend } from "../tab/use-round-send";

type OrderingMode = components["schemas"]["OrderingMode"];

interface CheckoutSummaryProps {
  scene: string;
  menuVersion: number;
  restaurantName: string;
  tableLabel: string;
  chairLabel: string;
  /**
   * Which payment model the restaurant runs. `PAY_PER_ORDER` is this page as it has always been. `TABLE_TAB`
   * sends the order to the kitchen as a round of the table's tab and settles it later, so nothing is paid here.
   */
  orderingMode?: OrderingMode;
  /** Whether the restaurant takes new orders, and what to show the diner when it does not. */
  ordering?: OrderingNotice;
  /** The restaurant's privacy notice, as the menu payload carries it. */
  privacy: PublicPrivacyNotice;
  policy: CheckoutPolicy;
  /** Opens the hosted checkout; tests replace it. */
  navigate?: (url: string) => void;
}

const noSubscription = () => () => undefined;

const ACCEPTING_ORDERS: OrderingNotice = { acceptingOrders: true, message: DEFAULT_ORDERING_PAUSED_MESSAGE };

/** How many order lines the filled bundles add, because the per-order line limit counts them too. */
function bundleLineCount(bundles: readonly CartBundle[]): number {
  return bundles.reduce((count, bundle) => count + bundleItems(bundle).length, 0);
}

/** The diner’s final review before QuickDish creates an order or opens PayMongo. */
export function CheckoutSummary({ scene, menuVersion, restaurantName, tableLabel, chairLabel, orderingMode = "PAY_PER_ORDER", ordering = ACCEPTING_ORDERS, privacy, policy, navigate }: CheckoutSummaryProps) {
  const cart = useCart();
  const router = useRouter();
  const paused = !ordering.acceptingOrders;
  // In tab mode this page sends a round to the kitchen instead of opening a payment. A claim belongs to the
  // share its claimant pays, so the claim form is not offered here.
  const tabMode = orderingMode === "TABLE_TAB";
  const round = useRoundSend(scene);
  const [statutoryClaim, setStatutoryClaim] = useState<StatutoryClaimInput | null>(null);
  const [promoCode, setPromoCode] = useState<string | null>(null);
  const claimRequest = useRef<{ fingerprint: string; clientRequestId: string } | undefined>(undefined);
  const roundRequest = useRef<{ fingerprint: string; clientRequestId: string } | undefined>(undefined);
  const { phase, start, confirm } = useCheckoutStart({ scene, menuVersion, policy });
  // The quote is told the claim TYPE only, so it can price both lawful options before checkout. No name and
  // no ID number is sent to it, and it creates no claim.
  const quote = useCartQuote({ scene, items: cart.items, promoCode, bundles: cart.bundles, statutoryClaimIntent: statutoryClaim?.type ?? null });
  const cartFingerprint = checkoutFingerprint(cart.items, null, null, cart.bundles);
  const restoredPendingOrderId = useSyncExternalStore(noSubscription, () => {
    const storage = getSessionStorage();
    return storage ? loadPendingClaimPointer(storage, scene, menuVersion, cartFingerprint)?.orderId ?? "" : "";
  }, () => "") || undefined;
  const empty = cart.items.length === 0 && cart.bundles.length === 0;
  const tooMany = cart.items.length + bundleLineCount(cart.bundles) > MAX_CHECKOUT_LINES;
  const claimValid = statutoryClaim === null || (statutoryClaim.consent?.acknowledged === true
    && [statutoryClaim.customerName, statutoryClaim.idType, statutoryClaim.idReference]
      .every((value) => value.trim().length > 0 && !/[\u0000-\u001f\u007f]/.test(value)));
  const busy = phase.kind === "starting";
  const sendingRound = round.phase.kind === "sending";
  const restoredPending = phase.kind === "idle" ? restoredPendingOrderId : undefined;
  const leaving = phase.kind === "redirecting" || phase.kind === "confirm-total" || phase.kind === "awaiting-verification"
    || phase.kind === "order-confirmed" || restoredPending !== undefined;
  // A paused restaurant prices nothing. The notice at the top of the page already says so, so the payment
  // summary keeps its cart-total fallback instead of repeating the refusal.
  const quoteState = quote.state.kind === "failed" && quote.state.reason === "ordering-paused" ? { kind: "idle" as const } : quote.state;
  const quotedDueCentavos = quote.state.kind === "ready" ? quote.state.quote.postPromotionSubtotalCentavos : cart.totalCentavos;
  const codeOutcome = quote.state.kind === "ready" ? quote.state.quote.promoCode.outcome : "NOT_ENTERED";
  const statutoryComparison = quote.state.kind === "ready" ? quote.state.quote.statutoryComparison : null;
  // Whether today's deals priced this cart at all. The comparison is built from the claim intent alone, so a
  // cart no campaign applies to still carries a merchant candidate, and there is no deal to choose.
  const dealApplies = quote.state.kind === "ready" && merchantDealApplies(quote.state.quote);
  // A choice stays recorded while the cart does not, so one made when the deal was cheaper can stop being
  // lawful on this page: removing an applied promo code is enough. The server refuses that preference, so the
  // request carries BEST instead of failing, and the payment summary says why the choice changed. With no
  // comparison in hand — a degraded or still-loading quote — nothing supports the choice and no control is
  // shown to clear it, so it is clamped too and the server picks the better option.
  const preferenceClamped = statutoryClaim?.preference === "MERCHANT"
    && (statutoryComparison === null || !statutoryComparison.merchantSelectable);
  const claimToSend = preferenceClamped && statutoryClaim
    ? { ...statutoryClaim, preference: DEFAULT_DISCOUNT_PREFERENCE }
    : statutoryClaim;
  const authoritativeCalculation = phase.kind === "confirm-total" || phase.kind === "awaiting-verification" || phase.kind === "order-confirmed"
    ? phase.started.calculation
    : undefined;
  const amountDueCentavos = authoritativeCalculation?.payableCentavos ?? quotedDueCentavos;

  // The kitchen has the round, so the cart has done its job and the table watches the bill on its tab.
  useEffect(() => {
    if (round.phase.kind !== "sent") return;
    cart.clear();
    router.replace(`/t/${scene}/tab/${round.phase.tabId}`);
  // Clearing runs once per placed round; `cart` changes on every cart edit and must not re-run it.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [round.phase, router, scene]);

  function sendToKitchen() {
    if (empty || tooMany) return;
    const storage = getSessionStorage();
    const fingerprint = checkoutFingerprint(cart.items, null, promoCode, cart.bundles);
    // One round gets one request id, so a double tap and a retry after an answer the phone never received are
    // the same request to the server, which replays the round it already placed instead of placing a second.
    // sessionStorage keeps the id across a reload of this screen; the ref keeps it across taps on a browser
    // that refuses storage, which would otherwise mint a fresh id — and a fresh round — on every tap.
    let clientRequestId: string;
    if (storage) {
      clientRequestId = getClientRequestId(storage, scene, fingerprint);
    } else {
      if (roundRequest.current?.fingerprint !== fingerprint) roundRequest.current = { fingerprint, clientRequestId: newClientRequestId() };
      clientRequestId = roundRequest.current.clientRequestId;
    }
    void round.send(buildCheckoutRequest(cart.items, clientRequestId, null, promoCode, cart.bundles));
  }

  function pay() {
    if (empty || tooMany || !claimValid) return;
    const storage = getSessionStorage();
    const fingerprint = checkoutFingerprint(cart.items, claimToSend, promoCode, cart.bundles);
    let clientRequestId: string;
    if (claimToSend) {
      if (claimRequest.current?.fingerprint !== fingerprint) claimRequest.current = { fingerprint, clientRequestId: newClientRequestId() };
      clientRequestId = claimRequest.current.clientRequestId;
    } else {
      clientRequestId = storage ? getClientRequestId(storage, scene, fingerprint) : newClientRequestId();
    }
    void start(buildCheckoutRequest(cart.items, clientRequestId, claimToSend, promoCode, cart.bundles), quotedDueCentavos);
  }

  return (
    <div className="cm-app cm-co">
      <header className="cm-co__header">
        <div className="cm-co__top">
          <Link className="cm-co__back qd-focusable" href={`/t/${scene}`} prefetch={false}>
            <BackArrowIcon /> <span>Menu</span>
          </Link>
          <span className="cm-co__brand">QuickDish</span>
        </div>
        <h1 className="cm-co__title">{tabMode ? "Review your round" : "Review and pay"}</h1>
        <p className="cm-co__where">{restaurantName} · {tableLabel} · {chairLabel}</p>
      </header>
      <main className="cm-co__body">
        {paused ? (
          <div className="cm-notice-card cm-notice-card--warning" role="status">
            <p className="cm-co__strong">Ordering is paused</p>
            <p>{ordering.message}</p>
            <p>Your order is kept. You can pay once the restaurant takes orders again.</p>
          </div>
        ) : null}
        {empty ? (
          <p className="cm-empty">Your order is empty. Add dishes from the menu to pay for them.</p>
        ) : (
          <>
            <CheckoutOrderSummary scene={scene} items={cart.items} bundles={cart.bundles} />
            {tooMany ? <p className="cm-notice-card cm-notice-card--danger">An order can have up to {MAX_CHECKOUT_LINES} different items. Remove some from the menu to continue.</p> : null}
            {leaving ? null : (
              <>
                <PromoCodeField
                  appliedCode={promoCode}
                  outcome={codeOutcome}
                  busy={quote.state.kind === "loading" || busy}
                  onApply={setPromoCode}
                  onRemove={() => setPromoCode(null)}
                />
                {tabMode ? (
                  <p className="cm-co__recheck">Add a Senior or PWD discount when your table splits the bill.</p>
                ) : (
                  <StatutoryClaimForm chairLabel={chairLabel} scene={scene} privacy={privacy} value={statutoryClaim} comparison={statutoryComparison} merchantDealApplies={dealApplies} onChange={setStatutoryClaim} />
                )}
              </>
            )}
            {!claimValid ? <p className="cm-notice-card cm-notice-card--danger" role="alert">Enter the customer name and identification details, and agree to the privacy notice, to request this discount.</p> : null}
            <PaymentSummary
              quoteState={quoteState}
              fallbackSubtotalCentavos={cart.totalCentavos}
              authoritativeCalculation={authoritativeCalculation}
              claimType={statutoryClaim?.type ?? null}
              selection={authoritativeCalculation?.selection ?? null}
              preference={statutoryClaim?.preference ?? null}
              preferenceClamped={preferenceClamped}
              provisional={phase.kind === "awaiting-verification" || restoredPending !== undefined}
              onRetry={quote.retry}
            />
            <p className="cm-co__recheck"><InformationIcon aria-hidden="true" /> <span>{tabMode ? "Prices and offers are rechecked before the kitchen starts." : "Prices and offers are rechecked before payment."}</span></p>
            {/*
              The honest thing to say here is that ordering itself collects nothing about the diner: the only
              personal data in QuickDish is the evidence of a Senior or PWD claim, which the claim sheet asks
              for and explains in its own words.
            */}
            <p className="cm-co__recheck cm-co__privacy">
              <span>
                Ordering stores no personal details about you. A Senior Citizen or PWD discount needs your name and ID number.{" "}
                <Link className="cm-link qd-focusable" href={privacyNoticePath(scene)} prefetch={false}>Privacy notice</Link>
              </span>
            </p>
          </>
        )}
        {restoredPending ? (
          <div className="cm-notice-card cm-notice-card--warning" role="status">
            <p>Verification in progress. Your request is still waiting for restaurant review.</p>
            <Link className="qd-button qd-button--primary qd-focusable cm-order__action" href={`/order/${restoredPending}`}>View verification status</Link>
          </div>
        ) : null}
        {round.phase.kind === "sending" ? <p className="cm-notice-card" role="status">Sending to the kitchen…</p> : null}
        {round.phase.kind === "failed" ? <p className="cm-notice-card cm-notice-card--danger" role="alert">{round.phase.message}</p> : null}
        {busy ? <p className="cm-notice-card" role="status">Starting payment…</p> : null}
        {phase.kind === "failed" ? (
          <p className="cm-notice-card cm-notice-card--danger" role="alert">{checkoutFailureMessage(phase.failure, { retryAfterSeconds: phase.retryAfterSeconds, claimType: statutoryClaim?.type ?? null, pausedMessage: phase.pausedMessage })}</p>
        ) : null}
        {phase.kind === "confirm-total" ? (
          <div className="cm-notice-card cm-notice-card--warning" role="alert">
            <p>The total changed. Your order now comes to <Money centavos={phase.started.amountCentavos} className="cm-co__strong" />. You saw <Money centavos={phase.displayedCentavos} />.</p>
            <p>Your order is saved. Continue only if the new total is fine.</p>
          </div>
        ) : null}
        {phase.kind === "order-confirmed" ? (
          <div className="cm-notice-card cm-notice-card--success" role="status">
            <p>Your order is confirmed. Today’s deals covered the whole amount, so there is nothing to pay.</p>
            <Link className="qd-button qd-button--primary qd-focusable cm-order__action" href={`/order/${phase.started.orderId}`}>View your order</Link>
          </div>
        ) : null}
        {phase.kind === "awaiting-verification" ? (
          <div className="cm-notice-card cm-notice-card--warning" role="status">
            <p>Your order is waiting for restaurant verification. Payment has not started.</p>
            <Link className="qd-button qd-button--primary qd-focusable cm-order__action" href={`/order/${phase.started.orderId}`}>View verification status</Link>
          </div>
        ) : null}
        {phase.kind === "redirecting" ? <PaymentRedirect checkoutUrl={phase.checkoutUrl} policy={policy} navigate={navigate} /> : null}
      </main>
      {empty ? null : (
        <footer className="cm-co__bar">
          <p className="cm-co__bar-total"><span>{tabMode ? "This round" : "Total"}</span><Money centavos={amountDueCentavos} /></p>
          {tabMode ? (
            <div className="cm-co__bar-action">
              <Button className="cm-co__pay" loading={sendingRound} disabled={tooMany || sendingRound || paused || round.phase.kind === "sent"} onClick={sendToKitchen}>
                {paused ? "Ordering paused" : sendingRound ? "Sending…" : <>Send to kitchen <ForwardArrowIcon /></>}
              </Button>
              <p className="cm-co__secure">
                {paused ? "Ask a staff member when the restaurant will take orders again." : "You pay when your table asks for the bill."}
              </p>
            </div>
          ) : phase.kind === "confirm-total" ? (
            <div className="cm-co__bar-action">
              <Button className="cm-co__pay" onClick={confirm}>Continue to payment <ForwardArrowIcon /></Button>
              <p className="cm-co__secure"><LockIcon /> Secure checkout via PayMongo</p>
            </div>
          ) : phase.kind === "awaiting-verification" || phase.kind === "order-confirmed" || restoredPending ? null : (
            <div className="cm-co__bar-action">
              <Button className="cm-co__pay" loading={busy} disabled={tooMany || !claimValid || leaving || paused} onClick={pay}>
                {paused ? "Ordering paused" : busy ? "Starting payment…" : statutoryClaim ? "Submit for verification" : <>Pay <Money centavos={amountDueCentavos} /> <ForwardArrowIcon /></>}
              </Button>
              <p className="cm-co__secure">
                {paused ? "Ask a staff member when the restaurant will take orders again." : statutoryClaim ? "Restaurant verification is required before payment." : <><LockIcon /> Secure checkout via PayMongo</>}
              </p>
            </div>
          )}
        </footer>
      )}
    </div>
  );
}
