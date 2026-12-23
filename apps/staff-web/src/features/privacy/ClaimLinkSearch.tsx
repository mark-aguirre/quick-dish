"use client";

import { useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { useDemoControlProps } from "../shared/demo";
import { claimTypeLabel } from "../discounts/discount-view";
import { formatManilaDate } from "../shared/format";
import { claimSearchPageSchema } from "./privacy-schema";
import { MAX_MASKED_REFERENCE_LENGTH, MAX_SEARCH_DAYS, isUsableSearchRange, privacyRefusalSentence } from "./privacy-view";
import type { ClaimSearchResult } from "./privacy-view";

interface ClaimLinkSearchProps {
  /** Claims already linked to this request, so the search never offers to link one twice. */
  linkedClaimIds: readonly string[];
  busy: boolean;
  onLink(claimIds: readonly string[]): void;
}

const PAGE_SIZE = 20;

function todayInManila(): string {
  const parts = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Manila", year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());
  return parts;
}

function aYearAgoInManila(): string {
  const today = todayInManila();
  const value = new Date(`${today}T00:00:00Z`);
  value.setUTCDate(value.getUTCDate() - 364);
  return value.toISOString().slice(0, 10);
}

/**
 * Finds the claims a request is about. Nothing here shows a name or a full identification number: the right
 * records are identified from the card in the person's hand, by its last digits, the benefit kind and the day
 * they ate. Linking is what binds a request to the records it is about, and it cannot be undone.
 */
export function ClaimLinkSearch({ linkedClaimIds, busy, onLink }: Readonly<ClaimLinkSearchProps>) {
  // Searching is a read the demo may do; linking the result to a request is the write it may not.
  const demo = useDemoControlProps();
  const [from, setFrom] = useState(aYearAgoInManila);
  const [to, setTo] = useState(todayInManila);
  const [maskedReference, setMaskedReference] = useState("");
  const [claimType, setClaimType] = useState<"" | "SENIOR_CITIZEN" | "PWD">("");
  const [results, setResults] = useState<readonly ClaimSearchResult[]>();
  const [chosen, setChosen] = useState<readonly string[]>([]);
  const [searching, setSearching] = useState(false);
  const [refusal, setRefusal] = useState<string>();

  const usable = isUsableSearchRange(from, to);

  async function search() {
    if (!usable || searching) return;
    setSearching(true);
    setRefusal(undefined);
    const query = new URLSearchParams({ from, to, page: "0", size: String(PAGE_SIZE) });
    if (claimType) query.set("claimType", claimType);
    if (maskedReference.trim() !== "") query.set("maskedReference", maskedReference.trim());
    try {
      const page = await adminRequest(`/api/privacy/claim-search?${query.toString()}`, claimSearchPageSchema);
      setResults(page.items);
      setChosen([]);
    } catch (error) {
      const status = error instanceof AdminApiError ? error.status : 500;
      setRefusal(privacyRefusalSentence(error instanceof AdminApiError ? error.code : undefined, status));
      setResults(undefined);
    } finally {
      setSearching(false);
    }
  }

  function toggle(claimId: string) {
    setChosen((current) => current.includes(claimId) ? current.filter((id) => id !== claimId) : [...current, claimId]);
  }

  return (
    <section className="qpv-card" aria-labelledby="qpv-link-title">
      <div className="qpv-card__head">
        <h2 id="qpv-link-title">Find the claims this is about</h2>
        <p>Search by the last digits of the card the person is holding. Ranges are capped at {MAX_SEARCH_DAYS} days.</p>
      </div>

      <div className="qpv-grid">
        <label className="qpv-field">From<input type="date" value={from} max={to || undefined} disabled={busy} onChange={(event) => setFrom(event.target.value)} /></label>
        <label className="qpv-field">To<input type="date" value={to} min={from || undefined} disabled={busy} onChange={(event) => setTo(event.target.value)} /></label>
        <label className="qpv-field">
          Benefit
          <select value={claimType} disabled={busy} onChange={(event) => setClaimType(event.target.value as "" | "SENIOR_CITIZEN" | "PWD")}>
            <option value="">Either</option>
            <option value="SENIOR_CITIZEN">Senior Citizen</option>
            <option value="PWD">PWD</option>
          </select>
        </label>
        <label className="qpv-field">
          Last digits of the ID
          <input value={maskedReference} maxLength={MAX_MASKED_REFERENCE_LENGTH} disabled={busy} onChange={(event) => setMaskedReference(event.target.value)} />
        </label>
      </div>

      <div className="qpv-actions">
        <button type="button" className="qpv-button" disabled={busy || searching || !usable} onClick={() => void search()}>
          {searching ? "Searching…" : "Search claims"}
        </button>
        <button type="button" className="qpv-button qpv-button--primary" disabled={busy || chosen.length === 0} {...demo} onClick={() => onLink(chosen)}>
          Link {chosen.length === 1 ? "1 claim" : `${chosen.length} claims`}
        </button>
      </div>

      {!usable && <p className="qpv-error" role="alert">Choose a start date on or before the end date, and a range of {MAX_SEARCH_DAYS} days or fewer.</p>}
      {refusal && <p className="qpv-error" role="alert">{refusal}</p>}

      {results && (results.length === 0 ? (
        <p className="qpv-empty">No claim in this window matches. Widen the dates, or check the digits on the card.</p>
      ) : (
        <ul className="qpv-results">
          {results.map((claim) => {
            const linked = linkedClaimIds.includes(claim.claimId);
            return (
              <li key={claim.claimId}>
                <label className="qpv-result">
                  <input type="checkbox" checked={linked || chosen.includes(claim.claimId)} disabled={busy || linked} onChange={() => toggle(claim.claimId)} />
                  <span>
                    <strong>{claimTypeLabel(claim.type)} · {claim.idReferenceMasked}</strong>
                    <small>
                      {formatManilaDate(claim.submittedAt)} · {claim.orderNumber ?? claim.shareDocumentNumber ?? "No document number"}
                      {claim.evidenceState === "PURGED" ? " · evidence already deleted" : ""}
                      {linked ? " · already linked" : ""}
                    </small>
                  </span>
                </label>
              </li>
            );
          })}
        </ul>
      ))}
    </section>
  );
}
