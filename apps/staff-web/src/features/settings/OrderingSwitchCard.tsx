"use client";

import { useState } from "react";
import { StatusBadge } from "@quickdish/ui";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { MAX_PAUSE_NOTE_LENGTH, noteError, pausedAtLabel } from "./settings-view";
import type { OrderingState } from "./settings-view";

interface OrderingSwitchCardProps {
  ordering: OrderingState;
  /** The message diners will see while ordering is paused. */
  note: string;
  busy: boolean;
  onNoteChange(note: string): void;
  onPause(): void;
  onResume(): void;
}

/**
 * The pause switch. Pausing is a commitment, so it asks first and says exactly what a diner can still do;
 * resuming is one tap. The switch is not part of the settings document, so saving a stale form can never
 * reopen a restaurant somebody else just paused.
 */
export function OrderingSwitchCard({ ordering, note, busy, onNoteChange, onPause, onResume }: OrderingSwitchCardProps) {
  const [confirming, setConfirming] = useState(false);
  const error = noteError(note);
  const paused = !ordering.acceptingOrders;

  return (
    <section className={`qst-card qst-ordering${paused ? " qst-ordering--paused" : ""}`} aria-labelledby="qst-ordering-title">
      <div className="qst-card__head">
        <h2 id="qst-ordering-title">Ordering</h2>
        <StatusBadge tone={paused ? "warning" : "success"} label="Ordering">{paused ? "Paused" : "Accepting orders"}</StatusBadge>
      </div>
      {paused ? (
        <>
          <p className="qst-ordering__state">Ordering is paused.</p>
          {ordering.pausedAt && <p className="qst-hint">Paused at {pausedAtLabel(ordering.pausedAt)}. Diners can still browse your menu.</p>}
          {ordering.note && <p className="qst-ordering__note">Diners see: {ordering.note}</p>}
          <button className="qst-button" type="button" disabled={busy} onClick={onResume}>Resume ordering</button>
        </>
      ) : (
        <>
          <p className="qst-ordering__state">You&apos;re accepting orders.</p>
          <div className="qst-field">
            <label htmlFor="qst-note">Message for diners</label>
            <input id="qst-note" value={note} maxLength={MAX_PAUSE_NOTE_LENGTH} disabled={busy} placeholder="We're catching up on orders. Back in 15 minutes." aria-invalid={error ? true : undefined} aria-describedby={error ? "qst-note-error" : "qst-note-hint"} onChange={(event) => onNoteChange(event.target.value)} />
            <p className="qst-hint" id="qst-note-hint">Diners see this instead of the default message.</p>
            {error && <p className="qst-error" id="qst-note-error" role="alert">{error}</p>}
          </div>
          <button className="qst-button qst-button--primary" type="button" disabled={busy || error !== undefined} onClick={() => setConfirming(true)}>Pause ordering</button>
        </>
      )}
      {confirming && (
        <AccessibleDialog labelledBy="qst-pause-title" onClose={() => setConfirming(false)}>
          <h2 id="qst-pause-title">Pause ordering?</h2>
          <p>Diners can still browse your menu, but they can&apos;t place new orders. Orders that are already being paid aren&apos;t affected.</p>
          <div className="qst-dialog__actions">
            <button className="qst-button" type="button" onClick={() => setConfirming(false)}>Keep ordering open</button>
            <button className="qst-button qst-button--primary" type="button" disabled={busy} onClick={() => { setConfirming(false); onPause(); }}>Pause ordering</button>
          </div>
        </AccessibleDialog>
      )}
    </section>
  );
}
