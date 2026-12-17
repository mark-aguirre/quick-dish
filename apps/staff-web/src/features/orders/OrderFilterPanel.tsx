import { CalendarDays, RotateCcw, Search } from "lucide-react";
import { statusPresentation } from "../../components/StaffStatusBadge";

export const ORDER_STATUSES = [
  "AWAITING_PAYMENT",
  "PAYMENT_FAILED",
  "NEW",
  "ACCEPTED",
  "PREPARING",
  "READY",
  "COMPLETED",
  "CANCELLED",
] as const;

interface Props {
  search: string;
  status: string;
  from: string;
  to: string;
  dateError?: string;
  onSearchChange(value: string): void;
  onStatusChange(value: string): void;
  onFromChange(value: string): void;
  onToChange(value: string): void;
  onClear(): void;
}

export function OrderFilterPanel(props: Readonly<Props>) {
  return (
    <section className="qo-filters" aria-label="Order filters">
      <label className="qo-field qo-field--search">
        <span className="qa-sr-only">Search orders</span>
        <Search aria-hidden="true" />
        <input
          type="search"
          value={props.search}
          maxLength={100}
          placeholder="Search order or table..."
          aria-label="Search orders"
          onChange={(event) => props.onSearchChange(event.target.value)}
        />
      </label>
      <label className="qo-field qo-field--status">
        <span className="qa-sr-only">Status</span>
        <select aria-label="Status" value={props.status} onChange={(event) => props.onStatusChange(event.target.value)}>
          <option value="">All statuses</option>
          {ORDER_STATUSES.map((value) => <option key={value} value={value}>{statusPresentation(value).text}</option>)}
        </select>
      </label>
      <div className="qo-filters__dates">
        <label className="qo-date">
          <span>From</span>
          <span className="qo-date__control">
            <input type="date" aria-label="From" value={props.from} aria-invalid={Boolean(props.dateError)} onChange={(event) => props.onFromChange(event.target.value)} />
            <CalendarDays aria-hidden="true" />
          </span>
        </label>
        <label className="qo-date">
          <span>To</span>
          <span className="qo-date__control">
            <input type="date" aria-label="To" value={props.to} aria-invalid={Boolean(props.dateError)} onChange={(event) => props.onToChange(event.target.value)} />
            <CalendarDays aria-hidden="true" />
          </span>
        </label>
        <button className="qo-clear qd-focusable" type="button" onClick={props.onClear}>
          <RotateCcw aria-hidden="true" />
          Clear filters
        </button>
      </div>
      {props.dateError ? <p className="qo-filters__error" role="alert">{props.dateError}</p> : null}
    </section>
  );
}
