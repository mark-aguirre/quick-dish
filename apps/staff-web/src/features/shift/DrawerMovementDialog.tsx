"use client";

import { X } from "lucide-react";
import { useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { ManagerOverrideDialog } from "../shared/ManagerOverrideDialog";
import { formatPhp, pesosToCentavos } from "../shared/format";
import { cashMovementViewSchema } from "./shift-schema";
import {
  MAX_MOVEMENT_CENTAVOS,
  MAX_NOTE_LENGTH,
  MIN_MOVEMENT_CENTAVOS,
  MOVEMENT_KINDS,
  MOVEMENT_KIND_LABELS,
  MOVEMENT_REASONS,
  MOVEMENT_REASON_LABELS,
  amountError,
  noteError,
  normalizeNote,
  shiftRefusal,
} from "./shift-view";
import type { CashMovementKind, CashMovementReason, CashMovementView } from "./shift-view";

interface DrawerMovementDialogProps {
  shiftId: string;
  /** Hands the recorded movement to the caller, which adds it to the drawer card and the movement list. */
  onRecorded(movement: CashMovementView): void;
  onClose(): void;
}

type Phase =
  | { kind: "editing" }
  | { kind: "sending" }
  | { kind: "override" }
  | { kind: "refused"; message: string };

/**
 * Money put into or taken out of an open drawer, with the reason on the record. The list of reasons is fixed,
 * so a drawer can be read a year later without parsing prose, and a movement can never be edited or removed:
 * a mistake is reversed by its opposite, recorded as a correction.
 *
 * A cashier holds this permission only through a manager's approval, so the API answers `override-required`
 * and the shipped approval prompt opens. A manager or an administrator never sees it.
 */
export function DrawerMovementDialog({ shiftId, onRecorded, onClose }: Readonly<DrawerMovementDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const [kind, setKind] = useState<CashMovementKind>("PAID_OUT");
  const [amount, setAmount] = useState("");
  const [reasonCode, setReasonCode] = useState<CashMovementReason>("BANK_DEPOSIT");
  const [note, setNote] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });

  const centavos = amount.trim() === "" ? undefined : pesosToCentavos(amount.trim());
  const amountProblem = amount.trim() === "" ? undefined : amountError(centavos, MIN_MOVEMENT_CENTAVOS, MAX_MOVEMENT_CENTAVOS);
  const noteProblem = noteError(reasonCode, note);
  const inFlight = phase.kind === "sending";
  const ready = centavos !== undefined && amountProblem === undefined && noteProblem === undefined;

  async function record(managerOverrideToken?: string) {
    if (!ready) return;
    setPhase({ kind: "sending" });
    try {
      const movement = await adminRequest(`/api/shifts/${shiftId}/cash-movements`, cashMovementViewSchema, {
        method: "POST",
        body: JSON.stringify({
          clientRequestId,
          kind,
          amountCentavos: centavos,
          reasonCode,
          note: normalizeNote(note),
          ...(managerOverrideToken ? { managerOverrideToken } : {}),
        }),
      });
      onRecorded(movement);
    } catch (failure) {
      const code = failure instanceof AdminApiError ? failure.code : undefined;
      if (code === "override-required") {
        setPhase({ kind: "override" });
        return;
      }
      setPhase({ kind: "refused", message: shiftRefusal(code) });
    }
  }

  if (phase.kind === "override") {
    return (
      <ManagerOverrideDialog
        permission="CASH_DRAWER_ADJUST"
        action={`${MOVEMENT_KIND_LABELS[kind]} ${formatPhp(centavos ?? 0)}`}
        onGranted={(token) => void record(token)}
        onClose={() => setPhase({ kind: "editing" })}
      />
    );
  }

  return (
    <AccessibleDialog className="qsh-dialog" labelledBy="drawer-movement-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="drawer-movement-title">Record a drawer movement</h2>
          <p className="qo-detail__eyebrow">Cash into or out of the open drawer, with its reason.</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qsh-error" role="alert">{phase.message}</p> : null}

        <fieldset className="qsh-choice" disabled={inFlight}>
          <legend>Direction</legend>
          {MOVEMENT_KINDS.map((option) => (
            <label key={option} className="qsh-choice__option" data-selected={kind === option || undefined}>
              <input type="radio" name="movement-kind" checked={kind === option} onChange={() => setKind(option)} />
              <span>{MOVEMENT_KIND_LABELS[option]}</span>
            </label>
          ))}
        </fieldset>

        <label className="qsh-field">
          <span>Amount</span>
          <input
            type="text"
            inputMode="decimal"
            autoComplete="off"
            value={amount}
            disabled={inFlight}
            data-dialog-initial-focus
            aria-describedby="drawer-movement-hint"
            onChange={(event) => setAmount(event.target.value)}
          />
          <small id="drawer-movement-hint">{amountProblem ?? "How much moved, in pesos. The direction above carries the sign."}</small>
        </label>

        <label className="qsh-field">
          <span>Reason</span>
          <select value={reasonCode} disabled={inFlight} onChange={(event) => setReasonCode(event.target.value as CashMovementReason)}>
            {MOVEMENT_REASONS.map((option) => (
              <option key={option} value={option}>{MOVEMENT_REASON_LABELS[option]}</option>
            ))}
          </select>
        </label>

        <label className="qsh-field">
          <span>{reasonCode === "OTHER" ? "Note" : "Note (optional)"}</span>
          <textarea
            rows={2}
            maxLength={MAX_NOTE_LENGTH}
            value={note}
            disabled={inFlight}
            aria-describedby="drawer-movement-note-hint"
            onChange={(event) => setNote(event.target.value)}
          />
          <small id="drawer-movement-note-hint">{noteProblem ?? "What this movement was for. Required when the reason is something else."}</small>
        </label>

        <div className="qsh-actions">
          <button type="button" className="qsh-button qd-focusable" disabled={inFlight} onClick={onClose}>Cancel</button>
          <button type="button" className="qsh-button qsh-button--primary qd-focusable" disabled={!ready || inFlight} aria-busy={inFlight} onClick={() => void record()}>
            {inFlight ? "Recording…" : "Record movement"}
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
