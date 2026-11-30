"use client";
import { useEffect, useRef, useState } from "react";

export function RejectClaimDialog({ customerName, busy, onReject, onClose }: Readonly<{
  customerName: string;
  busy: boolean;
  onReject: (reason: string) => void;
  onClose: () => void;
}>) {
  const [reason, setReason] = useState("");
  const input = useRef<HTMLTextAreaElement>(null);
  useEffect(() => { input.current?.focus(); }, []);
  return <div className="qd-dialog-backdrop">
    <section className="qd-dialog" role="dialog" aria-modal="true" aria-labelledby="reject-title">
      <h2 id="reject-title">Reject discount claim</h2>
      <p>Explain why {customerName}’s claim could not be verified.</p>
      <label htmlFor="reject-reason">Reason</label>
      <textarea ref={input} id="reject-reason" maxLength={500} value={reason} onChange={(event) => setReason(event.target.value)} />
      <div className="qd-dialog__actions">
        <button type="button" onClick={onClose} disabled={busy}>Cancel</button>
        <button type="button" className="qd-button--danger" disabled={busy || !reason.trim()} onClick={() => onReject(reason.trim())}>{busy ? "Rejecting…" : "Reject claim"}</button>
      </div>
    </section>
  </div>;
}
