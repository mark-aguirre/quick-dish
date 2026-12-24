"use client";

import { formatManilaDate, formatManilaDateTime, formatPhp } from "../shared/format";
import { DEFAULT_READ_PAPER, isZRead, varianceTone, varianceWording } from "./shift-view";
import type { ReadPaper, RegisterRead, ZRead } from "./shift-view";

interface RegisterReadViewProps {
  document: RegisterRead | ZRead;
  /**
   * The drawer an X-read was taken of, when the caller knows it. A Z-read covers every register of the day, so
   * it carries none and the document says so instead.
   */
  registerName?: string;
  /** The paper the print rules size the document for. `@page` cannot be chosen by a media query, so it is a rule per size. */
  paper?: ReadPaper;
}

/** `@page` cannot be chosen by a media query and a thermal roll is not a media type, so each size is a rule. */
const PAGE_RULES: Readonly<Record<ReadPaper, string>> = {
  "58mm": "@page { size: 58mm auto; margin: 3mm; }",
  "80mm": "@page { size: 80mm auto; margin: 4mm; }",
  a4: "@page { size: A4; margin: 12mm; }",
};

const TENDER_LABELS: Readonly<Record<string, string>> = {
  cash: "Cash",
  card: "Card",
  gcash: "GCash",
  paymaya: "Maya",
  qrph: "QR Ph",
};

function Row({ label, value, total }: Readonly<{ label: string; value: string; total?: boolean }>) {
  return (
    <div className={total ? "qrd-row qrd-row--total" : "qrd-row"}>
      <dt>{label}</dt>
      <dd className="qo-money">{value}</dd>
    </div>
  );
}

/**
 * The one document an X-read and a Z-read both render, so the two can never drift apart: the same blocks, in
 * the same order, computed by the same query over different windows. Nothing here is recomputed — every figure
 * is printed as the server stated it, and the VAT block is summed from the receipts the window issued.
 *
 * The non-accreditation notice is printed on both, because a page headed Z-READ is the one most likely to be
 * filed.
 */
export function RegisterReadView({ document, registerName, paper = DEFAULT_READ_PAPER }: Readonly<RegisterReadViewProps>) {
  const zRead = isZRead(document) ? document : undefined;
  const { window: readWindow, sales, discounts, vat, tenders, channels, refunds, voids, drawer, receipts, openTabs } = document;
  const variance = drawer.varianceCentavos;
  const tone = variance === null ? "success" : varianceTone(variance, drawer.withinTolerance ?? false);

  return (
    <article className="qrd" data-paper={paper} data-testid="register-read">
      <style>{PAGE_RULES[paper]}</style>

      <header className="qrd-head">
        <p className="qrd-kind" data-testid="register-read-kind">{zRead ? "Z-READ" : "X-READ"}</p>
        {zRead ? (
          <>
            <p className="qrd-registered">{zRead.restaurant.registeredName}</p>
            {zRead.restaurant.businessAddress ? <p>{zRead.restaurant.businessAddress}</p> : null}
            {zRead.restaurant.tin ? <p>TIN {zRead.restaurant.tin}</p> : null}
            {zRead.restaurant.birPermitNumber ? <p>Permit {zRead.restaurant.birPermitNumber}</p> : null}
            {zRead.restaurant.birMin ? <p>MIN {zRead.restaurant.birMin}</p> : null}
            {zRead.restaurant.birSerialNumber ? <p>Serial {zRead.restaurant.birSerialNumber}</p> : null}
            {zRead.restaurant.birAccreditationNumber ? <p>Accreditation {zRead.restaurant.birAccreditationNumber}</p> : null}
            {zRead.restaurant.birPermitValidUntil ? <p>Permit valid until {formatManilaDate(`${zRead.restaurant.birPermitValidUntil}T00:00:00Z`)}</p> : null}
          </>
        ) : null}
      </header>

      <dl className="qrd-block" data-testid="register-read-window">
        {/* Which drawer this is. A Z-read says "every register", because it sums the day's closed shifts. */}
        <Row label="Register" value={zRead ? `All registers (${drawer.shiftCount} shifts)` : registerName ?? "This register"} />
        {zRead ? <Row label="Z number" value={String(zRead.zNumber)} /> : null}
        {zRead ? <Row label="Business date" value={formatManilaDate(`${zRead.businessDate}T00:00:00Z`)} /> : null}
        <Row label="From · Manila" value={formatManilaDateTime(readWindow.startAt)} />
        <Row label="To · Manila" value={formatManilaDateTime(readWindow.cutoffAt)} />
        {document.takenBy ? <Row label="Taken by" value={document.takenBy.displayName} /> : null}
        {document.takenAt ? <Row label="Taken · Manila" value={formatManilaDateTime(document.takenAt)} /> : null}
      </dl>

      <section className="qrd-section" aria-labelledby="register-read-sales">
        <h3 id="register-read-sales">Sales</h3>
        <dl className="qrd-block">
          <Row label="Sales" value={String(sales.saleCount)} />
          <Row label="Menu value" value={formatPhp(sales.grossCentavos)} />
          <Row label="Deals" value={`-${formatPhp(discounts.merchantDiscountCentavos)}`} />
          <Row label="Senior Citizen discount" value={`-${formatPhp(discounts.seniorDiscountCentavos)}`} />
          <Row label="PWD discount" value={`-${formatPhp(discounts.pwdDiscountCentavos)}`} />
          <Row label="Service charge" value={formatPhp(sales.serviceChargeCentavos)} />
          <Row label="Receipted sales" value={formatPhp(sales.receiptedSalesCentavos)} />
          <Row label="Refunded" value={`-${formatPhp(sales.refundedCentavos)}`} />
          <Row label="Net sales" value={formatPhp(sales.netSalesCentavos)} total />
        </dl>
      </section>

      <section className="qrd-section" aria-labelledby="register-read-vat">
        <h3 id="register-read-vat">VAT</h3>
        <dl className="qrd-block" data-testid="register-read-vat">
          <Row label="VATable sales" value={formatPhp(vat.vatableSalesCentavos)} />
          <Row label="VAT" value={formatPhp(vat.vatAmountCentavos)} />
          <Row label="VAT-exempt sales" value={formatPhp(vat.vatExemptSalesCentavos)} />
          <Row label="Zero-rated sales" value={formatPhp(vat.zeroRatedSalesCentavos)} />
          <Row label="Non-VAT sales" value={formatPhp(vat.nonVatSalesCentavos)} />
        </dl>
      </section>

      <section className="qrd-section" aria-labelledby="register-read-tenders">
        <h3 id="register-read-tenders">Tenders</h3>
        <dl className="qrd-block">
          {tenders.rows.map((row) => (
            <Row key={row.method} label={`${TENDER_LABELS[row.method] ?? row.method} (${row.count})`} value={formatPhp(row.amountCentavos)} />
          ))}
          <Row label="Cash" value={formatPhp(tenders.cashCentavos)} />
          <Row label="Through a provider" value={formatPhp(tenders.providerCentavos)} />
        </dl>
      </section>

      <section className="qrd-section" aria-labelledby="register-read-channels">
        <h3 id="register-read-channels">Where sales came from</h3>
        <dl className="qrd-block">
          <Row label="Dine-in, QR" value={formatPhp(channels.dineInQrCentavos)} />
          <Row label="Dine-in, counter" value={formatPhp(channels.dineInStaffCentavos)} />
          <Row label="Takeout" value={formatPhp(channels.takeoutCentavos)} />
        </dl>
      </section>

      <section className="qrd-section" aria-labelledby="register-read-refunds">
        <h3 id="register-read-refunds">Refunds and voids</h3>
        <dl className="qrd-block">
          <Row label={`Refunds (${refunds.refundCount})`} value={formatPhp(refunds.refundedCentavos)} />
          <Row label="Reversing an earlier window" value={formatPhp(refunds.priorPeriodRefundedCentavos)} />
          <Row label="Voids and paid cancels" value={String(voids.voidCount)} />
        </dl>
      </section>

      <section className="qrd-section" aria-labelledby="register-read-drawer">
        <h3 id="register-read-drawer">Drawer</h3>
        <dl className="qrd-block" data-testid="register-read-drawer">
          <Row label="Opening float" value={formatPhp(drawer.openingFloatCentavos)} />
          <Row label={`Cash sales (${drawer.cashSaleCount})`} value={formatPhp(drawer.cashSalesCentavos)} />
          <Row label="Cash refunded" value={`-${formatPhp(drawer.cashRefundedCentavos)}`} />
          <Row label="Money in" value={formatPhp(drawer.paidInCentavos)} />
          <Row label="Money out" value={`-${formatPhp(drawer.paidOutCentavos)}`} />
          <Row label="Expected in drawer" value={formatPhp(drawer.expectedCentavos)} total />
          {drawer.countedCentavos === null ? null : <Row label="Counted" value={formatPhp(drawer.countedCentavos)} />}
          {variance === null ? null : (
            <div className={`qrd-row qrd-row--${tone}`} data-testid="register-read-variance">
              <dt>{varianceWording(variance)}</dt>
              <dd className="qo-money">{formatPhp(Math.abs(variance))}</dd>
            </div>
          )}
          {variance !== null && drawer.withinTolerance === false && !drawer.varianceApproved ? (
            <div className="qrd-row"><dt>Variance</dt><dd>Waiting for a manager’s approval</dd></div>
          ) : null}
          {drawer.unattributedCashCount > 0 ? (
            <div className="qrd-row qrd-row--danger" data-testid="register-read-unattributed">
              <dt>Cash with no shift ({drawer.unattributedCashCount})</dt>
              <dd className="qo-money">{formatPhp(drawer.unattributedCashCentavos)}</dd>
            </div>
          ) : null}
        </dl>
      </section>

      <section className="qrd-section" aria-labelledby="register-read-receipts">
        <h3 id="register-read-receipts">Invoices</h3>
        <dl className="qrd-block">
          <Row label="Receipts issued" value={String(receipts.receiptCount)} />
          <div className="qrd-row"><dt>First number</dt><dd>{receipts.firstReceiptNumber ?? "None"}</dd></div>
          <div className="qrd-row"><dt>Last number</dt><dd>{receipts.lastReceiptNumber ?? "None"}</dd></div>
          {receipts.unreceiptedSaleCount > 0 ? (
            <div className="qrd-row qrd-row--danger" data-testid="register-read-unreceipted">
              <dt>Sales with no receipt ({receipts.unreceiptedSaleCount})</dt>
              <dd className="qo-money">{formatPhp(receipts.unreceiptedSalesCentavos)}</dd>
            </div>
          ) : null}
        </dl>
      </section>

      {zRead ? (
        <section className="qrd-section" aria-labelledby="register-read-grand-total">
          <h3 id="register-read-grand-total">Accumulated totals</h3>
          <dl className="qrd-block" data-testid="register-read-grand-total">
            <Row label="Grand total, gross" value={formatPhp(zRead.grandTotal.grossCentavos)} />
            <Row label="Grand total, net" value={formatPhp(zRead.grandTotal.netCentavos)} />
            <Row label="Reset counter" value={String(zRead.zNumber)} />
          </dl>
        </section>
      ) : null}

      <section className="qrd-section" aria-labelledby="register-read-open-tabs">
        <h3 id="register-read-open-tabs">Open tabs</h3>
        <p className="qrd-note">Tables still eating. Their money has not arrived, so none of it is in any figure above.</p>
        <dl className="qrd-block">
          <Row label={`Open tabs (${openTabs.openTabCount})`} value={formatPhp(openTabs.unsettledCentavos)} />
        </dl>
      </section>

      <p className="qrd-notice" data-testid="register-read-notice">{document.notice}</p>
    </article>
  );
}
