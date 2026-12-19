"use client";

import { Copy, X } from "lucide-react";
import { useState } from "react";
import { AdminApiError, adminRequestWithStatus } from "../shared/admin-api";
import { orderRefundSchema } from "../shared/admin-schemas";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { ManagerOverrideDialog } from "../shared/ManagerOverrideDialog";
import { formatPhp, pesosToCentavos } from "../shared/format";
import { PROVIDER_MINIMUM_CENTAVOS, REASON_OPTIONS } from "../orders/refund-view";
import type { OrderActionReason } from "../orders/refund-view";
import { refundableShareCentavos, shareRefundRefusal } from "./tabs-view";
import type { StaffTabDetail, StaffTabShare } from "./tabs-view";
import type { components } from "@quickdish/api-client";

type Refund = components["schemas"]["OrderRefund"];

interface ShareRefundDialogProps {
  detail: StaffTabDetail;
  share: StaffTabShare;
  onClose(): void;
  /** Called once the refund was sent, so the tab and the list are read again from the server. */
  onSettled(): void;
}

type Phase =
  | { kind: "editing" }
  | { kind: "sending" }
  | { kind: "override" }
  | { kind: "refused"; message: string }
  | { kind: "done"; headline: string; refund: Refund };

/**
 * Refunding one paid share. A share has its own payment, so every refund invariant the order path rests on
 * holds unchanged, and this dialog follows the order refund dialog: one `clientRequestId` generated when it
 * opened, so a double-tapped confirm is the replay the API defines, a mandatory reason, and a branch on the
 * response status as well as on the body — 201 is a decision the provider made, 202 is one nobody has heard
 * yet, and 200 is the refund that had already been sent.
 *
 * It offers a full refund and an amount. Refunding named items is not offered here: on an even split every
 * share paid for part of each dish, and the API refuses that with `tab-line-shared`, so staff refund an amount
 * from the chosen share instead.
 */
export function ShareRefundDialog({ detail, share, onClose, onSettled }: Readonly<ShareRefundDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const [mode, setMode] = useState<"FULL" | "AMOUNT">("FULL");
  const [reasonCode, setReasonCode] = useState<OrderActionReason | "">("");
  const [note, setNote] = useState("");
  const [amount, setAmount] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });
  const [copied, setCopied] = useState(false);

  const refundable = refundableShareCentavos(share);
  const amountCentavos = pesosToCentavos(amount);
  const noteRequired = reasonCode === "OTHER";
  const inFlight = phase.kind === "sending";
  const amountInvalid = mode === "AMOUNT" && (amountCentavos === undefined || amountCentavos < PROVIDER_MINIMUM_CENTAVOS || amountCentavos > refundable);
  const stated = mode === "FULL" ? refundable : amountCentavos ?? 0;
  const incomplete = reasonCode === "" || (noteRequired && note.trim() === "") || amountInvalid || refundable <= 0;

  async function copyClaimLink(link: string) {
    try {
      await navigator.clipboard.writeText(link);
      setCopied(true);
    } catch {
      setCopied(false);
    }
  }

  async function confirm(managerOverrideToken?: string) {
    if (inFlight || incomplete) return;
    setPhase({ kind: "sending" });
    const body: Record<string, unknown> = { clientRequestId, mode, reasonCode };
    if (managerOverrideToken) body.managerOverrideToken = managerOverrideToken;
    if (note.trim()) body.note = note.trim();
    if (mode === "AMOUNT") body.amountCentavos = amountCentavos;
    try {
      const { status, data } = await adminRequestWithStatus(`/api/tabs/${detail.id}/shares/${share.id}/refunds`, orderRefundSchema, {
        method: "POST",
        body: JSON.stringify(body),
      });
      const headline = status === 202
        ? "We're confirming this refund with PayMongo."
        : status === 200 ? "This refund was already sent." : "Refund sent.";
      setPhase({ kind: "done", headline, refund: data });
      onSettled();
    } catch (error) {
      const code = error instanceof AdminApiError ? error.code : undefined;
      if (code === "override-required") {
        setPhase({ kind: "override" });
        return;
      }
      setPhase({ kind: "refused", message: shareRefundRefusal(code) });
    }
  }

  if (phase.kind === "override") {
    return (
      <ManagerOverrideDialog
        permission="TAB_SHARE_REFUND"
        action={`Tab ${detail.tabNumber} · ${share.label} · Refund ${formatPhp(stated)}`}
        onGranted={(token) => void confirm(token)}
        onClose={() => setPhase({ kind: "editing" })}
      />
    );
  }

  if (phase.kind === "done") {
    const claimLink = phase.refund.claimLink;
    return (
      <AccessibleDialog className="qtb-dialog" labelledBy="share-refund-title" onClose={onClose}>
        <header className="qo-detail__header">
          <h2 id="share-refund-title">Refund this share</h2>
          <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
        </header>
        <div className="qo-detail__section">
          <p className="qtb-consequence" role="status">{phase.headline}</p>
          <p className="qo-money">{formatPhp(phase.refund.amountCentavos)}</p>
          {claimLink ? (
            <div className="qtb-field">
              <a className="qd-focusable" href={claimLink} target="_blank" rel="noreferrer noopener">Open the claim link</a>
              <button type="button" className="qst-button" data-dialog-initial-focus onClick={() => void copyClaimLink(claimLink)}>
                <Copy aria-hidden="true" />{copied ? "Link copied" : "Copy link"}
              </button>
              <p className="qtb-hint">Send this link to the diner so they can claim {formatPhp(phase.refund.amountCentavos)}. It works for 3 days.</p>
            </div>
          ) : null}
          <div className="qtb-dialog__actions">
            <button className="qst-button qst-button--primary" type="button" onClick={onClose}>Done</button>
          </div>
        </div>
      </AccessibleDialog>
    );
  }

  return (
    <AccessibleDialog className="qtb-dialog" labelledBy="share-refund-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="share-refund-title">Refund this share</h2>
          <p className="qo-detail__eyebrow">Tab {detail.tabNumber} · {share.label}</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qtb-error" role="alert">{phase.message}</p> : null}
        {refundable <= 0 ? <p className="qtb-consequence">This share has nothing left to refund.</p> : null}

        <fieldset className="qtb-field">
          <legend>How to refund</legend>
          <label>
            <input type="radio" name="share-refund-mode" checked={mode === "FULL"} disabled={inFlight} onChange={() => setMode("FULL")} />
            <span>Refund in full</span>
          </label>
          <label>
            <input type="radio" name="share-refund-mode" checked={mode === "AMOUNT"} disabled={inFlight} onChange={() => setMode("AMOUNT")} />
            <span>Refund an amount</span>
          </label>
          <p className="qtb-hint">Those items were split between diners. Refund an amount from one share instead.</p>
        </fieldset>

        {mode === "AMOUNT" ? (
          <label className="qtb-field">
            <span>Amount to refund</span>
            <input type="text" inputMode="decimal" value={amount} disabled={inFlight} aria-describedby="share-refund-amount-hint" onChange={(event) => setAmount(event.target.value)} />
            <small id="share-refund-amount-hint">
              {amountInvalid && amount !== ""
                ? `Enter an amount between ${formatPhp(PROVIDER_MINIMUM_CENTAVOS)} and ${formatPhp(refundable)}.`
                : `You can refund up to ${formatPhp(refundable)}.`}
            </small>
          </label>
        ) : null}

        <label className="qtb-field">
          <span>Reason</span>
          <select value={reasonCode} disabled={inFlight} onChange={(event) => setReasonCode(event.target.value as OrderActionReason | "")}>
            <option value="">Choose a reason</option>
            {REASON_OPTIONS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select>
        </label>

        <label className="qtb-field">
          <span>{noteRequired ? "Add a note (required)" : "Add a note"}</span>
          <textarea value={note} maxLength={280} disabled={inFlight} onChange={(event) => setNote(event.target.value)} />
        </label>

        <div className="qtb-dialog__actions">
          <button className="qst-button" type="button" disabled={inFlight} onClick={onClose}>Keep as it is</button>
          <button className="qst-button qst-button--primary" type="button" disabled={incomplete || inFlight} aria-busy={inFlight} onClick={() => void confirm()}>
            {inFlight ? "Sending…" : `Refund ${formatPhp(stated)}`}
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
