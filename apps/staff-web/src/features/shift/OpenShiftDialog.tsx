"use client";

import { X } from "lucide-react";
import { useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { pesosToCentavos } from "../shared/format";
import { shiftViewSchema } from "./shift-schema";
import { MAX_FLOAT_CENTAVOS, amountError, shiftRefusal } from "./shift-view";
import type { ShiftView } from "./shift-view";

interface OpenShiftDialogProps {
  /** Hands the opened shift to the caller, which redraws the drawer card from it. */
  onOpened(shift: ShiftView): void;
  onClose(): void;
}

type Phase = { kind: "editing" } | { kind: "sending" } | { kind: "refused"; message: string };

/**
 * Opening the drawer. The only figure it takes is the float counted into it, because that is the only one the
 * person opening knows; the business date is the server's, in Philippine time.
 *
 * One `clientRequestId` is generated when the dialog opens, so a double-tapped Open is the replay the API
 * answers from the shift it already opened rather than a second drawer.
 */
export function OpenShiftDialog({ onOpened, onClose }: Readonly<OpenShiftDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const [float, setFloat] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });

  const centavos = float.trim() === "" ? undefined : pesosToCentavos(float.trim());
  const error = float.trim() === "" ? undefined : amountError(centavos, 0, MAX_FLOAT_CENTAVOS);
  const inFlight = phase.kind === "sending";
  const ready = centavos !== undefined && error === undefined;

  async function open() {
    if (inFlight || !ready) return;
    setPhase({ kind: "sending" });
    try {
      const shift = await adminRequest("/api/shifts", shiftViewSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId, openingFloatCentavos: centavos }),
      });
      onOpened(shift);
    } catch (failure) {
      setPhase({ kind: "refused", message: shiftRefusal(failure instanceof AdminApiError ? failure.code : undefined) });
    }
  }

  return (
    <AccessibleDialog className="qsh-dialog" labelledBy="open-shift-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="open-shift-title">Open a shift</h2>
          <p className="qo-detail__eyebrow">Count the float into the drawer first.</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qsh-error" role="alert">{phase.message}</p> : null}

        <label className="qsh-field">
          <span>Opening float</span>
          <input
            type="text"
            inputMode="decimal"
            autoComplete="off"
            value={float}
            disabled={inFlight}
            data-dialog-initial-focus
            aria-describedby="open-shift-hint"
            onChange={(event) => setFloat(event.target.value)}
          />
          <small id="open-shift-hint">{error ?? "What the drawer starts with, in pesos. Zero is a drawer that starts empty."}</small>
        </label>

        <div className="qsh-actions">
          <button type="button" className="qsh-button qd-focusable" disabled={inFlight} onClick={onClose}>Cancel</button>
          <button type="button" className="qsh-button qsh-button--primary qd-focusable" disabled={!ready || inFlight} aria-busy={inFlight} onClick={() => void open()}>
            {inFlight ? "Opening…" : "Open shift"}
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
