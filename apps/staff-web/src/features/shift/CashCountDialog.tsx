"use client";

import { X } from "lucide-react";
import { useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { formatPhp, pesosToCentavos } from "../shared/format";
import { shiftCloseViewSchema } from "./shift-schema";
import { MAX_COUNT_CENTAVOS, MAX_NOTE_LENGTH, amountError, noteError, normalizeNote, shiftRefusal, varianceTone, varianceWording } from "./shift-view";
import type { ShiftCloseView } from "./shift-view";

interface CashCountDialogProps {
  shiftId: string;
  /** Hands the closed shift and its drawer figures to the caller, which redraws the screen from them. */
  onClosed(closed: ShiftCloseView): void;
  onClose(): void;
}

type Phase =
  | { kind: "counting" }
  | { kind: "sending" }
  | { kind: "refused"; message: string }
  | { kind: "counted"; closed: ShiftCloseView };

/**
 * The blind cash count that closes a shift. The drawer's expected total is nowhere on this dialog until the
 * count has been submitted: a count typed against a number on screen is not a count, and the over or short it
 * produces is the only control that makes a variance mean anything (design D4). The server computes the
 * expected amount and the variance itself; this dialog sends the counted total and a note, and nothing else.
 *
 * A variance beyond tolerance still closes the shift. The drawer holds what it holds, and refusing the close
 * would only invite a second count typed until it was accepted.
 */
export function CashCountDialog({ shiftId, onClosed, onClose }: Readonly<CashCountDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const [counted, setCounted] = useState("");
  const [note, setNote] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "counting" });

  const centavos = counted.trim() === "" ? undefined : pesosToCentavos(counted.trim());
  const amountProblem = counted.trim() === "" ? undefined : amountError(centavos, 0, MAX_COUNT_CENTAVOS);
  const noteProblem = noteError(undefined, note);
  const inFlight = phase.kind === "sending";
  const ready = centavos !== undefined && amountProblem === undefined && noteProblem === undefined;

  async function submit() {
    if (inFlight || !ready) return;
    setPhase({ kind: "sending" });
    try {
      const closed = await adminRequest(`/api/shifts/${shiftId}/close`, shiftCloseViewSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId, countedCentavos: centavos, note: normalizeNote(note) }),
      });
      setPhase({ kind: "counted", closed });
      onClosed(closed);
    } catch (failure) {
      setPhase({ kind: "refused", message: shiftRefusal(failure instanceof AdminApiError ? failure.code : undefined) });
    }
  }

  if (phase.kind === "counted") {
    const { drawer } = phase.closed;
    const variance = drawer.varianceCentavos ?? 0;
    const tone = varianceTone(variance, drawer.withinTolerance ?? false);
    return (
      <AccessibleDialog className="qsh-dialog" labelledBy="cash-count-title" onClose={onClose}>
        <header className="qo-detail__header">
          <div>
            <h2 id="cash-count-title">Drawer counted</h2>
            <p className="qo-detail__eyebrow">The shift is closed. These figures are on the record.</p>
          </div>
          <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
        </header>
        <div className="qo-detail__section">
          <p className={`qsh-verdict qsh-verdict--${tone}`} data-testid="cash-count-verdict" role="status">
            <span>{varianceWording(variance)}</span>
            <strong className="qo-money">{formatPhp(Math.abs(variance))}</strong>
          </p>
          <dl className="qsh-figures">
            <div><dt>Counted</dt><dd className="qo-money" data-testid="cash-count-counted">{formatPhp(drawer.countedCentavos ?? 0)}</dd></div>
            <div><dt>Expected</dt><dd className="qo-money" data-testid="cash-count-expected">{formatPhp(drawer.expectedCentavos)}</dd></div>
            <div><dt>Within tolerance</dt><dd>{drawer.withinTolerance ? `Yes, up to ${formatPhp(drawer.toleranceCentavos)}` : `No, tolerance is ${formatPhp(drawer.toleranceCentavos)}`}</dd></div>
          </dl>
          {drawer.withinTolerance === false && !drawer.varianceApproved ? (
            <p className="qsh-hint" data-testid="cash-count-approval-needed">A manager has to approve this variance. It stays on the shift and on every read until they do.</p>
          ) : null}
          <div className="qsh-actions">
            <button type="button" className="qsh-button qsh-button--primary qd-focusable" data-dialog-initial-focus onClick={onClose}>Done</button>
          </div>
        </div>
      </AccessibleDialog>
    );
  }

  return (
    <AccessibleDialog className="qsh-dialog" labelledBy="cash-count-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="cash-count-title">Count the drawer</h2>
          <p className="qo-detail__eyebrow">Count the cash out, then enter the total.</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qsh-error" role="alert">{phase.message}</p> : null}
        <p className="qsh-hint">The expected total is shown once you submit the count, never before it.</p>

        <label className="qsh-field">
          <span>Counted total</span>
          <input
            type="text"
            inputMode="decimal"
            autoComplete="off"
            value={counted}
            disabled={inFlight}
            data-dialog-initial-focus
            aria-describedby="cash-count-hint"
            onChange={(event) => setCounted(event.target.value)}
          />
          <small id="cash-count-hint">{amountProblem ?? "Everything in the drawer, float included, in pesos."}</small>
        </label>

        <label className="qsh-field">
          <span>Note (optional)</span>
          <textarea
            rows={2}
            maxLength={MAX_NOTE_LENGTH}
            value={note}
            disabled={inFlight}
            aria-describedby="cash-count-note-hint"
            onChange={(event) => setNote(event.target.value)}
          />
          <small id="cash-count-note-hint">{noteProblem ?? "Anything worth recording, such as where a short was last seen."}</small>
        </label>

        <div className="qsh-actions">
          <button type="button" className="qsh-button qd-focusable" disabled={inFlight} onClick={onClose}>Cancel</button>
          <button type="button" className="qsh-button qsh-button--primary qd-focusable" disabled={!ready || inFlight} aria-busy={inFlight} onClick={() => void submit()}>
            {inFlight ? "Closing…" : "Submit count and close"}
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
