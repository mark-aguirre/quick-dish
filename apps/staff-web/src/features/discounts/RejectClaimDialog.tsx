"use client";
import { useEffect, useRef, useState } from "react";

export function RejectClaimDialog({ customerName, busy, onReject, onClose }: Readonly<{
  customerName: string; busy: boolean; onReject: (reason: string) => void; onClose: () => void;
}>) {
  const [reason, setReason] = useState("");
  const panel = useRef<HTMLElement>(null);
  const input = useRef<HTMLTextAreaElement>(null);
  const previous = useRef<HTMLElement | null>(null);
  useEffect(() => {
    previous.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    input.current?.focus();
    return () => previous.current?.focus();
  }, []);
  function keys(event: React.KeyboardEvent) {
    if (event.key === "Escape" && !busy) onClose();
    if (event.key !== "Tab" || !panel.current) return;
    const focusable = [...panel.current.querySelectorAll<HTMLElement>("textarea, button:not([disabled])")];
    if (focusable.length === 0) return;
    const first = focusable[0]!; const last = focusable.at(-1)!;
    if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus(); }
    else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus(); }
  }
  return <div className="qd-dialog-backdrop">
    <section ref={panel} className="qd-dialog" role="dialog" aria-modal="true" aria-labelledby="reject-title" onKeyDown={keys}>
      <h2 id="reject-title">Reject discount claim</h2>
      <p>Explain why {customerName}’s claim could not be verified.</p>
      <label htmlFor="reject-reason">Reason</label>
      <textarea ref={input} id="reject-reason" maxLength={500} value={reason} onChange={(event) => setReason(event.target.value)} />
      <div className="qd-dialog__actions"><button type="button" onClick={onClose} disabled={busy}>Cancel</button><button type="button" className="qd-button--danger" disabled={busy || !reason.trim()} onClick={() => onReject(reason.trim())}>{busy ? "Rejecting…" : "Reject claim"}</button></div>
    </section>
  </div>;
}
