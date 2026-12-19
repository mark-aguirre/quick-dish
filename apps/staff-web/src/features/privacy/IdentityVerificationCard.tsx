"use client";

import { useState } from "react";
import { formatManilaDateTime } from "../shared/format";
import { MAX_NOTE_LENGTH, VERIFICATION_LABELS, noteError } from "./privacy-view";
import type { DataSubjectRequestDetail, IdentityVerificationMethod } from "./privacy-view";

interface IdentityVerificationCardProps {
  request: DataSubjectRequestDetail;
  busy: boolean;
  onVerify(method: IdentityVerificationMethod, note: string): void;
}

const METHODS: readonly IdentityVerificationMethod[] = ["ID_PRESENTED", "ID_ON_FILE_MATCHED", "STAFF_ACCOUNT_AUTHENTICATED"];

/**
 * Checking who the requester is. This is the step that makes everything after it lawful: answering an access
 * request for somebody who turns out not to be the data subject is itself a breach, so it is a recorded state
 * of the request rather than a box somebody ticks on the way past.
 */
export function IdentityVerificationCard({ request, busy, onVerify }: Readonly<IdentityVerificationCardProps>) {
  const [method, setMethod] = useState<IdentityVerificationMethod>(request.subjectKind === "STAFF" ? "STAFF_ACCOUNT_AUTHENTICATED" : "ID_PRESENTED");
  const [note, setNote] = useState("");
  const [error, setError] = useState<string>();

  if (request.verificationMethod) {
    return (
      <section className="qpv-card" aria-labelledby="qpv-identity-title">
        <div className="qpv-card__head">
          <h2 id="qpv-identity-title">Identity</h2>
          <p>{VERIFICATION_LABELS[request.verificationMethod]}{request.verifiedAt ? ` · ${formatManilaDateTime(request.verifiedAt)}` : ""}</p>
        </div>
      </section>
    );
  }

  function verify() {
    const invalid = note.trim() === "" ? "Say what you checked. “Verified” with no account of how is not a verification." : noteError(note);
    if (invalid) { setError(invalid); return; }
    setError(undefined);
    onVerify(method, note.trim());
  }

  return (
    <section className="qpv-card" aria-labelledby="qpv-identity-title">
      <div className="qpv-card__head">
        <h2 id="qpv-identity-title">Verify who is asking</h2>
        <p>Nothing can be answered until this is recorded. Check a card in the person&apos;s hand, or the claim already on file.</p>
      </div>

      <label className="qpv-field">
        How you checked
        <select value={method} disabled={busy} onChange={(event) => setMethod(event.target.value as IdentityVerificationMethod)}>
          {METHODS.map((option) => <option key={option} value={option}>{VERIFICATION_LABELS[option]}</option>)}
        </select>
      </label>
      <label className="qpv-field">
        What you checked
        <textarea rows={2} value={note} maxLength={MAX_NOTE_LENGTH} disabled={busy} onChange={(event) => setNote(event.target.value)} />
      </label>

      {error && <p className="qpv-error" role="alert">{error}</p>}

      <div className="qpv-actions">
        <button type="button" className="qpv-button qpv-button--primary" disabled={busy} onClick={verify}>Record the check</button>
      </div>
    </section>
  );
}
