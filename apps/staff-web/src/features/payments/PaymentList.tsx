"use client";

import type { components } from "@quickdish/api-client";
import { Bell, CalendarDays, Download, Lightbulb, ReceiptText, Search } from "lucide-react";
import Link from "next/link";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { adminRequest } from "../shared/admin-api";
import { categoryPageSchema, paymentAttentionPageSchema, productPageSchema, staffOrderDetailSchema, staffPaymentPageSchema } from "../shared/admin-schemas";
import { PaymentActivityList } from "./PaymentActivityList";
import { PaymentDetailsPanel } from "./PaymentDetailsPanel";
import { PaymentSummaryCards } from "./PaymentSummaryCards";
import { buildPaymentCsv, dateRangeForPreset, filterCounts, paymentSubjectLabel } from "./payment-view";
import type { DatePreset, PaymentAttentionRow, PaymentGroup } from "./payment-view";

type Page = components["schemas"]["StaffPaymentPage"];
type Payment = components["schemas"]["StaffPayment"];
type Detail = components["schemas"]["StaffOrderDetail"];
type ViewState = "loading" | "ready" | "error";
type RestaurantState = "loading" | "open" | "closed" | "unknown";

const SEARCH_DELAY_MS = 250;

function PaymentSkeleton() {
  return (
    <div className="qp-loading" role="status" aria-label="Loading payments" aria-busy="true">
      <div className="qp-loading__summary">{Array.from({ length: 4 }, (_, index) => <span key={index} />)}</div>
      <div className="qp-loading__body"><span /><span /><span /><span /></div>
    </div>
  );
}

function statusText(state: RestaurantState): string {
  if (state === "loading") return "Checking status";
  if (state === "open") return "Restaurant open";
  if (state === "closed") return "Menu not ready";
  return "Status unavailable";
}

function appendFilters(params: URLSearchParams, group: PaymentGroup, query: string, range: { from: string; to: string }) {
  // ATTENTION is this screen's own view over the queue the API answers separately, not a status the list knows.
  if (group && group !== "ATTENTION") params.set("group", group);
  if (query.trim()) params.set("query", query.trim());
  if (range.from) params.set("from", range.from);
  if (range.to) params.set("to", range.to);
}

export function PaymentWorkspace() {
  const [result, setResult] = useState<Page>();
  const [state, setState] = useState<ViewState>("loading");
  const [group, setGroup] = useState<PaymentGroup>("");
  const [queryInput, setQueryInput] = useState("");
  const [query, setQuery] = useState("");
  const [preset, setPreset] = useState<DatePreset>("today");
  const initialRange = useMemo(() => dateRangeForPreset("today"), []);
  const [customFrom, setCustomFrom] = useState(initialRange.from);
  const [customTo, setCustomTo] = useState(initialRange.to);
  const [page, setPage] = useState(0);
  const [selectedId, setSelectedId] = useState<string>();
  const [detail, setDetail] = useState<Detail>();
  const [detailState, setDetailState] = useState<ViewState>("loading");
  const [restaurantState, setRestaurantState] = useState<RestaurantState>("loading");
  const [notice, setNotice] = useState("");
  const [exporting, setExporting] = useState(false);
  const [attention, setAttention] = useState<readonly PaymentAttentionRow[]>([]);
  const listVersion = useRef(0);
  const detailVersion = useRef(0);

  const range = useMemo(() => preset === "custom" ? { from: customFrom, to: customTo } : dateRangeForPreset(preset), [customFrom, customTo, preset]);

  const buildListUrl = useCallback((targetPage: number, size = 20, searchQuery = query) => {
    const params = new URLSearchParams({ page: String(targetPage), size: String(size) });
    appendFilters(params, group, searchQuery, range);
    return `/api/payments/list?${params}`;
  }, [group, query, range]);

  const loadPayments = useCallback(async (signal?: AbortSignal) => {
    const version = ++listVersion.current;
    try {
      const next = await adminRequest(buildListUrl(page), staffPaymentPageSchema, { signal });
      if (version !== listVersion.current) return;
      setSelectedId((current) => next.items.some(({ id }) => id === current) ? current : next.items[0]?.id);
      setResult(next);
      setState("ready");
    } catch (error) {
      if (version !== listVersion.current || (error instanceof Error && error.name === "AbortError")) return;
      setState("error");
    }
  }, [buildListUrl, page]);

  /**
   * The payments somebody has to act on, which the API decides from the payment and its subject rather than from
   * a status: a stale checkout, a failed attempt with nothing paid since, and a share's payment as well as an
   * order's. A queue that cannot be read is not an error on this screen — the list behind it still works.
   */
  const loadAttention = useCallback(async (signal?: AbortSignal) => {
    try {
      const page = await adminRequest("/api/payments/attention?page=0&size=100", paymentAttentionPageSchema, { signal });
      if (signal?.aborted) return;
      setAttention(page.items);
    } catch {
      setAttention([]);
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void loadAttention(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [loadAttention]);

  useEffect(() => {
    const timer = window.setTimeout(() => { setQuery(queryInput); setPage(0); }, SEARCH_DELAY_MS);
    return () => window.clearTimeout(timer);
  }, [queryInput]);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void loadPayments(controller.signal), 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [loadPayments]);

  useEffect(() => {
    const controller = new AbortController();
    async function loadRestaurantStatus() {
      const [categories, products] = await Promise.allSettled([
        adminRequest("/api/catalog/categories?page=0&size=100", categoryPageSchema, { signal: controller.signal }),
        adminRequest("/api/catalog/products?page=0&size=100", productPageSchema, { signal: controller.signal }),
      ]);
      if (controller.signal.aborted) return;
      if (categories.status !== "fulfilled" || products.status !== "fulfilled") {
        setRestaurantState("unknown");
        return;
      }
      const availableCategories = new Set(categories.value.items.filter((category) => category.available).map((category) => category.id));
      setRestaurantState(products.value.items.some((product) => product.available && availableCategories.has(product.categoryId)) ? "open" : "closed");
    }
    void loadRestaurantStatus();
    return () => controller.abort();
  }, []);

  const selectedPayment = result?.items.find(({ id }) => id === selectedId);

  useEffect(() => {
    // A share of a tab names no order, so there is no order detail to read for it.
    if (!selectedPayment?.orderId) return;
    const orderId = selectedPayment.orderId;
    const timer = window.setTimeout(() => {
      const version = ++detailVersion.current;
      setDetail(undefined);
      setDetailState("loading");
      void adminRequest(`/api/orders/${orderId}`, staffOrderDetailSchema)
        .then((next) => {
          if (version === detailVersion.current) { setDetail(next); setDetailState("ready"); }
        })
        .catch(() => { if (version === detailVersion.current) setDetailState("error"); });
    }, 0);
    return () => window.clearTimeout(timer);
  }, [selectedPayment]);

  const selectPayment = useCallback((payment: Payment) => {
    setDetail(undefined);
    setDetailState("loading");
    setSelectedId(payment.id);
    setNotice(`Selected payment for ${paymentSubjectLabel(payment)}`);
  }, []);

  const copyReference = useCallback(async () => {
    if (!selectedPayment) return;
    const reference = selectedPayment.providerPaymentId ?? selectedPayment.providerSessionId;
    if (!reference) return;
    try {
      await navigator.clipboard.writeText(reference);
      setNotice("Transaction reference copied");
    } catch {
      setNotice("Transaction reference could not be copied");
    }
  }, [selectedPayment]);

  const exportPayments = useCallback(async () => {
    setExporting(true);
    setNotice("");
    try {
      const exported: Payment[] = [];
      let targetPage = 0;
      let totalPages = 1;
      do {
        const next = await adminRequest(buildListUrl(targetPage, 100, queryInput), staffPaymentPageSchema);
        exported.push(...next.items);
        totalPages = next.totalPages;
        targetPage += 1;
      } while (targetPage < totalPages);
      const blob = new Blob([buildPaymentCsv(exported)], { type: "text/csv;charset=utf-8" });
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement("a");
      anchor.href = url;
      anchor.download = `quickdish-payments-${range.from || "all"}-to-${range.to || "all"}.csv`;
      anchor.click();
      URL.revokeObjectURL(url);
      setNotice(`Exported ${exported.length} payment record${exported.length === 1 ? "" : "s"}`);
    } catch {
      setNotice("Payment records could not be exported");
    } finally {
      setExporting(false);
    }
  }, [buildListUrl, queryInput, range]);

  function clearFilters() {
    setGroup("");
    setQueryInput("");
    setQuery("");
    setPreset("today");
    setPage(0);
  }

  const counts = result ? filterCounts(result.summary) : undefined;
  const hasAttention = attention.length > 0;
  const attentionById = useMemo(() => new Map(attention.map((row) => [row.paymentId, row])), [attention]);
  // The Needs-attention filter is this screen's own view over the queue: the rows of the list the API has named,
  // rather than a second list with a shape of its own.
  const visible = useMemo(
    () => (group === "ATTENTION" ? (result?.items ?? []).filter((payment) => attentionById.has(payment.id)) : result?.items ?? []),
    [attentionById, group, result],
  );

  return (
    <div className="qp-workspace">
      <header className="qp-header">
        <div className="qp-header__titles"><h1 className="qd-title-accent">Your payments</h1><p>Every order. Every payment. All in view.</p></div>
        <div className="qp-header__actions">
          <p className="qp-open-status" data-state={restaurantState}><span aria-hidden="true" />{statusText(restaurantState)}</p>
          <Link className="qp-bell qd-focusable" href="/orders" aria-label="Open orders and notifications"><Bell aria-hidden="true" />{hasAttention && <span aria-hidden="true" />}</Link>
          <label className="qp-date-select"><CalendarDays aria-hidden="true" /><span className="qa-sr-only">Payment date range</span><select value={preset} onChange={(event) => { setPreset(event.target.value as DatePreset); setPage(0); }}><option value="today">Today</option><option value="7-days">Last 7 days</option><option value="30-days">Last 30 days</option><option value="custom">Custom</option></select></label>
          <button type="button" className="qp-export qd-focusable" aria-label="Export payment records" disabled={exporting || state !== "ready"} onClick={() => void exportPayments()}><Download aria-hidden="true" />{exporting ? "Exporting…" : "Export"}</button>
        </div>
      </header>

      {preset === "custom" && <div className="qp-custom-dates"><label>From<input type="date" value={customFrom} max={customTo || undefined} onChange={(event) => { setCustomFrom(event.target.value); setPage(0); }} /></label><label>To<input type="date" value={customTo} min={customFrom || undefined} onChange={(event) => { setCustomTo(event.target.value); setPage(0); }} /></label></div>}

      {state === "loading" && <PaymentSkeleton />}
      {state === "error" && <section className="qp-state" role="alert"><h2>Payments could not be loaded</h2><p>Check the connection and try again.</p><button type="button" onClick={() => { setState("loading"); void loadPayments(); }}>Retry</button></section>}

      {state === "ready" && result && <>
        <PaymentSummaryCards summary={result.summary} today={preset === "today"} />
        <section className="qp-toolbar" aria-label="Search and filter payments">
          <label className="qp-search"><Search aria-hidden="true" /><span className="qa-sr-only">Search payments</span><input type="search" aria-label="Search payments" placeholder="Search order or transaction..." value={queryInput} onChange={(event) => setQueryInput(event.target.value)} /></label>
          <div className="qp-filters" aria-label="Payment status filters">
            <button type="button" aria-pressed={group === ""} onClick={() => { setGroup(""); setPage(0); }}>All <span>{counts?.all ?? 0}</span></button>
            <button type="button" aria-pressed={group === "SUCCESSFUL"} onClick={() => { setGroup("SUCCESSFUL"); setPage(0); }}>Successful <span>{counts?.successful ?? 0}</span></button>
            <button type="button" aria-pressed={group === "PENDING"} onClick={() => { setGroup("PENDING"); setPage(0); }}>Pending <span>{counts?.pending ?? 0}</span></button>
            <button type="button" aria-pressed={group === "FAILED"} onClick={() => { setGroup("FAILED"); setPage(0); }}>Failed <span>{counts?.failed ?? 0}</span></button>
            <button type="button" aria-pressed={group === "ATTENTION"} onClick={() => { setGroup("ATTENTION"); setPage(0); }}>Needs attention <span>{attention.length}</span></button>
          </div>
        </section>

        {visible.length === 0 ? <section className="qp-state qp-state--empty"><ReceiptText className="qp-state__icon" aria-hidden="true" /><h2>{group === "ATTENTION" ? "Nothing needs attention" : "No payments found"}</h2><p>{group === "ATTENTION" ? "Every payment in this date range has been resolved." : "Try another search, status, or date range."}</p><button type="button" onClick={clearFilters}>Clear filters</button></section> : <>
          <div className="qp-content">
            <PaymentActivityList payments={visible} selectedId={selectedId} onSelect={selectPayment} />
            <PaymentDetailsPanel
              payment={selectedPayment}
              detail={detail}
              detailLoading={detailState === "loading"}
              detailError={detailState === "error"}
              {...(selectedPayment && attentionById.get(selectedPayment.id) ? { attention: attentionById.get(selectedPayment.id)! } : {})}
              onCopy={() => void copyReference()}
              onRefresh={() => void loadPayments()}
              onActed={() => { void loadPayments(); void loadAttention(); }}
            />
          </div>
          {result.totalPages > 1 && <nav className="qp-pagination" aria-label="Payment pages"><button type="button" disabled={page === 0} onClick={() => setPage((value) => value - 1)}>Previous</button><span>Page {page + 1} of {result.totalPages}</span><button type="button" disabled={page + 1 >= result.totalPages} onClick={() => setPage((value) => value + 1)}>Next</button></nav>}
        </>}
      </>}

      <p className="qp-announcement" role="status" aria-label="Payment update">{notice}</p>
      <aside className="qp-help"><Lightbulb aria-hidden="true" /><span>Payments are collected at checkout. This page is for tracking and receipts.</span></aside>
    </div>
  );
}

export const PaymentList = PaymentWorkspace;
