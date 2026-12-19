"use client";

import { useState } from "react";
import { claimTypeLabel } from "../discounts/discount-view";
import { formatManilaDate } from "../shared/format";
import {
  FULFILMENT_LABELS,
  MAX_NOTE_LENGTH,
  REASON_LABELS,
  REFUSAL_REASONS,
  actionsFor,
  needsClaimAndValue,
  noteError,
} from "./privacy-view";
import type { DataSubjectFulfilmentAction, DataSubjectRequestDetail, DataSubjectRequestReasonCode } from "./privacy-view";

interface FulfilmentPanelProps {
  request: DataSubjectRequestDetail;
  busy: boolean;
  onFulfil(action: DataSubjectFulfilmentAction, claimId: string | null, correctedValue: string | null, note: string | null): void;
  onClose(outcome: "REFUSED" | "WITHDRAWN", reasonCode: DataSubjectRequestReasonCode | null, note: string | null): void;
}

/**
 * How a verified request is answered, and how one is closed without being answered. A deletion the tax law
 * still requires the records for is refused with `STATUTORY_RETENTION`, and the server stores the date the
 * evidence goes automatically, which is what turns that refusal into an answer rather than a "no".
 */
export function FulfilmentPanel({ request, busy, onFulfil, onClose }: Readonly<FulfilmentPanelProps>) {
  const actions = actionsFor(request.subjectKind, request.requestKind);
  const [action, setAction] = useState<DataSubjectFulfilmentAction>(actions[0]!);
  const [claimId, setClaimId] = useState("");
  const [correctedValue, setCorrectedValue] = useState("");
  const [note, setNote] = useState("");
  const [reasonCode, setReasonCode] = useState<DataSubjectRequestReasonCode>("STATUTORY_RETENTION");
  const [error, setError] = useState<string>();
  const perClaim = needsClaimAndValue(action);
  const earliestEligible = request.linkedClaims
    .map((claim) => claim.evidenceEligibleAt)
    .filter((value): value is string => value !== null)
    .sort()[0];

  function fulfil() {
    const invalid = noteError(note)
      ?? (perClaim && claimId === "" ? "Choose which claim this applies to." : undefined)
      ?? (perClaim && correctedValue.trim() === "" ? "Enter the corrected value." : undefined);
    if (invalid) { setError(invalid); return; }
    setError(undefined);
    onFulfil(action, perClaim ? claimId : null, perClaim ? correctedValue.trim() : null, note.trim() === "" ? null : note.trim());
  }

  function close(outcome: "REFUSED" | "WITHDRAWN") {
    const invalid = noteError(note);
    if (invalid) { setError(invalid); return; }
    setError(undefined);
    onClose(outcome, outcome === "REFUSED" ? reasonCode : null, note.trim() === "" ? null : note.trim());
  }

  return (
    <section className="qpv-card" aria-labelledby="qpv-fulfil-title">
      <div className="qpv-card__head">
        <h2 id="qpv-fulfil-title">Answer the request</h2>
        <p>Every answer is recorded against this request, and nothing about it can be changed once it is closed.</p>
      </div>

      <label className="qpv-field">
        What you are doing
        <select value={action} disabled={busy} onChange={(event) => { setAction(event.target.value as DataSubjectFulfilmentAction); setError(undefined); }}>
          {actions.map((option) => <option key={option} value={option}>{FULFILMENT_LABELS[option]}</option>)}
        </select>
      </label>

      {perClaim && (
        <>
          <label className="qpv-field">
            Which claim
            <select value={claimId} disabled={busy || request.linkedClaims.length === 0} onChange={(event) => setClaimId(event.target.value)}>
              <option value="">Choose a linked claim</option>
              {request.linkedClaims.map((claim) => (
                <option key={claim.claimId} value={claim.claimId}>
                  {claimTypeLabel(claim.type)} · {claim.idReferenceMasked} · {formatManilaDate(claim.submittedAt)}
                </option>
              ))}
            </select>
          </label>
          <label className="qpv-field">
            {action === "DINER_NAME_CORRECTION" ? "Corrected name" : "Corrected ID number"}
            <input value={correctedValue} maxLength={120} disabled={busy} onChange={(event) => setCorrectedValue(event.target.value)} />
            <small>
              {action === "DINER_NAME_CORRECTION"
                ? "The name is rewritten on the claim. The previous value is never kept in clear."
                : "The number the counter accepted is the evidence the discount was lawful, so it stays. The corrected number is recorded against the claim."}
            </small>
          </label>
        </>
      )}

      {action === "DINER_EVIDENCE_PURGE" && earliestEligible && (
        <p className="qpv-hint">
          The earliest a linked claim&apos;s evidence can go is {formatManilaDate(earliestEligible)}. Before that date the
          deletion is refused, and the refusal names that date.
        </p>
      )}
      {action === "STAFF_ERASURE" && (
        <p className="qpv-hint">
          The member&apos;s name and email are replaced and their password is cleared. Every shift, receipt and audit row
          they appear on keeps pointing at them, because that is the record the trail exists to hold.
        </p>
      )}

      <label className="qpv-field">
        Note for the register
        <textarea rows={2} value={note} maxLength={MAX_NOTE_LENGTH} disabled={busy} onChange={(event) => setNote(event.target.value)} />
      </label>

      {error && <p className="qpv-error" role="alert">{error}</p>}

      <div className="qpv-actions">
        <button type="button" className="qpv-button qpv-button--primary" disabled={busy} onClick={fulfil}>{FULFILMENT_LABELS[action]}</button>
        <button type="button" className="qpv-button" disabled={busy} onClick={() => close("WITHDRAWN")}>They withdrew it</button>
      </div>

      <div className="qpv-refuse">
        <label className="qpv-field">
          Refuse instead, because
          <select value={reasonCode} disabled={busy} onChange={(event) => setReasonCode(event.target.value as DataSubjectRequestReasonCode)}>
            {REFUSAL_REASONS.map((option) => <option key={option} value={option}>{REASON_LABELS[option]}</option>)}
          </select>
        </label>
        <button type="button" className="qpv-button qpv-button--danger" disabled={busy} onClick={() => close("REFUSED")}>Refuse the request</button>
      </div>
    </section>
  );
}
