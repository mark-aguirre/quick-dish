"use client";

import type { components } from "@quickdish/api-client";
import { useCallback, useEffect, useState } from "react";
import { StaffStatusBadge, statusPresentation } from "../../components/StaffStatusBadge";
import { adminRequest } from "../shared/admin-api";
import { staffPaymentPageSchema } from "../shared/admin-schemas";
import { formatManilaDateTime, formatPhp } from "../shared/format";

type Page = components["schemas"]["StaffPaymentPage"];
const statuses = ["CREATING", "PENDING", "PAID", "FAILED", "EXPIRED"] as const;

export function PaymentList() {
  const [result, setResult] = useState<Page>();
  const [state, setState] = useState<"loading" | "ready" | "error">("loading");
  const [status, setStatus] = useState("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [page, setPage] = useState(0);

  const load = useCallback(async (signal?: AbortSignal) => {
    const query = new URLSearchParams({ page: String(page), size: "20" });
    if (status) query.set("status", status);
    if (from) query.set("from", from);
    if (to) query.set("to", to);
    try {
      setResult(await adminRequest(`/api/payments/list?${query}`, staffPaymentPageSchema, { signal }));
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, [from, page, status, to]);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [load]);

  return (
    <section className="qa-section" aria-labelledby="payments-heading">
      <div className="qa-section__heading">
        <div>
          <h2 id="payments-heading">Payment history</h2>
          <p>Review payment outcomes and masked provider references.</p>
        </div>
      </div>

      <div className="qa-filters">
        <label>Payment status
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

      {state === "loading" && <p role="status">Loading payments…</p>}
      {state === "error" && (
        <div className="qa-state" role="alert">
          <p>We couldn&apos;t load payments.</p>
          <button type="button" onClick={() => { setState("loading"); void load(); }}>Try again</button>
        </div>
      )}
      {state === "ready" && result?.items.length === 0 && <p className="qa-state">No payments match these filters.</p>}

      {state === "ready" && result && result.items.length > 0 && (
        <div className="qa-table-wrap">
          <table>
            <thead><tr><th>Status</th><th>Amount</th><th>Provider</th><th>Session</th><th>Payment</th><th>Updated</th></tr></thead>
            <tbody>{result.items.map((payment) => (
              <tr key={payment.id}>
                <td data-label="Status"><StaffStatusBadge status={payment.status} label="Payment status" /></td>
                <td data-label="Amount">{formatPhp(payment.amountCentavos)}</td>
                <td data-label="Provider">{payment.provider} · {payment.environment}</td>
                <td data-label="Session">{payment.providerSessionId ?? "Not assigned"}</td>
                <td data-label="Payment">{payment.providerPaymentId ?? "Not assigned"}</td>
                <td data-label="Updated">{formatManilaDateTime(payment.updatedAt)}</td>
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
    </section>
  );
}
