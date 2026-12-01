"use client";

import { useCallback, useEffect, useState } from "react";
import type { FormEvent } from "react";
import { promotionAnalyticsSchema } from "./promotion-schemas";
import type { Promotion, PromotionAnalytics as PromotionAnalyticsResult } from "./promotion-schemas";

type Props = {
  promotion: Promotion;
  onClose: () => void;
};

type LoadState = "loading" | "ready" | "error";

const MANILA = "Asia/Manila";
const DEFAULT_DAYS = 30;

function pesoLabel(centavos: number): string {
  return `₱${(centavos / 100).toLocaleString("en-PH", { minimumFractionDigits: 2 })}`;
}

function countLabel(value: number): string {
  return value.toLocaleString("en-PH");
}

/** Today where the restaurant is, because a business day is a Manila day and not a browser day. */
function manilaToday(): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: MANILA, year: "numeric", month: "2-digit", day: "2-digit" })
    .format(new Date());
}

function shiftDays(isoDate: string, days: number): string {
  const [year = 2026, month = 1, day = 1] = isoDate.split("-").map(Number);
  const shifted = new Date(Date.UTC(year, month - 1, day));
  shifted.setUTCDate(shifted.getUTCDate() + days);
  return shifted.toISOString().slice(0, 10);
}

function dayLabel(isoDate: string): string {
  const [year = 2026, month = 1, day = 1] = isoDate.split("-").map(Number);
  return new Intl.DateTimeFormat("en-PH", { timeZone: "UTC", month: "short", day: "numeric", year: "numeric" })
    .format(new Date(Date.UTC(year, month - 1, day)));
}

function publishedLabel(publishedAt: string | null): string {
  if (publishedAt === null) return "Never published";
  return new Intl.DateTimeFormat("en-PH", {
    timeZone: MANILA,
    month: "short",
    day: "numeric",
    year: "numeric",
    hour: "numeric",
    minute: "2-digit",
  }).format(new Date(publishedAt));
}

/**
 * One campaign's results: what the orders that carried it were worth, with every metric defined on screen.
 *
 * The figures are attributable and the wording says so. QuickDish cannot know what a diner would have ordered
 * without the promotion, so nothing here is called revenue generated, an increase or an uplift.
 */
export function PromotionAnalytics({ promotion, onClose }: Props) {
  const today = manilaToday();
  const [from, setFrom] = useState(() => shiftDays(today, -(DEFAULT_DAYS - 1)));
  const [to, setTo] = useState(today);
  const [requested, setRequested] = useState<{ from: string; to: string }>({
    from: shiftDays(today, -(DEFAULT_DAYS - 1)),
    to: today,
  });
  const [attempt, setAttempt] = useState(0);
  const [answered, setAnswered] = useState<{ key: string; result: PromotionAnalyticsResult }>();
  const [refused, setRefused] = useState("");
  const [rangeError, setRangeError] = useState("");
  // Which request the screen is showing, so an answer for days the administrator has
  // already moved away from is never displayed and loading stays derived, not stored.
  const key = `${requested.from}:${requested.to}:${attempt}`;

  const load = useCallback(async (window: { from: string; to: string }, requestKey: string, signal: AbortSignal) => {
    try {
      const response = await fetch(
        `/api/promotions/${promotion.id}/analytics?from=${window.from}&to=${window.to}`,
        { cache: "no-store", signal },
      );
      if (!response.ok) throw new Error("The results could not be read.");
      const parsed = promotionAnalyticsSchema.safeParse(await response.json());
      if (!parsed.success) throw new Error("The results were not understood.");
      if (signal.aborted) return;
      setAnswered({ key: requestKey, result: parsed.data });
    } catch (problem) {
      if (signal.aborted || (problem instanceof DOMException && problem.name === "AbortError")) return;
      setRefused(requestKey);
    }
  }, [promotion.id]);

  useEffect(() => {
    // Deferred by a timer, like the promotion list, so the effect itself sets no state; the
    // request is also aborted when the administrator picks other days or leaves the screen.
    const controller = new AbortController();
    const timer = window.setTimeout(() => { void load(requested, key, controller.signal); }, 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [key, load, requested]);

  function apply(event: FormEvent) {
    event.preventDefault();
    if (from > to) {
      setRangeError("The first day must not be after the last day.");
      return;
    }
    setRangeError("");
    setRequested({ from, to });
  }

  const loaded = answered?.key === key ? answered.result : undefined;
  const state: LoadState = loaded !== undefined ? "ready" : refused === key ? "error" : "loading";
  const empty = loaded !== undefined && loaded.totals.paidOrders === 0;

  return <section className="qp-analytics" aria-labelledby="qp-analytics-title">
    <header className="qp-header">
      <div>
        <h1 id="qp-analytics-title" className="qd-title-accent">Results</h1>
        <p>{promotion.name} · {dayLabel(requested.from)} – {dayLabel(requested.to)}, restaurant time (Asia/Manila)</p>
      </div>
      <button type="button" className="qp-button qp-button--quiet" onClick={onClose}>Back to promotions</button>
    </header>

    <form className="qp-analytics__range" onSubmit={apply}>
      <label htmlFor="qp-analytics-from">First day<input id="qp-analytics-from" type="date" value={from} max={today} onChange={(event) => setFrom(event.target.value)} /></label>
      <label htmlFor="qp-analytics-to">Last day<input id="qp-analytics-to" type="date" value={to} max={today} onChange={(event) => setTo(event.target.value)} /></label>
      <button type="submit" className="qp-button qp-button--primary">Show these days</button>
      {rangeError ? <p className="qp-alert" role="alert">{rangeError}</p> : null}
    </form>

    {state === "loading" ? <p className="qp-state" role="status">Loading results…</p> : null}
    {state === "error" ? <section className="qp-state" role="alert">
      <h2>Results could not load</h2>
      <p>Check the connection and try again.</p>
      <button type="button" className="qp-button qp-button--quiet" onClick={() => setAttempt((value) => value + 1)}>Try again</button>
    </section> : null}
    {empty ? <section className="qp-state qp-empty">
      <div aria-hidden="true">0</div>
      <h2>No paid orders in these days</h2>
      <p>Only orders a guest paid for, or that this promotion made free, are counted. Choose other days to look again.</p>
    </section> : null}

    {loaded !== undefined && !empty ? <>
      <dl className="qp-metrics">
        <div>
          <dt>Paid orders with this promotion</dt>
          <dd><strong>{countLabel(loaded.totals.paidOrders)}</strong><small>Orders a guest paid for, or that this promotion made free. A checkout still in progress is not counted.</small></dd>
        </div>
        <div>
          <dt>Sales from promoted orders</dt>
          <dd><strong>{pesoLabel(loaded.totals.paidSalesCentavos)}</strong><small>What guests paid for those orders. It is the value of orders that carried this promotion, not an increase caused by it.</small></dd>
        </div>
        <div>
          <dt>Average paid order</dt>
          <dd><strong>{pesoLabel(loaded.totals.averagePaidOrderCentavos)}</strong><small>Sales from promoted orders divided by the number of those orders.</small></dd>
        </div>
        <div>
          <dt>Menu value before discounts</dt>
          <dd><strong>{pesoLabel(loaded.totals.catalogGrossCentavos)}</strong><small>What those orders were worth at menu prices.</small></dd>
        </div>
        <div>
          <dt>Discount from this promotion</dt>
          <dd><strong>{pesoLabel(loaded.totals.promotionDiscountCentavos)}</strong><small>What this campaign alone took off those orders.</small></dd>
        </div>
        <div>
          <dt>Discount from all promotions</dt>
          <dd><strong>{pesoLabel(loaded.totals.merchantDiscountCentavos)}</strong><small>What every restaurant promotion on those orders took off together, including this one.</small></dd>
        </div>
        <div>
          <dt>Sales after promotions</dt>
          <dd><strong>{pesoLabel(loaded.totals.salesAfterMerchantPromotionCentavos)}</strong><small>Menu value less every restaurant promotion. Senior Citizen and PWD rules are then applied to this amount.</small></dd>
        </div>
        <div>
          <dt>Senior Citizen and PWD discounts</dt>
          <dd><strong>{pesoLabel(loaded.totals.statutoryDiscountCentavos)}</strong><small>The VAT exemption and legal discount of those orders. It is a legal entitlement, not a cost of this promotion.</small></dd>
        </div>
      </dl>

      <section className="qp-breakdown" aria-labelledby="qp-analytics-revisions">
        <h3 id="qp-analytics-revisions">Versions guests ordered under</h3>
        <table>
          <caption>Each published version of this promotion that a paid order carried.</caption>
          <thead><tr><th scope="col">Version</th><th scope="col">Name when published</th><th scope="col">Published</th><th scope="col" className="qp-amount">Paid orders</th><th scope="col" className="qp-amount">Discount given</th><th scope="col" className="qp-amount">Sales from promoted orders</th></tr></thead>
          <tbody>{loaded.revisions.map((revision) => <tr key={revision.revision}>
            <th scope="row">Revision {revision.revision}</th>
            <td>{revision.name}</td>
            <td>{publishedLabel(revision.publishedAt)}</td>
            <td className="qp-amount">{countLabel(revision.paidOrders)}</td>
            <td className="qp-amount">{pesoLabel(revision.promotionDiscountCentavos)}</td>
            <td className="qp-amount">{pesoLabel(revision.paidSalesCentavos)}</td>
          </tr>)}</tbody>
        </table>
      </section>

      <section className="qp-breakdown" aria-labelledby="qp-analytics-products">
        <h3 id="qp-analytics-products">Items in promoted orders</h3>
        <table>
          <caption>Most ordered first. Discount given is what this promotion took off the lines of that item, so an item it did not discount shows ₱0.00.</caption>
          <thead><tr><th scope="col">Item</th><th scope="col" className="qp-amount">Quantity</th><th scope="col" className="qp-amount">Discount given</th></tr></thead>
          <tbody>{loaded.products.map((product) => <tr key={product.productId}>
            <th scope="row">{product.name}</th>
            <td className="qp-amount">{countLabel(product.quantity)}</td>
            <td className="qp-amount">{pesoLabel(product.promotionDiscountCentavos)}</td>
          </tr>)}</tbody>
        </table>
      </section>

      <section className="qp-breakdown" aria-labelledby="qp-analytics-tables">
        <h3 id="qp-analytics-tables">Tables</h3>
        <table>
          <caption>Most paid orders first. A table is named as the newest of those orders stored it.</caption>
          <thead><tr><th scope="col">Table</th><th scope="col" className="qp-amount">Paid orders</th><th scope="col" className="qp-amount">Discount given</th><th scope="col" className="qp-amount">Sales from promoted orders</th></tr></thead>
          <tbody>{loaded.tables.map((table) => <tr key={table.tableId}>
            <th scope="row">{table.label}</th>
            <td className="qp-amount">{countLabel(table.paidOrders)}</td>
            <td className="qp-amount">{pesoLabel(table.promotionDiscountCentavos)}</td>
            <td className="qp-amount">{pesoLabel(table.paidSalesCentavos)}</td>
          </tr>)}</tbody>
        </table>
      </section>
    </> : null}

    <p className="qp-hint">QuickDish does not report a redemption rate, new or returning guests, branch comparison, or how much a promotion increased sales. Guests order anonymously, there is one location, and a claim about what would have happened without the promotion cannot be measured from order data.</p>
  </section>;
}
