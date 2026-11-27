import type { components } from "@quickdish/api-client";
import { ArrowRight, Lightbulb, ReceiptText, RotateCcw } from "lucide-react";
import { StaffNavIcon } from "../../components/StaffMarks";
import { formatManilaDateTime, formatPhp } from "../shared/format";
import { OrderStatusBadge } from "./OrderStatusBadge";
import { orderRangeLabel } from "./order-view";

type Page = components["schemas"]["StaffOrderPage"];
type OrderSummary = components["schemas"]["StaffOrderSummary"];
type ViewState = "loading" | "ready" | "error";

interface Props {
  state: ViewState;
  result?: Page;
  items: readonly OrderSummary[];
  filtered: boolean;
  page: number;
  onOpen(id: string): void;
  onRetry(): void;
  onClear(): void;
  onPageChange(page: number): void;
}

function HistorySkeleton() {
  return (
    <div className="qo-skeleton" role="status" aria-label="Loading orders" aria-busy="true">
      <div className="qo-skeleton__header" />
      {Array.from({ length: 8 }, (_, index) => <div className="qo-skeleton__row" key={index}><span /><span /><span /><span /><span /><span /></div>)}
    </div>
  );
}

function OrderRow({ order, onOpen }: Readonly<{ order: OrderSummary; onOpen(id: string): void }>) {
  return (
    <tr>
      <td data-label="Order"><span className="qo-cell qo-cell--order"><ReceiptText aria-hidden="true" /><strong>{order.orderNumber}</strong></span></td>
      <td data-label="Table"><span className="qo-cell qo-cell--table"><StaffNavIcon id="tables" />{order.tableNumber}</span></td>
      <td data-label="Status"><OrderStatusBadge status={order.status} /></td>
      <td data-label="Total" className="qo-money">{formatPhp(order.totalCentavos)}</td>
      <td data-label="Created · Manila"><time dateTime={order.createdAt}>{formatManilaDateTime(order.createdAt)}</time></td>
      <td data-label="Action"><button className="qo-view qd-focusable" type="button" aria-label={`View order ${order.orderNumber}`} onClick={() => onOpen(order.id)}>View <ArrowRight aria-hidden="true" /></button></td>
    </tr>
  );
}

function EmptyState({ filtered, onClear }: Readonly<{ filtered: boolean; onClear(): void }>) {
  return (
    <div className="qo-empty">
      <ReceiptText aria-hidden="true" />
      <h3>{filtered ? "No matching orders" : "No orders yet"}</h3>
      <p>{filtered ? "Try another search, status, or date range." : "New orders will appear here after guests place them."}</p>
      {filtered ? <button type="button" className="qo-empty__action qd-focusable" onClick={onClear}><RotateCcw aria-hidden="true" />Clear filters</button> : null}
    </div>
  );
}

export function OrderHistoryTable(props: Readonly<Props>) {
  const shown = props.items.length;
  const total = props.result?.totalElements ?? 0;
  const totalPages = props.result?.totalPages ?? 0;
  return (
    <>
      <section className="qo-history" aria-labelledby="order-history-heading">
        <header className="qo-history__header">
          <h2 id="order-history-heading">Order history</h2>
          <span>Latest first</span>
        </header>

        {props.state === "loading" ? <HistorySkeleton /> : null}
        {props.state === "error" ? (
          <div className="qo-empty" role="alert">
            <ReceiptText aria-hidden="true" />
            <h3>Orders could not be loaded</h3>
            <p>Check the connection and try again.</p>
            <button type="button" className="qo-empty__action qd-focusable" onClick={props.onRetry}>Retry</button>
          </div>
        ) : null}
        {props.state === "ready" && shown === 0 ? <EmptyState filtered={props.filtered} onClear={props.onClear} /> : null}
        {props.state === "ready" && shown > 0 ? (
          <div className="qo-table-wrap">
            <table aria-label="Order history">
              <thead><tr><th>Order</th><th>Table</th><th>Status</th><th className="qo-align-right">Total</th><th>Created · Manila</th><th>Action</th></tr></thead>
              <tbody>{props.items.map((order) => <OrderRow key={order.id} order={order} onOpen={props.onOpen} />)}</tbody>
            </table>
          </div>
        ) : null}

        {props.state === "ready" && props.result ? (
          <footer className="qo-history__footer">
            <span>{shown} {shown === 1 ? "order" : "orders"} shown</span>
            <span>Times shown in Asia/Manila (UTC+8).</span>
          </footer>
        ) : null}

        {props.state === "ready" && totalPages > 1 ? (
          <nav className="qo-pagination" aria-label="Order history pages">
            <button type="button" disabled={props.page === 0} onClick={() => props.onPageChange(props.page - 1)}>Previous</button>
            <span>{orderRangeLabel(props.page, props.result?.size ?? 20, total, shown)}</span>
            <button type="button" disabled={props.page + 1 >= totalPages} onClick={() => props.onPageChange(props.page + 1)}>Next</button>
          </nav>
        ) : null}
      </section>
      <aside className="qo-help"><Lightbulb aria-hidden="true" /><span>Open an order to review purchased items and activity.</span></aside>
    </>
  );
}
