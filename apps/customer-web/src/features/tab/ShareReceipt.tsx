"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { Button } from "@quickdish/ui";
import { ReceiptDocument } from "../receipt/Receipt";
import { receiptSchema } from "../receipt/receipt-schema";
import type { Receipt } from "../receipt/receipt-schema";

interface ShareReceiptProps {
  scene: string;
  tabId: string;
  shareId: string;
  /** Prints the document. Tests replace it; the browser's own dialog is what offers "Save as PDF". */
  print?: () => void;
}

type LoadState =
  | { kind: "loading" }
  | { kind: "ready"; receipt: Receipt }
  | { kind: "not-found" }
  /** The share has no confirmed payment yet, so no receipt exists to read. */
  | { kind: "not-available" }
  | { kind: "error" };

/**
 * One paid share's receipt. There is one receipt per share and none for the tab, because the payer of each
 * share is the purchaser the invoice must name. It is read with the tab's cookie, which this code never sees.
 */
export function ShareReceipt({ scene, tabId, shareId, print }: Readonly<ShareReceiptProps>) {
  const [state, setState] = useState<LoadState>({ kind: "loading" });
  const [attempt, setAttempt] = useState(0);
  const backHref = `/t/${scene}/tab/${tabId}`;

  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      try {
        const response = await fetch(`/api/tabs/${encodeURIComponent(tabId)}/shares/${encodeURIComponent(shareId)}/receipt`, {
          headers: { Accept: "application/json" }, cache: "no-store", credentials: "same-origin", signal: controller.signal,
        });
        if (controller.signal.aborted) return;
        if (response.status === 404) { setState({ kind: "not-found" }); return; }
        if (response.status === 409) { setState({ kind: "not-available" }); return; }
        if (response.status !== 200) { setState({ kind: "error" }); return; }
        const parsed = receiptSchema.safeParse(await response.json());
        setState(parsed.success ? { kind: "ready", receipt: parsed.data } : { kind: "error" });
      } catch {
        if (!controller.signal.aborted) setState({ kind: "error" });
      }
    })();
    return () => controller.abort();
  }, [tabId, shareId, attempt]);

  if (state.kind === "ready") {
    return <ReceiptDocument receipt={state.receipt} orderId={state.receipt.order.orderNumber} backHref={backHref} backLabel="Back to your tab" print={print} />;
  }

  return (
    <main className="cm-receipt">
      <section className="cm-order__card" aria-labelledby="cm-share-receipt-title">
        <h1 id="cm-share-receipt-title" className="cm-order__headline">{title(state.kind)}</h1>
        <p role={state.kind === "error" ? "alert" : undefined}>{sentence(state.kind)}</p>
        {state.kind === "error" ? <Button onClick={() => { setState({ kind: "loading" }); setAttempt((current) => current + 1); }}>Try again</Button> : null}
        <Link className="qd-button qd-button--secondary qd-focusable cm-order__action" href={backHref} prefetch={false}>Back to your tab</Link>
      </section>
    </main>
  );
}

function title(kind: Exclude<LoadState["kind"], "ready">): string {
  if (kind === "loading") return "Opening your receipt";
  if (kind === "not-found") return "We can't open this receipt";
  if (kind === "not-available") return "Receipt not ready";
  return "Receipt unavailable";
}

function sentence(kind: Exclude<LoadState["kind"], "ready">): string {
  if (kind === "loading") return "Opening your receipt…";
  if (kind === "not-found") return "Receipts open only in the browser that paid the share. Ask your server for a printed copy.";
  if (kind === "not-available") return "Your receipt is ready once the payment is confirmed.";
  return "We can't open your receipt right now. Check your connection and try again.";
}
