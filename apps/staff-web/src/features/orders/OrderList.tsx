"use client";

import type { components } from "@quickdish/api-client";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useKitchenEvents } from "../kitchen/useKitchenEvents";
import { adminRequest } from "../shared/admin-api";
import { staffOrderDetailSchema, staffOrderPageSchema } from "../shared/admin-schemas";
import { OrderDetailsDialog } from "./OrderDetailsDialog";
import { OrderFilterPanel } from "./OrderFilterPanel";
import { OrderHistoryTable } from "./OrderHistoryTable";
import { OrderPageHeader } from "./OrderPageHeader";
import { OrderPageSummary } from "./OrderPageSummary";
import { sortOrdersNewestFirst, summarizeOrders, validateDateRange } from "./order-view";

type Page = components["schemas"]["StaffOrderPage"];
type Detail = components["schemas"]["StaffOrderDetail"];
type ViewState = "loading" | "ready" | "error";

const LIVE_REFRESH_DELAY_MS = 75;
const SEARCH_DELAY_MS = 300;
const SAFETY_REFRESH_INTERVAL_MS = 30_000;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export interface InitialOrderFilters {
  query?: string;
  status?: string;
  from?: string;
  to?: string;
  page?: number;
}

export function OrderList({ initialOrderId, initialFilters = {} }: Readonly<{
  initialOrderId?: string;
  initialFilters?: InitialOrderFilters;
}>) {
  const [result, setResult] = useState<Page>();
  const [state, setState] = useState<ViewState>("loading");
  const [searchDraft, setSearchDraft] = useState(initialFilters.query ?? "");
  const [search, setSearch] = useState(initialFilters.query ?? "");
  const [status, setStatus] = useState(initialFilters.status ?? "");
  const [from, setFrom] = useState(initialFilters.from ?? "");
  const [to, setTo] = useState(initialFilters.to ?? "");
  const [page, setPage] = useState(initialFilters.page ?? 0);
  const [detail, setDetail] = useState<Detail>();
  const [detailTarget, setDetailTarget] = useState<string>();
  const [detailError, setDetailError] = useState(false);
  const [lastUpdated, setLastUpdated] = useState<Date>();
  const [refreshError, setRefreshError] = useState(false);
  const loadedQuery = useRef<string | undefined>(undefined);
  const listRequestVersion = useRef(0);
  const detailRequestVersion = useRef(0);
  const detailId = useRef<string | undefined>(undefined);
  const initialOpened = useRef(false);
  const refreshTimer = useRef<number | undefined>(undefined);
  const dateError = validateDateRange(from, to);

  useEffect(() => {
    const timer = window.setTimeout(() => setSearch(searchDraft), SEARCH_DELAY_MS);
    return () => window.clearTimeout(timer);
  }, [searchDraft]);

  const load = useCallback(async (signal?: AbortSignal) => {
    if (validateDateRange(from, to)) return;
    const requestVersion = ++listRequestVersion.current;
    const query = new URLSearchParams({ page: String(page), size: "20" });
    if (search.trim()) query.set("query", search.trim());
    if (status) query.set("status", status);
    if (from) query.set("from", from);
    if (to) query.set("to", to);
    try {
      const next = await adminRequest(`/api/orders/list?${query}`, staffOrderPageSchema, { signal });
      if (requestVersion !== listRequestVersion.current) return;
      loadedQuery.current = query.toString();
      setResult(next);
      setLastUpdated(new Date());
      setRefreshError(false);
      setState("ready");
    } catch (error) {
      if (requestVersion !== listRequestVersion.current) return;
      if (error instanceof Error && error.name === "AbortError") return;
      // A background refresh (the 30s poll or an SSE-triggered reload) that fails keeps the orders already
      // shown and surfaces a stale banner; only the first-ever load blanks the table with the error state.
      // A failure for a different filter or page than the one shown must not leave the old results on screen.
      if (loadedQuery.current === query.toString()) setRefreshError(true);
      else {
        loadedQuery.current = undefined;
        setRefreshError(false);
        setState("error");
      }
    }
  }, [from, page, search, status, to]);

  const loadRef = useRef(load);
  useEffect(() => { loadRef.current = load; }, [load]);

  const loadDetail = useCallback(async (id: string, refreshing = false) => {
    const requestVersion = ++detailRequestVersion.current;
    setDetailError(false);
    // Only opening an order blanks the panel. A refresh of the order already shown keeps it, because the dialog
    // is rendered from `detail` and blanking it would unmount whatever is open on top of it - which, just after a
    // refund, is the result panel carrying the amount and the diner's claim link.
    if (!refreshing) setDetail(undefined);
    try {
      const next = await adminRequest(`/api/orders/${id}`, staffOrderDetailSchema);
      if (requestVersion !== detailRequestVersion.current || detailId.current !== id) return;
      setDetail(next);
    } catch {
      if (requestVersion === detailRequestVersion.current && detailId.current === id) setDetailError(true);
    }
  }, []);

  const scheduleRefresh = useCallback(() => {
    if (refreshTimer.current !== undefined) window.clearTimeout(refreshTimer.current);
    refreshTimer.current = window.setTimeout(() => {
      refreshTimer.current = undefined;
      void loadRef.current();
      if (detailId.current) void loadDetail(detailId.current, true);
    }, LIVE_REFRESH_DELAY_MS);
  }, [loadDetail]);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [load]);

  useEffect(() => {
    if (initialOpened.current || !initialOrderId || !UUID.test(initialOrderId)) return;
    initialOpened.current = true;
    const timer = window.setTimeout(() => open(initialOrderId), 0);
    return () => window.clearTimeout(timer);
  // The valid deep link opens once; later URL updates must not reopen it.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [initialOrderId]);

  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    const setOrDelete = (key: string, value: string) => value ? params.set(key, value) : params.delete(key);
    setOrDelete("query", search);
    setOrDelete("status", status);
    setOrDelete("from", from);
    setOrDelete("to", to);
    if (page > 0) params.set("page", String(page));
    else params.delete("page");
    const next = `${window.location.pathname}${params.size ? `?${params}` : ""}`;
    window.history.replaceState(window.history.state, "", next);
  }, [from, page, search, status, to]);

  useEffect(() => {
    const interval = window.setInterval(scheduleRefresh, SAFETY_REFRESH_INTERVAL_MS);
    return () => {
      window.clearInterval(interval);
      if (refreshTimer.current !== undefined) window.clearTimeout(refreshTimer.current);
    };
  }, [scheduleRefresh]);

  const connection = useKitchenEvents(scheduleRefresh, scheduleRefresh);
  const items = useMemo(() => sortOrdersNewestFirst(result?.items ?? []), [result]);
  const counts = useMemo(() => summarizeOrders(items), [items]);
  const filtered = Boolean(searchDraft.trim() || status || from || to);

  function updateUrlOrder(id?: string) {
    const params = new URLSearchParams(window.location.search);
    if (id) params.set("order", id);
    else params.delete("order");
    window.history.replaceState(window.history.state, "", `${window.location.pathname}${params.size ? `?${params}` : ""}`);
  }

  function open(id: string) {
    detailId.current = id;
    setDetailTarget(id);
    updateUrlOrder(id);
    void loadDetail(id);
  }

  function closeDetail() {
    detailId.current = undefined;
    detailRequestVersion.current += 1;
    setDetail(undefined);
    setDetailTarget(undefined);
    setDetailError(false);
    updateUrlOrder();
  }

  function clearFilters() {
    setSearchDraft("");
    setSearch("");
    setStatus("");
    setFrom("");
    setTo("");
    setPage(0);
  }

  function retryList() {
    setRefreshError(false);
    setState("loading");
    void load();
  }

  return (
    <section className="qo-workspace" aria-labelledby="orders-page-title">
      <OrderPageHeader connection={connection} lastUpdated={lastUpdated} />
      {state === "ready" ? <OrderPageSummary counts={counts} /> : <div className="qo-summary qo-summary--loading" aria-hidden="true" />}
      <OrderFilterPanel
        search={searchDraft}
        status={status}
        from={from}
        to={to}
        dateError={dateError}
        onSearchChange={(value) => { setSearchDraft(value); setPage(0); }}
        onStatusChange={(value) => { setStatus(value); setPage(0); }}
        onFromChange={(value) => { setFrom(value); setPage(0); }}
        onToChange={(value) => { setTo(value); setPage(0); }}
        onClear={clearFilters}
      />
      {connection === "reconnecting" || connection === "offline" ? (
        <div className="qo-live-warning" role="status">
          <strong>Live updates interrupted</strong>
          <span>The order list may not show the latest changes. {connection === "reconnecting" ? "Reconnecting..." : "Check the connection and try again."}</span>
        </div>
      ) : null}
      {refreshError ? (
        <div className="qo-detail-error qo-refresh-error" role="alert">
          <span><strong>Orders could not be refreshed.</strong> The current orders remain visible.</span>
          <button type="button" onClick={() => void load()}>Retry</button>
        </div>
      ) : null}
      {detailError ? (
        <div className="qo-detail-error" role="alert">
          <span><strong>Order details could not be loaded.</strong> Check the connection and try again.</span>
          {detailTarget ? <button type="button" onClick={() => void loadDetail(detailTarget)}>Retry</button> : null}
        </div>
      ) : null}
      <OrderHistoryTable
        state={state}
        result={result}
        items={items}
        filtered={filtered}
        page={page}
        onOpen={open}
        onRetry={retryList}
        onClear={clearFilters}
        onPageChange={setPage}
      />
      {detail ? <OrderDetailsDialog detail={detail} onClose={closeDetail} onRefreshed={scheduleRefresh} /> : null}
    </section>
  );
}
