"use client";

import { Printer, X } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { useDemoControlProps } from "../shared/demo";
import { formatManilaDate, formatManilaDateTime, formatPhp } from "../shared/format";
import { receiptPrintSchema, staffReceiptSchema } from "./receipt-schema";
import type { StaffReceipt } from "./receipt-schema";
import {
  NON_VAT_SENTENCE,
  amountRows,
  creditNoteStatusLabel,
  isNonVat,
  paymentMethodLabel,
  receiptHeading,
  reprintTooltip,
  statutoryLabel,
  tenderRows,
} from "./receipt-view";
import { REASON_OPTIONS } from "./refund-view";

type LoadState =
  | { kind: "loading" }
  | { kind: "ready"; staffReceipt: StaffReceipt }
  /** The order has no confirmed payment, so there is no receipt to read yet. */
  | { kind: "not-available" }
  | { kind: "error" };

const REASON_LABELS: Readonly<Record<string, string>> = Object.fromEntries(REASON_OPTIONS);

interface ReceiptDialogProps {
  /** The order this receipt belongs to, which is also where its paths are read from by default. */
  orderId?: string;
  orderNumber: string;
  /**
   * Where to read the document, for a receipt that is not an order's. A paid share of a tab has one of its own,
   * because the payer of each share is the purchaser the invoice must name.
   */
  receiptPath?: string;
  /**
   * Where to record a print before printing, or null when this kind of receipt has no print trail. A share
   * receipt has none yet, and the dialog says so rather than printing as though one had been kept.
   */
  printsPath?: string | null;
  /** What the header calls this document. Defaults to the order it belongs to. */
  eyebrow?: string;
  onClose(): void;
  /** Prints the document. Tests replace it; the browser's own dialog is what offers "Save as PDF". */
  print?: () => void;
}

/**
 * The restaurant's own copy of one receipt. Print records the print first and only then prints, so a print
 * that was never recorded was never made, and the document is marked a reprint whenever one was recorded
 * before.
 */
export function ReceiptDialog({ orderId, orderNumber, receiptPath, printsPath, eyebrow, onClose, print }: Readonly<ReceiptDialogProps>) {
  // Reading the receipt is fine; printing it records a reprint in the receipt trail, which is a write.
  const demo = useDemoControlProps();
  const [state, setState] = useState<LoadState>({ kind: "loading" });
  const [printing, setPrinting] = useState(false);
  const [printFailed, setPrintFailed] = useState(false);
  const documentPath = receiptPath ?? `/api/orders/${orderId}/receipt`;
  // Undefined means the order's own print trail; null means this kind of receipt has none to write to.
  const printPath = printsPath === undefined ? `/api/orders/${orderId}/receipt/prints` : printsPath;

  const load = useCallback(async (signal: AbortSignal) => {
    try {
      const loaded = await adminRequest(documentPath, staffReceiptSchema, { signal });
      if (!signal.aborted) setState({ kind: "ready", staffReceipt: loaded });
    } catch (error) {
      if (signal.aborted) return;
      setState({ kind: error instanceof AdminApiError && error.status === 409 ? "not-available" : "error" });
    }
  }, [documentPath]);

  useEffect(() => {
    const controller = new AbortController();
    // The read is started after this effect, the way the settings workspace does it, so the first state
    // update is not a cascading render inside the effect body.
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [load]);

  async function recordThenPrint() {
    if (printing || state.kind !== "ready") return;
    // A receipt with no print trail is printed by the browser alone; the header says so, so nobody reads a
    // missing record as a print that was kept.
    if (printPath === null) {
      (print ?? (() => window.print()))();
      return;
    }
    setPrinting(true);
    setPrintFailed(false);
    try {
      const recorded = await adminRequest(printPath, receiptPrintSchema, { method: "POST", body: "{}" });
      setState({
        kind: "ready",
        staffReceipt: { ...state.staffReceipt, prints: [recorded, ...state.staffReceipt.prints], reprint: true },
      });
      (print ?? (() => window.print()))();
    } catch {
      setPrintFailed(true);
    } finally {
      setPrinting(false);
    }
  }

  const staffReceipt = state.kind === "ready" ? state.staffReceipt : undefined;
  const receipt = staffReceipt?.receipt;
  const firstPrintedAt = staffReceipt?.prints.at(-1)?.printedAt;

  return (
    <AccessibleDialog className="qo-receipt" labelledBy="receipt-dialog-title" onClose={onClose}>
      <header className="qo-detail__header qo-receipt__bar">
        <div>
          <h2 id="receipt-dialog-title">{receipt ? receiptHeading(receipt.official) : "Receipt"}</h2>
          <p className="qo-detail__eyebrow">{eyebrow ?? `Order ${orderNumber}`}</p>
          {printPath === null ? <p className="qo-detail__eyebrow">QuickDish does not record prints of share receipts yet.</p> : null}
        </div>
        <div className="qo-receipt__actions">
          {receipt ? (
            <button type="button" className="qo-detail__action qo-detail__action--primary qd-focusable" data-testid="staff-receipt-print" aria-busy={printing} disabled={printing} {...demo} onClick={() => void recordThenPrint()}>
              <Printer aria-hidden="true" />{printing ? "Printing…" : "Print"}
            </button>
          ) : null}
          <button className="qo-detail__close qd-focusable" type="button" aria-label="Close receipt" data-dialog-initial-focus onClick={onClose}><X aria-hidden="true" /></button>
        </div>
      </header>

      {state.kind === "loading" ? <p className="qo-detail__unavailable" role="status">Opening the receipt…</p> : null}
      {state.kind === "not-available" ? (
        <p className="qo-detail__notice qo-detail__notice--warning" role="status" data-testid="staff-receipt-unavailable">
          <span>This receipt is ready once the payment is confirmed.</span>
        </p>
      ) : null}
      {state.kind === "error" ? <p className="qo-detail__notice qo-detail__notice--danger" role="alert"><span>We couldn&apos;t open this receipt. Try again.</span></p> : null}
      {printFailed ? <p className="qo-detail__notice qo-detail__notice--danger" role="alert" data-testid="staff-receipt-print-failed"><span>We couldn&apos;t record this print, so nothing was printed. Try again.</span></p> : null}

      {receipt && staffReceipt ? (
        <article className="qo-receipt__doc" data-testid="staff-receipt-document">
          {staffReceipt.reprint ? (
            <p className="qo-receipt__reprint" data-testid="staff-receipt-reprint" title={reprintTooltip(receipt.receiptNumber, firstPrintedAt)}>Reprint</p>
          ) : null}
          <header className="qo-receipt__head">
            <p className="qo-receipt__registered">{receipt.restaurant.registeredName}</p>
            {receipt.restaurant.businessAddress ? <p>{receipt.restaurant.businessAddress}</p> : null}
            {receipt.restaurant.tin ? <p>TIN {receipt.restaurant.tin}</p> : null}
            {receipt.restaurant.branchCode ? <p>Branch code {receipt.restaurant.branchCode}</p> : null}
            {receipt.restaurant.birPermit ? <p data-testid="staff-receipt-permit">{receipt.restaurant.birPermit}</p> : null}
            {receipt.restaurant.invoiceSeries ? <p>{receipt.restaurant.invoiceSeries}</p> : null}
            {receipt.restaurant.birPermitNumber ? <p data-testid="staff-receipt-permit-number">Permit {receipt.restaurant.birPermitNumber}</p> : null}
            {receipt.restaurant.birPermitValidUntil ? <p>Permit valid until {formatManilaDate(`${receipt.restaurant.birPermitValidUntil}T00:00:00Z`)}</p> : null}
            {receipt.restaurant.birMin ? <p>MIN {receipt.restaurant.birMin}</p> : null}
            {receipt.restaurant.birSerialNumber ? <p>Serial {receipt.restaurant.birSerialNumber}</p> : null}
            {receipt.restaurant.birAccreditationNumber ? <p>Accreditation {receipt.restaurant.birAccreditationNumber}</p> : null}
            {isNonVat(receipt) ? <p data-testid="staff-receipt-non-vat">{NON_VAT_SENTENCE}</p> : null}
          </header>

          <dl className="qo-receipt__meta">
            <div><dt>Receipt number</dt><dd data-testid="staff-receipt-number">{receipt.receiptNumber}</dd></div>
            <div><dt>Issued · Manila</dt><dd>{formatManilaDateTime(receipt.issuedAt)}</dd></div>
            <div><dt>Placed · Manila</dt><dd>{formatManilaDateTime(receipt.order.placedAt)}</dd></div>
            <div><dt>Table</dt><dd>{receipt.order.chairLabel ? `${receipt.order.tableLabel} · ${receipt.order.chairLabel}` : receipt.order.tableLabel}</dd></div>
            <div><dt>Paid with</dt><dd>{paymentMethodLabel(receipt.payment.method)}</dd></div>
            <div><dt>Payment confirmed · Manila</dt><dd>{formatManilaDateTime(receipt.payment.settledAt)}</dd></div>
          </dl>

          <section className="qo-receipt__section" aria-labelledby="receipt-tenders-title">
            <h3 id="receipt-tenders-title">Tenders</h3>
            <dl className="qo-receipt__amounts" data-testid="staff-receipt-tenders">
              {tenderRows(receipt).map((tender) => (
                <div key={tender.key} data-testid="staff-receipt-tender">
                  <dt>
                    {tender.label}
                    {tender.tenderedCentavos === null || tender.changeCentavos === null
                      ? null
                      : ` · tendered ${formatPhp(tender.tenderedCentavos)}, change ${formatPhp(tender.changeCentavos)}`}
                  </dt>
                  <dd className="qo-money">{formatPhp(tender.amountCentavos)}</dd>
                </div>
              ))}
            </dl>
          </section>

          <section className="qo-receipt__section" aria-labelledby="receipt-items-title">
            <h3 id="receipt-items-title">Items</h3>
            <ul className="qo-receipt__lines">
              {receipt.lines.map((line, index) => (
                <li key={`${index}:${line.name}`}>
                  <span>{line.quantity} × {line.name}</span>
                  <span className="qo-money">{formatPhp(line.netLineTotalCentavos)}</span>
                </li>
              ))}
            </ul>
          </section>

          <section className="qo-receipt__section" aria-labelledby="receipt-amounts-title">
            <h3 id="receipt-amounts-title">Amounts</h3>
            <dl className="qo-receipt__amounts" data-testid="staff-receipt-amounts">
              {amountRows(receipt).map((row) => (
                <div key={row.key} className={row.total ? "qo-receipt__amounts-total" : undefined} data-testid={`staff-receipt-amount-${row.key}`}>
                  <dt>{row.label}</dt>
                  <dd className="qo-money">{row.deduction ? `-${formatPhp(row.centavos)}` : formatPhp(row.centavos)}</dd>
                </div>
              ))}
            </dl>
          </section>

          {receipt.statutoryDiscount ? (
            <section className="qo-receipt__section" aria-labelledby="receipt-statutory-title" data-testid="staff-receipt-statutory">
              <h3 id="receipt-statutory-title">{statutoryLabel(receipt.statutoryDiscount.type)} discount</h3>
              {staffReceipt.statutoryCustomerName ? <p data-testid="staff-receipt-customer-name">{staffReceipt.statutoryCustomerName}</p> : null}
              <p>Identification reference {receipt.statutoryDiscount.maskedIdReference}{receipt.statutoryDiscount.idType ? ` · ${receipt.statutoryDiscount.idType}` : ""}</p>
              <p>VAT exemption -{formatPhp(receipt.statutoryDiscount.vatExemptCentavos)} · Discount -{formatPhp(receipt.statutoryDiscount.discountCentavos)}</p>
            </section>
          ) : null}

          {receipt.promotions.length > 0 ? (
            <section className="qo-receipt__section" aria-labelledby="receipt-promotions-title">
              <h3 id="receipt-promotions-title">Deals</h3>
              <ul className="qo-receipt__lines">
                {receipt.promotions.map((promotion, index) => (
                  <li key={`${index}:${promotion.name}`}>
                    <span>{promotion.granted ? promotion.name : `${promotion.name} (not applied)`}</span>
                    <span className="qo-money">-{formatPhp(promotion.discountCentavos)}</span>
                  </li>
                ))}
              </ul>
            </section>
          ) : null}

          {receipt.creditNotes.length > 0 ? (
            <section className="qo-receipt__section" aria-labelledby="receipt-credit-notes-title" data-testid="staff-receipt-credit-notes">
              <h3 id="receipt-credit-notes-title">Credit notes</h3>
              <ul className="qo-receipt__lines">
                {receipt.creditNotes.map((note) => (
                  <li key={note.creditNoteNumber} data-testid="staff-receipt-credit-note">
                    <span>
                      {note.creditNoteNumber} · {formatManilaDateTime(note.issuedAt)} · {REASON_LABELS[note.reasonCode] ?? note.reasonCode} · {creditNoteStatusLabel(note.status)}
                    </span>
                    <span className="qo-money">{formatPhp(note.amountCentavos)}</span>
                  </li>
                ))}
              </ul>
            </section>
          ) : null}

          {staffReceipt.prints.length > 0 ? (
            <section className="qo-receipt__section" aria-labelledby="receipt-prints-title" data-testid="staff-receipt-prints">
              <h3 id="receipt-prints-title">Print history</h3>
              <ul className="qo-receipt__lines">
                {staffReceipt.prints.map((recorded) => (
                  <li key={recorded.id}>
                    <span>{formatManilaDateTime(recorded.printedAt)} · {recorded.printedByName ?? "Diner"}</span>
                    <span>{recorded.reprint ? "Reprint" : "Original"}</span>
                  </li>
                ))}
              </ul>
            </section>
          ) : null}

          <p className="qo-receipt__notice" data-testid="staff-receipt-notice">{receipt.notice}</p>
        </article>
      ) : null}
    </AccessibleDialog>
  );
}
