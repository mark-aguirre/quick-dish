"use client";

import type { components } from "@quickdish/api-client";
import { useCallback, useEffect, useRef, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { adminRequest } from "../shared/admin-api";
import { staffOrderDetailSchema, staffOrderPageSchema } from "../shared/admin-schemas";
import { formatManilaDateTime, formatPhp } from "../shared/format";
import { useKitchenEvents } from "../kitchen/useKitchenEvents";
import type { KitchenConnection } from "../kitchen/useKitchenEvents";
import { StaffStatusBadge, statusPresentation } from "../../components/StaffStatusBadge";

type Page = components["schemas"]["StaffOrderPage"];
type Detail = components["schemas"]["StaffOrderDetail"];
type ViewState = "loading" | "ready" | "error";

const statuses = ["AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED"] as const;
const LIVE_REFRESH_DELAY_MS = 75;
const SAFETY_REFRESH_INTERVAL_MS = 30_000;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function connectionLabel(connection: KitchenConnection): string {
  if (connection === "connected") return "Live updates on";
  if (connection === "reconnecting") return "Reconnecting…";
  return "Connecting…";
}

export function OrderList({ initialOrderId }: Readonly<{ initialOrderId?: string }>) {
  const [result, setResult] = useState<Page>();
  const [state, setState] = useState<ViewState>("loading");
  const [status, setStatus] = useState("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [page, setPage] = useState(0);
  const [detail, setDetail] = useState<Detail>();
  const [detailError, setDetailError] = useState(false);
  const listRequestVersion = useRef(0);
  const detailRequestVersion = useRef(0);
  const detailId = useRef<string | undefined>(undefined);
  const initialOpened = useRef(false);
  const refreshTimer = useRef<number | undefined>(undefined);

  const load = useCallback(async (signal?: AbortSignal) => {
    const requestVersion = ++listRequestVersion.current;
    const query = new URLSearchParams({ page: String(page), size: "20" });
    if (status) query.set("status", status);
    if (from) query.set("from", from);
    if (to) query.set("to", to);
    try {
      const next = await adminRequest(`/api/orders/list?${query}`, staffOrderPageSchema, { signal });
      if (requestVersion !== listRequestVersion.current) return;
      setResult(next);
      setState("ready");
    } catch (error) {
      if (requestVersion !== listRequestVersion.current) return;
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, [from, page, status, to]);

  const loadRef = useRef(load);
  useEffect(() => { loadRef.current = load; }, [load]);

  const loadDetail = useCallback(async (id: string) => {
    const requestVersion = ++detailRequestVersion.current;
    setDetailError(false);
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
      if (detailId.current) void loadDetail(detailId.current);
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
    const timer = window.setTimeout(() => {
      detailId.current = initialOrderId;
      void loadDetail(initialOrderId);
    }, 0);
    return () => window.clearTimeout(timer);
  }, [initialOrderId, loadDetail]);

  useEffect(() => {
    const interval = window.setInterval(scheduleRefresh, SAFETY_REFRESH_INTERVAL_MS);
    return () => {
      window.clearInterval(interval);
      if (refreshTimer.current !== undefined) window.clearTimeout(refreshTimer.current);
    };
  }, [scheduleRefresh]);

  const connection = useKitchenEvents(scheduleRefresh, scheduleRefresh);

  function open(id: string) {
    detailId.current = id;
    void loadDetail(id);
  }

  function closeDetail() {
    detailId.current = undefined;
    detailRequestVersion.current += 1;
    setDetail(undefined);
  }

  return (
    <section className="qa-section" aria-labelledby="orders-heading">
      <div className="qa-section__heading">
        <div>
          <h2 id="orders-heading">Order history</h2>
          <p>Review order status, sold-item snapshots, and activity in Manila time.</p>
        </div>
        <span className={`qa-live-status qa-live-status--${connection}`} role="status" aria-label="Live order updates">
          <span className="qa-live-status__dot" aria-hidden="true" />
          {connectionLabel(connection)}
        </span>
      </div>

      <div className="qa-filters">
        <label>Order status
          <select value={status} onChange={(event) => { setStatus(event.target.value); setPage(0); }}>
            <option value="">All statuses</option>
            {statuses.map((value) => <option key={value} value={value}>{statusPresentation(value).text}</option>)}
          </select>
        </label>
        <label>From
          <input type="date" value={from} onChange={(event) => { setFrom(event.target.value); setPage(0); }} />
        </label>
        <label>To
          <input type="date" value={to} onChange={(event) => { setTo(event.target.value); setPage(0); }} />
        </label>
      </div>

      {state === "loading" && <p role="status">Loading orders…</p>}
      {state === "error" && (
        <div className="qa-state" role="alert">
          <p>We couldn&apos;t load orders.</p>
          <button type="button" onClick={() => { setState("loading"); void load(); }}>Try again</button>
        </div>
      )}
      {state === "ready" && result?.items.length === 0 && <p className="qa-state">No orders match these filters.</p>}
      {state === "ready" && result && result.items.length > 0 && (
        <div className="qa-table-wrap">
          <table>
            <thead><tr><th>Order</th><th>Table</th><th>Status</th><th>Total</th><th>Created</th><th><span className="qa-sr-only">Actions</span></th></tr></thead>
            <tbody>{result.items.map((order) => (
              <tr key={order.id}>
                <td data-label="Order">{order.orderNumber}</td>
                <td data-label="Table">{order.tableNumber}</td>
                <td data-label="Status"><StaffStatusBadge status={order.status} label="Order status" /></td>
                <td data-label="Total">{formatPhp(order.totalCentavos)}</td>
                <td data-label="Created">{formatManilaDateTime(order.createdAt)}</td>
                <td data-label="Action"><button type="button" aria-label={`View order ${order.orderNumber}`} onClick={() => open(order.id)}>View</button></td>
              </tr>
            ))}</tbody>
          </table>
        </div>
      )}
      {state === "ready" && result && (
        <div className="qa-pagination">
          <button type="button" disabled={page === 0} onClick={() => setPage((value) => value - 1)}>Previous page</button>
          <span>Page {page + 1} of {Math.max(result.totalPages, 1)}</span>
          <button type="button" disabled={page + 1 >= result.totalPages} onClick={() => setPage((value) => value + 1)}>Next page</button>
        </div>
      )}

      {detailError && <p role="alert">We couldn&apos;t load the order details.</p>}
      {detail && (
        <AccessibleDialog className="qa-dialog--wide" labelledBy="order-detail-title" onClose={closeDetail}>
          <h2 id="order-detail-title">Order {detail.orderNumber}</h2>
          <p>{detail.tableNumber} · <StaffStatusBadge status={detail.status} label="Order status" /> · {formatPhp(detail.totalCentavos)}</p>
          <h3>Items</h3>
          <ul className="qa-detail-list">{detail.items.map((item, index) => (
            <li key={`${item.name}-${index}`}>
              <strong>{item.quantity} × {item.name}</strong><span>{formatPhp(item.lineTotalCentavos)}</span>
              {item.modifiers.map((modifier, modifierIndex) => <small key={`${modifier.name}-${modifierIndex}`}>{modifier.group}: {modifier.name}</small>)}
              {item.note && <small>Note: {item.note}</small>}
            </li>
          ))}</ul>
          <h3>Timeline</h3>
          <ol>{detail.timeline.map((entry, index) => <li key={`${entry.status}-${index}`}><StaffStatusBadge status={entry.status} label="Timeline status" /> <span>· {formatManilaDateTime(entry.at)}</span></li>)}</ol>
          <button type="button" data-dialog-initial-focus onClick={closeDetail}>Close</button>
        </AccessibleDialog>
      )}
    </section>
  );
}
