"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { Button, Money } from "@quickdish/ui";
import { fetchOrderReceipt } from "./receipt-client";
import type { Receipt as ReceiptDocumentData } from "./receipt-schema";
import {
  NON_VAT_SENTENCE,
  amountRows,
  creditNoteStatusLabel,
  formatManilaDate,
  formatManilaDateTime,
  formatTin,
  isNonVat,
  paymentMethodLabel,
  receiptHeading,
  refundReasonLabel,
  statutoryLabel,
  statutoryStatusSentence,
} from "./receipt-view";

type LoadState =
  | { kind: "loading" }
  | { kind: "ready"; receipt: ReceiptDocumentData }
  | { kind: "not-found" }
  | { kind: "not-available" }
  | { kind: "error" };

interface ReceiptProps {
  orderId: string;
  /** Prints the document. Tests replace it; the browser's own dialog is what offers "Save as PDF". */
  print?: () => void;
}

/** The diner's own receipt: read with the order's cookie, printed by the browser, saved as PDF by the same dialog. */
export function Receipt({ orderId, print }: Readonly<ReceiptProps>) {
  const [state, setState] = useState<LoadState>({ kind: "loading" });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      try {
        const result = await fetchOrderReceipt(orderId, controller.signal);
        if (controller.signal.aborted) return;
        if (result.kind === "receipt") setState({ kind: "ready", receipt: result.receipt });
        else if (result.kind === "not-found") setState({ kind: "not-found" });
        else if (result.kind === "not-available") setState({ kind: "not-available" });
        else setState({ kind: "error" });
      } catch {
        if (!controller.signal.aborted) setState({ kind: "error" });
      }
    })();
    return () => controller.abort();
  }, [orderId, attempt]);

  function retry() {
    setState({ kind: "loading" });
    setAttempt((current) => current + 1);
  }

  if (state.kind === "loading") {
    return (
      <main className="cm-receipt">
        <div className="cm-order__card cm-order__loading" role="status" aria-busy="true">
          <div className="cm-skeleton cm-skeleton--title" aria-hidden="true" />
          <div className="cm-skeleton cm-skeleton--line" aria-hidden="true" />
          <p>Opening your receipt…</p>
        </div>
      </main>
    );
  }
  if (state.kind === "not-found") {
    return (
      <ReceiptMessage title="We can’t open this receipt" orderId={orderId}>
        <p>Receipts open only in the same browser that placed the order, for 24 hours. Ask your server for a printed copy.</p>
      </ReceiptMessage>
    );
  }
  if (state.kind === "not-available") {
    return (
      <ReceiptMessage title="Receipt not ready" orderId={orderId} testId="receipt-unavailable">
        <p>Your receipt is ready once the payment is confirmed.</p>
      </ReceiptMessage>
    );
  }
  if (state.kind === "error") {
    return (
      <ReceiptMessage title="Receipt unavailable" orderId={orderId}>
        <p role="alert">We can’t open your receipt right now. Check your connection and try again.</p>
        <Button onClick={retry}>Try again</Button>
      </ReceiptMessage>
    );
  }

  return <ReceiptDocument receipt={state.receipt} orderId={orderId} print={print} />;
}

function ReceiptMessage({ title, orderId, testId, children }: Readonly<{ title: string; orderId: string; testId?: string; children: React.ReactNode }>) {
  return (
    <main className="cm-receipt">
      <section className="cm-order__card" aria-labelledby="cm-receipt-title" data-testid={testId}>
        <h1 id="cm-receipt-title" className="cm-order__headline">{title}</h1>
        {children}
        <Link className="qd-button qd-button--secondary qd-focusable cm-order__action" href={`/order/${orderId}`} prefetch={false}>
          Back to your order
        </Link>
      </section>
    </main>
  );
}

/** The printed document itself. Everything on it comes from the frozen receipt; nothing is recomputed here. */
export function ReceiptDocument({ receipt, orderId, print, backHref, backLabel }: Readonly<{ receipt: ReceiptDocumentData; orderId: string; print?: () => void; backHref?: string; backLabel?: string }>) {
  const { restaurant, order, payment, statutoryDiscount } = receipt;
  const tin = formatTin(restaurant.tin);
  const rows = amountRows(receipt);
  // A share receipt is read from the tab, not from one order, so its way back is the tab. Everything else on
  // the document is identical, which is why this is a link and not a second component.
  const back = backHref ?? `/order/${orderId}`;
  const backText = backLabel ?? "Back to your order";

  return (
    <main className="cm-receipt" data-testid="receipt-document">
      <div className="cm-receipt__bar">
        <Link className="qd-button qd-button--secondary qd-focusable" href={back} prefetch={false}>
          {backText}
        </Link>
        <Button className="cm-receipt__print" data-testid="receipt-print" onClick={() => (print ?? (() => window.print()))()}>
          Print
        </Button>
      </div>
      <article className="cm-receipt__doc" aria-labelledby="cm-receipt-title">
        <header className="cm-receipt__head">
          <h1 id="cm-receipt-title" className="cm-receipt__heading" data-testid="receipt-heading">{receiptHeading(receipt.official)}</h1>
          <p className="cm-receipt__registered">{restaurant.registeredName}</p>
          {restaurant.tradeName !== restaurant.registeredName ? <p className="cm-receipt__detail">{restaurant.tradeName}</p> : null}
          {restaurant.businessAddress ? <p className="cm-receipt__detail">{restaurant.businessAddress}</p> : null}
          {tin ? <p className="cm-receipt__detail">TIN {tin}</p> : null}
          {restaurant.branchCode ? <p className="cm-receipt__detail">Branch code {restaurant.branchCode}</p> : null}
          {restaurant.birPermit ? <p className="cm-receipt__detail" data-testid="receipt-permit">{restaurant.birPermit}</p> : null}
          {restaurant.invoiceSeries ? <p className="cm-receipt__detail">{restaurant.invoiceSeries}</p> : null}
          {restaurant.birPermitNumber ? <p className="cm-receipt__detail" data-testid="receipt-permit-number">Permit {restaurant.birPermitNumber}</p> : null}
          {restaurant.birPermitValidUntil ? <p className="cm-receipt__detail">Permit valid until {formatManilaDate(restaurant.birPermitValidUntil)}</p> : null}
          {restaurant.birMin ? <p className="cm-receipt__detail">MIN {restaurant.birMin}</p> : null}
          {restaurant.birSerialNumber ? <p className="cm-receipt__detail">Serial {restaurant.birSerialNumber}</p> : null}
          {restaurant.birAccreditationNumber ? <p className="cm-receipt__detail">Accreditation {restaurant.birAccreditationNumber}</p> : null}
          {isNonVat(receipt) ? <p className="cm-receipt__detail" data-testid="receipt-non-vat">{NON_VAT_SENTENCE}</p> : null}
        </header>

        <dl className="cm-receipt__meta">
          <div><dt>Receipt number</dt><dd data-testid="receipt-number">{receipt.receiptNumber}</dd></div>
          <div><dt>Issued</dt><dd>{formatManilaDateTime(receipt.issuedAt)}</dd></div>
          <div><dt>Order</dt><dd>{order.orderNumber}</dd></div>
          <div><dt>Placed</dt><dd>{formatManilaDateTime(order.placedAt)}</dd></div>
          <div><dt>Table</dt><dd>{order.chairLabel ? `${order.tableLabel} · ${order.chairLabel}` : order.tableLabel}</dd></div>
          <div><dt>Paid with</dt><dd data-testid="receipt-payment-method">{paymentMethodLabel(payment.method)}</dd></div>
          <div><dt>Payment confirmed</dt><dd>{formatManilaDateTime(payment.settledAt)}</dd></div>
        </dl>

        <section aria-labelledby="cm-receipt-items">
          <h2 id="cm-receipt-items" className="cm-receipt__subhead">Items</h2>
          <ul className="cm-receipt__lines">
            {receipt.lines.map((line, index) => (
              <li key={`${index}:${line.name}`} className="cm-receipt__line">
                <span className="cm-receipt__qty">{line.quantity} ×</span>
                <div>
                  <p className="cm-receipt__name">{line.name}</p>
                  {line.modifiers.length > 0 ? <p className="cm-receipt__detail">{line.modifiers.map((modifier) => modifier.name).join(", ")}</p> : null}
                  {line.promotionLabel ? <p className="cm-receipt__detail">Added by {line.promotionLabel}</p> : null}
                  {line.bundleLabel ? <p className="cm-receipt__detail">Part of {line.bundleLabel}</p> : null}
                  {line.taxTreatment === "VAT_EXEMPT" ? <p className="cm-receipt__detail">VAT-exempt</p> : null}
                  {line.taxTreatment === "ZERO_RATED" ? <p className="cm-receipt__detail">Zero-rated</p> : null}
                  {line.cancelledQuantity > 0 ? <p className="cm-receipt__detail">{line.cancelledQuantity} cancelled</p> : null}
                </div>
                <Money centavos={line.netLineTotalCentavos} className="cm-receipt__amount" />
              </li>
            ))}
          </ul>
        </section>

        <section aria-labelledby="cm-receipt-amounts">
          <h2 id="cm-receipt-amounts" className="cm-receipt__subhead">Amounts</h2>
          <dl className="cm-receipt__amounts" data-testid="receipt-amounts">
            {rows.map((row) => (
              <div key={row.key} className={row.total ? "cm-receipt__amounts-total" : undefined} data-testid={`receipt-amount-${row.key}`}>
                <dt>{row.label}</dt>
                <dd>{row.deduction ? <>-<Money centavos={row.centavos} /></> : <Money centavos={row.centavos} />}</dd>
              </div>
            ))}
          </dl>
        </section>

        {statutoryDiscount ? (
          <section aria-labelledby="cm-receipt-statutory" data-testid="receipt-statutory">
            <h2 id="cm-receipt-statutory" className="cm-receipt__subhead">{statutoryLabel(statutoryDiscount.type)} discount</h2>
            <p className="cm-receipt__detail">{statutoryStatusSentence(statutoryDiscount.status)}</p>
            <dl className="cm-receipt__amounts">
              <div><dt>Identification reference</dt><dd>{statutoryDiscount.maskedIdReference}</dd></div>
              {statutoryDiscount.idType ? <div><dt>Identification type</dt><dd>{statutoryDiscount.idType}</dd></div> : null}
              <div><dt>VAT exemption</dt><dd>-<Money centavos={statutoryDiscount.vatExemptCentavos} /></dd></div>
              <div><dt>Discount</dt><dd>-<Money centavos={statutoryDiscount.discountCentavos} /></dd></div>
            </dl>
          </section>
        ) : null}

        {receipt.promotions.length > 0 ? (
          <section aria-labelledby="cm-receipt-promotions" data-testid="receipt-promotions">
            <h2 id="cm-receipt-promotions" className="cm-receipt__subhead">Deals</h2>
            <dl className="cm-receipt__amounts">
              {receipt.promotions.map((promotion, index) => (
                <div key={`${index}:${promotion.name}`}>
                  <dt>{promotion.granted ? promotion.name : `${promotion.name} (not applied)`}</dt>
                  <dd>{promotion.granted ? <>-<Money centavos={promotion.discountCentavos} /></> : <s><Money centavos={promotion.discountCentavos} /></s>}</dd>
                </div>
              ))}
            </dl>
          </section>
        ) : null}

        {receipt.creditNotes.length > 0 ? (
          <section aria-labelledby="cm-receipt-credit-notes" data-testid="receipt-credit-notes">
            <h2 id="cm-receipt-credit-notes" className="cm-receipt__subhead">Credit notes</h2>
            <ul className="cm-receipt__credit-notes">
              {receipt.creditNotes.map((note) => (
                <li key={note.creditNoteNumber} data-testid="receipt-credit-note">
                  <div className="cm-receipt__line">
                    <div>
                      <p className="cm-receipt__name">{note.creditNoteNumber}</p>
                      <p className="cm-receipt__detail">{formatManilaDateTime(note.issuedAt)} · {refundReasonLabel(note.reasonCode)} · {creditNoteStatusLabel(note.status)}</p>
                      {note.lines.map((line, index) => (
                        <p className="cm-receipt__detail" key={`${index}:${line.name}`}>{line.quantity} × {line.name}</p>
                      ))}
                      {isNonVat(receipt)
                        ? <p className="cm-receipt__detail">Non-VAT sales returned</p>
                        : note.vatAmountCentavos > 0
                          ? <p className="cm-receipt__detail">VAT returned</p>
                          : null}
                    </div>
                    <Money centavos={note.amountCentavos} className="cm-receipt__amount" />
                  </div>
                </li>
              ))}
            </ul>
          </section>
        ) : null}

        <p className="cm-receipt__notice" data-testid="receipt-notice">{receipt.notice}</p>
      </article>
    </main>
  );
}
