"use client";

import { X } from "lucide-react";
import { useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { pesosToCentavos } from "../shared/format";
import { shiftViewSchema } from "./shift-schema";
import { MAX_FLOAT_CENTAVOS, amountError, openableRegisters, shiftRefusal } from "./shift-view";
import type { Register, ShiftView } from "./shift-view";

interface OpenShiftDialogProps {
  /** The restaurant's drawers. The chooser offers the live ones that are not already trading. */
  registers: readonly Register[];
  /** The drawer this terminal is working, which the chooser starts on. */
  registerId?: string;
  /** Hands the opened shift to the caller, which redraws the drawer card from it. */
  onOpened(shift: ShiftView): void;
  onClose(): void;
}

type Phase = { kind: "editing" } | { kind: "sending" } | { kind: "refused"; message: string };

/**
 * Opening a drawer. It takes two things: which register is being opened, and the float counted into it. Both are
 * things only the person opening knows; the business date is the server's, in Philippine time.
 *
 * A drawer that already has a shift on it is not offered, because the one-open-shift rule is per register and a
 * second open on the same drawer is a refusal rather than a second drawer. A restaurant with one register shows
 * its name and nothing to choose, and one that has never named a drawer is asked for the float alone: the open
 * names no register and the server answers with the restaurant's single live one.
 *
 * One `clientRequestId` is generated when the dialog opens, so a double-tapped Open is the replay the API
 * answers from the shift it already opened rather than a second drawer.
 */
export function OpenShiftDialog({ registers, registerId, onOpened, onClose }: Readonly<OpenShiftDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const live = openableRegisters(registers);
  const free = live.filter((candidate) => candidate.openShiftId === null);
  // A restaurant that has never named a drawer has nothing to choose: the open names no register and the server
  // answers with the restaurant's single live one, creating `Main register` when it has none, exactly as the
  // contract says absent means. Only a restaurant whose drawers are all trading has to count one first.
  const unnamed = live.length === 0;
  const allTrading = !unnamed && free.length === 0;
  const [chosen, setChosen] = useState(() => free.find((candidate) => candidate.id === registerId)?.id ?? free[0]?.id ?? "");
  const [float, setFloat] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });

  const centavos = float.trim() === "" ? undefined : pesosToCentavos(float.trim());
  const error = float.trim() === "" ? undefined : amountError(centavos, 0, MAX_FLOAT_CENTAVOS);
  const inFlight = phase.kind === "sending";
  const ready = centavos !== undefined && error === undefined && (unnamed || chosen !== "");

  async function open() {
    if (inFlight || !ready) return;
    setPhase({ kind: "sending" });
    try {
      const shift = await adminRequest("/api/shifts", shiftViewSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId, registerId: chosen === "" ? null : chosen, openingFloatCentavos: centavos }),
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
          <p className="qo-detail__eyebrow">Choose the register and count the float into it first.</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qsh-error" role="alert">{phase.message}</p> : null}

        {unnamed ? null : allTrading ? (
          <p className="qsh-error" role="alert" data-testid="open-shift-no-register">
            Every register already has an open shift. Count and close one before opening another.
          </p>
        ) : (
          <label className="qsh-field">
            <span>Register</span>
            <select
              value={chosen}
              disabled={inFlight || free.length === 1}
              data-testid="open-shift-register"
              aria-describedby="open-shift-register-hint"
              onChange={(event) => setChosen(event.target.value)}
            >
              {free.map((candidate) => (
                <option key={candidate.id} value={candidate.id}>{candidate.name}</option>
              ))}
            </select>
            <small id="open-shift-register-hint">
              {free.length === 1 ? "The only register free to open right now." : "The drawer you are standing at. Each register is counted on its own."}
            </small>
          </label>
        )}

        <label className="qsh-field">
          <span>Opening float</span>
          <input
            type="text"
            inputMode="decimal"
            autoComplete="off"
            value={float}
            disabled={inFlight || allTrading}
            data-dialog-initial-focus
            aria-describedby="open-shift-hint"
            onChange={(event) => setFloat(event.target.value)}
          />
          <small id="open-shift-hint">{error ?? "What this drawer starts with, in pesos. Zero is a drawer that starts empty."}</small>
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
