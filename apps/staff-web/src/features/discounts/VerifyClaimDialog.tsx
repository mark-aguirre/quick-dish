"use client";
import { useEffect, useRef } from "react";
import { Money } from "@quickdish/ui";

export function VerifyClaimDialog({ customerName, payableCentavos, busy, onVerify, onClose }: Readonly<{
  customerName: string;
  /** What the order will come to once this claim is verified: the selected option's payable. */
  payableCentavos: number;
  busy: boolean;
  onVerify: () => void;
  onClose: () => void;
}>) {
  const panel = useRef<HTMLElement>(null);
  const confirm = useRef<HTMLButtonElement>(null);
  const previous = useRef<HTMLElement | null>(null);
  useEffect(() => {
    previous.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    confirm.current?.focus();
    return () => previous.current?.focus();
  }, []);
  function keys(event: React.KeyboardEvent) {
    if (event.key === "Escape" && !busy) onClose();
    if (event.key !== "Tab" || !panel.current) return;
    const focusable = [...panel.current.querySelectorAll<HTMLElement>("button:not([disabled])")];
    if (focusable.length === 0) return;
    const first = focusable[0]!; const last = focusable.at(-1)!;
    if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus(); }
    else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus(); }
  }
  return <div className="qd-dialog-backdrop">
    <section ref={panel} className="qd-dialog" role="dialog" aria-modal="true" aria-labelledby="verify-title" onKeyDown={keys}>
      <h2 id="verify-title">Verify discount claim</h2>
      <p>Confirm that you checked {customerName}’s accepted identification. This finalizes the statutory calculation.</p>
      <p>This order will come to <Money centavos={payableCentavos} />.</p>
      <div className="qd-dialog__actions"><button type="button" onClick={onClose} disabled={busy}>Cancel</button><button ref={confirm} type="button" className="qd-discounts__verify" disabled={busy} onClick={onVerify}>{busy ? "Verifying…" : "Confirm verification"}</button></div>
    </section>
  </div>;
}
