"use client";

import type { components } from "@quickdish/api-client";
import { Download, Lightbulb } from "lucide-react";
import { useCallback, useEffect, useMemo, useState } from "react";
import { adminRequest } from "../shared/admin-api";
import { paymentReportSchema, salesBreakdownPageSchema, salesReportSchema, statutoryReportSchema } from "../shared/admin-schemas";
import { formatPhp } from "../shared/format";
import { BarList } from "./BarList";
import { DIMENSION_LABELS, PRESET_LABELS, formatReportDate, isUsableRange, methodLabel, rangeForPreset, rangeQuery, statusLabel } from "./report-range";
import type { ReportPreset, ReportRange, SalesDimension } from "./report-range";

type SalesReport = components["schemas"]["SalesReport"];
type BreakdownPage = components["schemas"]["SalesBreakdownPage"];
type PaymentReport = components["schemas"]["PaymentReport"];
type StatutoryReport = components["schemas"]["StatutoryReport"];
type LoadState = "loading" | "ready" | "error";

const PRESETS: readonly Exclude<ReportPreset, "custom">[] = ["today", "yesterday", "7-days", "this-month"];
const DIMENSIONS: readonly SalesDimension[] = ["ITEM", "CATEGORY", "HOUR", "TABLE", "CHAIR", "PAYMENT_METHOD"];

function SectionState({ state, name, onRetry }: Readonly<{ state: LoadState; name: string; onRetry: () => void }>) {
  if (state === "loading") return <p className="qr-section__state" role="status" aria-busy="true">Loading {name}…</p>;
  return (
    <div className="qr-section__state" role="alert">
      <p>{name} could not be loaded. Check the connection and try again.</p>
      <button type="button" className="qd-focusable" onClick={onRetry}>Retry</button>
    </div>
  );
}

function ExportLink({ href, label, disabled }: Readonly<{ href: string; label: string; disabled: boolean }>) {
  if (disabled) {
    return <span className="qr-export" aria-disabled="true"><Download aria-hidden="true" />{label}</span>;
  }
  return <a className="qr-export qd-focusable" href={href} download><Download aria-hidden="true" />{label}</a>;
}

export function ReportsWorkspace() {
  const [preset, setPreset] = useState<ReportPreset>("today");
  const initial = useMemo(() => rangeForPreset("today"), []);
  const [customFrom, setCustomFrom] = useState(initial.from);
  const [customTo, setCustomTo] = useState(initial.to);
  const [dimension, setDimension] = useState<SalesDimension>("ITEM");
  const [page, setPage] = useState(0);

  const [sales, setSales] = useState<SalesReport>();
  const [salesState, setSalesState] = useState<LoadState>("loading");
  const [breakdown, setBreakdown] = useState<BreakdownPage>();
  const [breakdownState, setBreakdownState] = useState<LoadState>("loading");
  const [payments, setPayments] = useState<PaymentReport>();
  const [paymentsState, setPaymentsState] = useState<LoadState>("loading");
  const [statutory, setStatutory] = useState<StatutoryReport>();
  const [statutoryState, setStatutoryState] = useState<LoadState>("loading");
  const [reloads, setReloads] = useState(0);

  const range: ReportRange = useMemo(
    () => (preset === "custom" ? { from: customFrom, to: customTo } : rangeForPreset(preset)),
    [customFrom, customTo, preset],
  );
  const usable = isUsableRange(range);
  const query = rangeQuery(range);

  const reload = useCallback(() => setReloads((value) => value + 1), []);

  // The three window-wide sections are fetched together: they describe one range and are read as one page. The
  // body runs on a zero timer so no state is set synchronously inside the effect, which would cascade a render.
  useEffect(() => {
    if (!usable) return undefined;
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      setSalesState("loading");
      setPaymentsState("loading");
      setStatutoryState("loading");
      void adminRequest(`/api/reports/sales?${query}`, salesReportSchema, { signal: controller.signal })
        .then((next) => { setSales(next); setSalesState("ready"); })
        .catch(() => { if (!controller.signal.aborted) setSalesState("error"); });
      void adminRequest(`/api/reports/payments?${query}`, paymentReportSchema, { signal: controller.signal })
        .then((next) => { setPayments(next); setPaymentsState("ready"); })
        .catch(() => { if (!controller.signal.aborted) setPaymentsState("error"); });
      void adminRequest(`/api/reports/statutory-discounts?${query}`, statutoryReportSchema, { signal: controller.signal })
        .then((next) => { setStatutory(next); setStatutoryState("ready"); })
        .catch(() => { if (!controller.signal.aborted) setStatutoryState("error"); });
    }, 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [query, reloads, usable]);

  // The breakdown has its own dimension and page, so it reloads on its own rather than with the window.
  useEffect(() => {
    if (!usable) return undefined;
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      setBreakdownState("loading");
      void adminRequest(`/api/reports/breakdown?${query}&dimension=${dimension}&page=${page}&size=20`, salesBreakdownPageSchema, { signal: controller.signal })
        .then((next) => { setBreakdown(next); setBreakdownState("ready"); })
        .catch(() => { if (!controller.signal.aborted) setBreakdownState("error"); });
    }, 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [dimension, page, query, reloads, usable]);

  function choosePreset(next: ReportPreset) {
    setPreset(next);
    setPage(0);
    if (next !== "custom") {
      const chosen = rangeForPreset(next);
      setCustomFrom(chosen.from);
      setCustomTo(chosen.to);
    }
  }

  const totals = sales?.totals;
  const dayBars = (sales?.days ?? []).map((day) => ({ label: formatReportDate(day.date), value: Math.max(0, day.totals.netSalesCentavos) }));
  const breakdownBars = (breakdown?.rows ?? []).slice(0, 10).map((row) => ({ label: row.label, value: Math.max(0, row.netCentavos) }));

  return (
    <div className="qr-workspace">
      <header className="qr-header">
        <div className="qr-header__titles">
          <h1 className="qd-title-accent">Your reports</h1>
          <p>Sales, payments and statutory discounts for any range you choose.</p>
        </div>
      </header>

      <section className="qr-range" aria-label="Report date range">
        <div className="qr-range__presets" role="group" aria-label="Date range presets">
          {PRESETS.map((option) => (
            <button key={option} type="button" className="qd-focusable" aria-pressed={preset === option} onClick={() => choosePreset(option)}>
              {PRESET_LABELS[option]}
            </button>
          ))}
          <button type="button" className="qd-focusable" aria-pressed={preset === "custom"} onClick={() => choosePreset("custom")}>Custom</button>
        </div>
        <div className="qr-range__dates">
          <label>From<input type="date" value={customFrom} max={customTo || undefined} onChange={(event) => { setCustomFrom(event.target.value); setPreset("custom"); setPage(0); }} /></label>
          <label>To<input type="date" value={customTo} min={customFrom || undefined} onChange={(event) => { setCustomTo(event.target.value); setPreset("custom"); setPage(0); }} /></label>
        </div>
      </section>

      {!usable && <p className="qr-section__state" role="alert">Choose a start date on or before the end date, and a range of 366 days or fewer.</p>}

      {usable && (
        <>
          <section className="qr-section" aria-label="Sales summary">
            <div className="qr-section__head">
              <h2>Daily sales</h2>
              <ExportLink href={`/api/reports/sales/export.csv?${query}`} label="Download sales CSV" disabled={salesState !== "ready"} />
            </div>
            {salesState !== "ready" ? <SectionState state={salesState} name="Daily sales" onRetry={reload} /> : totals && (
              <>
                <div className="qr-cards">
                  <article><p>Net sales</p><strong>{formatPhp(totals.netSalesCentavos)}</strong><span>After successful refunds</span></article>
                  <article><p>Paid orders</p><strong>{totals.paidOrderCount}</strong><span>Confirmed payments only</span></article>
                  <article><p>Average order</p><strong>{formatPhp(totals.averageOrderValueCentavos)}</strong><span>Net sales per paid order</span></article>
                  <article><p>Refunds</p><strong>{formatPhp(totals.refundedCentavos)}</strong><span>{formatPhp(totals.refundPendingCentavos)} still on its way back</span></article>
                  <article><p>VAT collected</p><strong>{formatPhp(totals.vatAmountCentavos)}</strong><span>From {sales.receiptedOrderCount} issued {sales.receiptedOrderCount === 1 ? "receipt" : "receipts"}</span></article>
                  <article><p>Statutory discounts</p><strong>{formatPhp(totals.statutoryDiscountCentavos)}</strong><span>Senior and PWD benefit granted</span></article>
                  <article><p>Service charge</p><strong>{formatPhp(totals.serviceChargeCentavos)}</strong><span>Collected on these orders</span></article>
                </div>
                {sales.pendingReceiptCount > 0 && (
                  <p className="qr-note">{sales.pendingReceiptCount} paid {sales.pendingReceiptCount === 1 ? "order has" : "orders have"} no receipt yet, so the VAT figures do not cover {sales.pendingReceiptCount === 1 ? "it" : "them"}.</p>
                )}
                <BarList title="Net sales by day" bars={dayBars} emptyMessage="No sales in this range." />
                <div className="qr-table-wrap">
                  <table className="qr-table">
                    <caption className="qa-sr-only">Daily sales for {range.from} to {range.to}</caption>
                    <thead>
                      <tr><th scope="col">Date</th><th scope="col">Paid orders</th><th scope="col">Gross sales</th><th scope="col">Promotions</th><th scope="col">Statutory</th><th scope="col">Service charge</th><th scope="col">VAT</th><th scope="col">Refunds</th><th scope="col">Net sales</th></tr>
                    </thead>
                    <tbody>
                      {sales.days.map((day) => (
                        <tr key={day.date}>
                          <th scope="row">{formatReportDate(day.date)}</th>
                          <td>{day.totals.paidOrderCount}</td>
                          <td>{formatPhp(day.totals.grossCentavos)}</td>
                          <td>{formatPhp(day.totals.merchantDiscountCentavos)}</td>
                          <td>{formatPhp(day.totals.statutoryDiscountCentavos)}</td>
                          <td>{formatPhp(day.totals.serviceChargeCentavos)}</td>
                          <td>{formatPhp(day.totals.vatAmountCentavos)}</td>
                          <td>{formatPhp(day.totals.refundedCentavos)}</td>
                          <td>{formatPhp(day.totals.netSalesCentavos)}</td>
                        </tr>
                      ))}
                    </tbody>
                    <tfoot>
                      <tr>
                        <th scope="row">Total</th>
                        <td>{totals.paidOrderCount}</td>
                        <td>{formatPhp(totals.grossCentavos)}</td>
                        <td>{formatPhp(totals.merchantDiscountCentavos)}</td>
                        <td>{formatPhp(totals.statutoryDiscountCentavos)}</td>
                        <td>{formatPhp(totals.serviceChargeCentavos)}</td>
                        <td>{formatPhp(totals.vatAmountCentavos)}</td>
                        <td>{formatPhp(totals.refundedCentavos)}</td>
                        <td>{formatPhp(totals.netSalesCentavos)}</td>
                      </tr>
                    </tfoot>
                  </table>
                </div>
              </>
            )}
          </section>

          <section className="qr-section" aria-label="Sales breakdown">
            <div className="qr-section__head">
              <h2>Breakdown</h2>
              <label className="qr-dimension">
                <span className="qa-sr-only">Group sales by</span>
                <select value={dimension} onChange={(event) => { setDimension(event.target.value as SalesDimension); setPage(0); }}>
                  {DIMENSIONS.map((option) => <option key={option} value={option}>{DIMENSION_LABELS[option]}</option>)}
                </select>
              </label>
              <ExportLink href={`/api/reports/breakdown/export.csv?${query}&dimension=${dimension}`} label="Download breakdown CSV" disabled={breakdownState !== "ready"} />
            </div>
            {breakdownState !== "ready" ? <SectionState state={breakdownState} name="Breakdown" onRetry={reload} /> : breakdown && (
              breakdown.rows.length === 0 ? <p className="qr-section__state">No sales in this range.</p> : (
                <>
                  <BarList title={`Net sales by ${DIMENSION_LABELS[dimension].toLowerCase()}`} bars={breakdownBars} emptyMessage="No sales in this range." />
                  <div className="qr-table-wrap">
                    <table className="qr-table">
                      <caption className="qa-sr-only">Sales by {DIMENSION_LABELS[dimension].toLowerCase()}</caption>
                      <thead>
                        <tr><th scope="col">{DIMENSION_LABELS[dimension]}</th><th scope="col">Paid orders</th><th scope="col">Quantity</th><th scope="col">Gross sales</th><th scope="col">Discounts</th><th scope="col">Net sales</th><th scope="col">Share</th></tr>
                      </thead>
                      <tbody>
                        {breakdown.rows.map((row) => (
                          <tr key={row.label}>
                            <th scope="row">{row.label}</th>
                            <td>{row.paidOrderCount}</td>
                            <td>{row.quantity ?? "—"}</td>
                            <td>{formatPhp(row.grossCentavos)}</td>
                            <td>{formatPhp(row.discountCentavos)}</td>
                            <td>{formatPhp(row.netCentavos)}</td>
                            <td>{(row.shareBasisPoints / 100).toFixed(2)}%</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                  {breakdown.totalPages > 1 && (
                    <nav className="qr-pagination" aria-label="Breakdown pages">
                      <button type="button" className="qd-focusable" disabled={page === 0} onClick={() => setPage((value) => value - 1)}>Previous</button>
                      <span>Page {page + 1} of {breakdown.totalPages}</span>
                      <button type="button" className="qd-focusable" disabled={page + 1 >= breakdown.totalPages} onClick={() => setPage((value) => value + 1)}>Next</button>
                    </nav>
                  )}
                </>
              )
            )}
          </section>

          <section className="qr-section" aria-label="Payments and reconciliation">
            <div className="qr-section__head">
              <h2>Payments and reconciliation</h2>
              <ExportLink href={`/api/reports/payments/export.csv?${query}`} label="Download payments CSV" disabled={paymentsState !== "ready"} />
            </div>
            {paymentsState !== "ready" ? <SectionState state={paymentsState} name="Payments" onRetry={reload} /> : payments && (
              <>
                <div className="qr-cards">
                  <article><p>Collected</p><strong>{formatPhp(payments.collectedCentavos)}</strong><span>{payments.attemptCount} payment {payments.attemptCount === 1 ? "attempt" : "attempts"}</span></article>
                  <article><p>Refunded</p><strong>{formatPhp(payments.refundedCentavos)}</strong><span>{formatPhp(payments.refundPendingCentavos)} in progress</span></article>
                  <article><p>Net collected</p><strong>{formatPhp(payments.netCollectedCentavos)}</strong><span>Collected less refunds</span></article>
                </div>
                <div className="qr-table-wrap">
                  <table className="qr-table">
                    <caption className="qa-sr-only">Payments by method</caption>
                    <thead><tr><th scope="col">Method</th><th scope="col">Payments</th><th scope="col">Collected</th><th scope="col">Refunded</th><th scope="col">Net</th></tr></thead>
                    <tbody>
                      {payments.methods.length === 0 ? <tr><td colSpan={5}>No confirmed payments in this range.</td></tr> : payments.methods.map((row) => (
                        <tr key={row.method ?? "unrecorded"}>
                          <th scope="row">{methodLabel(row.method)}</th>
                          <td>{row.paidCount}</td>
                          <td>{formatPhp(row.collectedCentavos)}</td>
                          <td>{formatPhp(row.refundedCentavos)}</td>
                          <td>{formatPhp(row.netCentavos)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                <div className="qr-table-wrap">
                  <table className="qr-table">
                    <caption className="qa-sr-only">Payment attempts and refunds by status</caption>
                    <thead><tr><th scope="col">Status</th><th scope="col">Count</th><th scope="col">Amount</th></tr></thead>
                    <tbody>
                      {payments.statuses.map((row) => (
                        <tr key={`payment-${row.status}`}><th scope="row">Payment: {statusLabel(row.status)}</th><td>{row.count}</td><td>{formatPhp(row.amountCentavos)}</td></tr>
                      ))}
                      {payments.refunds.map((row) => (
                        <tr key={`refund-${row.status}`}><th scope="row">Refund: {statusLabel(row.status)}</th><td>{row.count}</td><td>{formatPhp(row.amountCentavos)}</td></tr>
                      ))}
                      {payments.statuses.length === 0 && payments.refunds.length === 0 && <tr><td colSpan={3}>Nothing to reconcile in this range.</td></tr>}
                    </tbody>
                  </table>
                </div>
                <p className="qr-note">QuickDish holds no provider fee or payout record, so reconcile the net figure against your PayMongo dashboard.</p>
              </>
            )}
          </section>

          <section className="qr-section" aria-label="Senior and PWD discounts">
            <div className="qr-section__head">
              <h2>Senior and PWD discounts</h2>
              <ExportLink href={`/api/reports/statutory-discounts/export.csv?${query}`} label="Download statutory CSV" disabled={statutoryState !== "ready"} />
            </div>
            {statutoryState !== "ready" ? <SectionState state={statutoryState} name="Statutory discounts" onRetry={reload} /> : statutory && (
              <>
                <div className="qr-cards">
                  <article><p>Claims</p><strong>{statutory.totals.claimCount}</strong><span>{statutory.totals.verifiedCount} verified, {statutory.totals.pendingCount} pending</span></article>
                  <article><p>Discount granted</p><strong>{formatPhp(statutory.totals.discountCentavos)}</strong><span>20% of the eligible base</span></article>
                  <article><p>VAT-exempt sales</p><strong>{formatPhp(statutory.totals.vatExemptCentavos)}</strong><span>Removed before the discount</span></article>
                </div>
                <div className="qr-table-wrap">
                  <table className="qr-table">
                    <caption className="qa-sr-only">Claims by type and verification status</caption>
                    <thead><tr><th scope="col">Claim type</th><th scope="col">Status</th><th scope="col">Claims</th><th scope="col">Discount</th><th scope="col">VAT-exempt</th></tr></thead>
                    <tbody>
                      {statutory.claims.length === 0 ? <tr><td colSpan={5}>No claims in this range.</td></tr> : statutory.claims.map((row) => (
                        <tr key={`${row.claimType}-${row.status}`}>
                          <th scope="row">{row.claimType === "SENIOR_CITIZEN" ? "Senior citizen" : "PWD"}</th>
                          <td>{statusLabel(row.status)}</td>
                          <td>{row.claimCount}</td>
                          <td>{formatPhp(row.discountCentavos)}</td>
                          <td>{formatPhp(row.vatExemptCentavos)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </>
            )}
          </section>
        </>
      )}

      <aside className="qr-help"><Lightbulb aria-hidden="true" /><span>A sale counts from the moment its payment is confirmed, so these totals match the receipts you issued.</span></aside>
    </div>
  );
}
