"use client";

import { useState } from "react";
import { X } from "lucide-react";
import { ClaimEntryDialog } from "../order-entry/ClaimEntryDialog";
import type { StatutoryClaim } from "../order-entry/ClaimEntryDialog";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { staffTabDetailSchema } from "../shared/admin-schemas";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { formatPhp } from "../shared/format";
import { hasChairlessRound, liveRounds, seatLabels, splitModeLabel, splitRefusalSentence } from "./tabs-view";
import type { StaffTabDetail, TabSplitMode } from "./tabs-view";

interface SplitPlanDialogProps {
  detail: StaffTabDetail;
  onClose(): void;
  /** Called with the tab the API answered with, so the list and the panel read the same state. */
  onDone(detail: StaffTabDetail): void;
}

type Phase = { kind: "editing" } | { kind: "sending" } | { kind: "refused"; message: string };

/** How many units of one line each share pays for, indexed by share. */
type UnitsByShare = Readonly<Record<string, readonly number[]>>;

const MIN_SHARES = 2;
const MAX_SHARES = 20;

/** One line of one round, as the by-item assignment names it. */
interface AssignableLine {
  roundPublicId: string;
  roundSequence: number;
  orderItemId: string;
  name: string;
  quantity: number;
}

function assignableLines(detail: StaffTabDetail): readonly AssignableLine[] {
  return liveRounds(detail).flatMap((round) =>
    round.lines.map((line) => ({
      roundPublicId: round.publicId,
      roundSequence: round.roundSequence,
      orderItemId: line.orderItemId,
      name: line.name,
      quantity: line.quantity,
    })),
  );
}

/** Every unit of every line on share 1, which is where a cashier starts moving them from. */
function startingAssignment(lines: readonly AssignableLine[], shareCount: number): UnitsByShare {
  const units: Record<string, number[]> = {};
  for (const line of lines) {
    const row = Array.from({ length: shareCount }, () => 0);
    row[0] = line.quantity;
    units[line.orderItemId] = row;
  }
  return units;
}

/** How many units of one line are assigned, which must equal the line's own quantity. */
export function assignedUnits(units: UnitsByShare, orderItemId: string): number {
  return (units[orderItemId] ?? []).reduce((total, quantity) => total + quantity, 0);
}

/**
 * How many shares the plan will have, which the claim's share picker and the "every share pays for something"
 * rule both read. A seat split is as many shares as there are seats that ordered.
 */
export function plannedShareCount(mode: TabSplitMode, shareCount: number, seats: number): number {
  if (mode === "FULL") return 1;
  if (mode === "SEATS") return seats;
  return shareCount;
}

/**
 * Preparing a tab's bill at the counter: whole bill, evenly, by item or by seat, with at most one Senior or PWD
 * claim attached to the share that claims it.
 *
 * <p>It sends one `clientRequestId` generated when the dialog opened, so a double-tapped confirm is the replay
 * the API defines and never a second plan. No amount is sent and none is computed here: the server prices every
 * share, applies whichever of the restaurant's promotion and the statutory benefit is the better lawful one, and
 * freezes what each share owes.
 */
export function SplitPlanDialog({ detail, onClose, onDone }: Readonly<SplitPlanDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const lines = assignableLines(detail);
  const seats = seatLabels(detail);
  const chairless = hasChairlessRound(detail);

  const [mode, setMode] = useState<TabSplitMode>("FULL");
  const [shareCount, setShareCount] = useState(MIN_SHARES);
  const [units, setUnits] = useState<UnitsByShare>(() => startingAssignment(lines, MIN_SHARES));
  const [claim, setClaim] = useState<StatutoryClaim | null>(null);
  const [claimShareIndex, setClaimShareIndex] = useState(0);
  const [claimOpen, setClaimOpen] = useState(false);
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });

  const shares = plannedShareCount(mode, shareCount, seats.length);
  const inFlight = phase.kind === "sending";

  function changeShareCount(next: number) {
    const bounded = Math.min(MAX_SHARES, Math.max(MIN_SHARES, next));
    setShareCount(bounded);
    setUnits(startingAssignment(lines, bounded));
    if (claimShareIndex >= bounded) setClaimShareIndex(0);
  }

  function changeMode(next: TabSplitMode) {
    setMode(next);
    setClaimShareIndex(0);
    if (next === "ITEMS") setUnits(startingAssignment(lines, shareCount));
    setPhase((current) => (current.kind === "refused" ? { kind: "editing" } : current));
  }

  function assign(orderItemId: string, shareIndex: number, quantity: number) {
    setUnits((current) => {
      const row = [...(current[orderItemId] ?? Array.from({ length: shareCount }, () => 0))];
      row[shareIndex] = Math.max(0, quantity);
      return { ...current, [orderItemId]: row };
    });
  }

  const everyLineAssigned = lines.every((line) => assignedUnits(units, line.orderItemId) === line.quantity);
  const everyShareUsed = Array.from({ length: shareCount }, (_, index) => index)
    .every((index) => lines.some((line) => ((units[line.orderItemId] ?? [])[index] ?? 0) > 0));
  const seatsUnavailable = mode === "SEATS" && (chairless || seats.length === 0);
  const incomplete = mode === "ITEMS" ? !everyLineAssigned || !everyShareUsed : seatsUnavailable;

  async function confirm() {
    if (inFlight || incomplete) return;
    setPhase({ kind: "sending" });
    const body: Record<string, unknown> = { clientRequestId, mode };
    if (mode === "EVEN") body.shareCount = shareCount;
    if (mode === "ITEMS") {
      body.assignments = lines.flatMap((line) =>
        (units[line.orderItemId] ?? []).flatMap((quantity, shareIndex) =>
          quantity > 0 ? [{ roundPublicId: line.roundPublicId, orderItemId: line.orderItemId, quantity, shareIndex }] : [],
        ),
      );
    }
    if (claim) {
      body.statutoryClaim = {
        ...claim,
        customerName: claim.customerName.trim(),
        idReference: claim.idReference.trim(),
        shareIndex: claimShareIndex,
      };
    }
    try {
      const updated = await adminRequest(`/api/tabs/${detail.id}/splits`, staffTabDetailSchema, { method: "POST", body: JSON.stringify(body) });
      // The claim leaves this screen the moment the plan carries it.
      setClaim(null);
      onDone(updated);
      onClose();
    } catch (error) {
      setPhase({ kind: "refused", message: splitRefusalSentence(error instanceof AdminApiError ? error.code : undefined) });
    }
  }

  const shareOptions = mode === "SEATS"
    ? seats.map((label, index) => [index, label] as const)
    : Array.from({ length: shares }, (_, index) => [index, `Share ${index + 1}`] as const);

  // The claim is keyed in its own dialog, shown instead of this one rather than inside it: two modal dialogs at
  // once trap focus against each other. The plan being built is untouched while it is open.
  if (claimOpen) {
    return (
      <ClaimEntryDialog
        value={claim}
        onSave={(next) => { setClaim(next); setClaimOpen(false); }}
        onClose={() => setClaimOpen(false)}
      />
    );
  }

  return (
    <AccessibleDialog className="qtb-dialog qtb-split" labelledBy="split-plan-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="split-plan-title">Prepare the bill</h2>
          <p className="qo-detail__eyebrow">Tab {detail.tabNumber} · {detail.tableLabel} · {formatPhp(detail.amountDueCentavos)}</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qtb-error" role="alert">{phase.message}</p> : null}
        <p className="qtb-consequence">The table stops ordering once the bill is prepared, and every share&apos;s amount is fixed.</p>

        <fieldset className="qtb-split__modes" disabled={inFlight}>
          <legend>How is it being paid?</legend>
          {(["FULL", "EVEN", "ITEMS", "SEATS"] as const).map((option) => (
            <label key={option} className="qtb-split__mode">
              <input type="radio" name="split-mode" value={option} checked={mode === option} onChange={() => changeMode(option)} />
              <span>{splitModeLabel(option)}</span>
            </label>
          ))}
        </fieldset>

        {mode === "EVEN" || mode === "ITEMS" ? (
          <label className="qtb-field">
            <span>How many shares?</span>
            <input
              type="number"
              min={MIN_SHARES}
              max={MAX_SHARES}
              value={shareCount}
              disabled={inFlight}
              onChange={(event) => changeShareCount(Number.parseInt(event.target.value, 10) || MIN_SHARES)}
            />
          </label>
        ) : null}

        {mode === "SEATS" ? (
          chairless ? (
            <p className="qtb-error" role="alert">This tab has a round with no seat, so split it by item or evenly.</p>
          ) : seats.length === 0 ? (
            <p className="qtb-hint">No seat has ordered on this tab yet.</p>
          ) : (
            <p className="qtb-hint">One share per seat that ordered: {seats.join(", ")}.</p>
          )
        ) : null}

        {mode === "ITEMS" ? (
          <table className="qtb-split__items">
            <caption className="qd-sr-only">Units of each item, by share</caption>
            <thead>
              <tr>
                <th scope="col">Item</th>
                {Array.from({ length: shareCount }, (_, index) => <th key={index} scope="col">Share {index + 1}</th>)}
                <th scope="col">Assigned</th>
              </tr>
            </thead>
            <tbody>
              {lines.map((line) => {
                const assigned = assignedUnits(units, line.orderItemId);
                return (
                  <tr key={line.orderItemId} data-complete={assigned === line.quantity}>
                    <th scope="row">Round {line.roundSequence} · {line.name}</th>
                    {Array.from({ length: shareCount }, (_, index) => (
                      <td key={index}>
                        <label>
                          <span className="qd-sr-only">{line.name}, share {index + 1}</span>
                          <input
                            type="number"
                            min={0}
                            max={line.quantity}
                            value={(units[line.orderItemId] ?? [])[index] ?? 0}
                            disabled={inFlight}
                            onChange={(event) => assign(line.orderItemId, index, Number.parseInt(event.target.value, 10) || 0)}
                          />
                        </label>
                      </td>
                    ))}
                    <td>{assigned} of {line.quantity}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        ) : null}

        {mode === "ITEMS" && !everyLineAssigned ? (
          <p className="qtb-hint">Assign every unit exactly once before the bill can be prepared.</p>
        ) : null}
        {mode === "ITEMS" && everyLineAssigned && !everyShareUsed ? (
          <p className="qtb-hint">Every share has to pay for something. Give each one at least one unit.</p>
        ) : null}

        <div className="qtb-split__claim">
          <button className="qst-button" type="button" disabled={inFlight} onClick={() => setClaimOpen(true)}>
            {claim ? `${claim.type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD"} discount added` : "Add Senior or PWD discount"}
          </button>
          {claim && shareOptions.length > 1 ? (
            <label className="qtb-field">
              <span>Which share claims it?</span>
              <select value={claimShareIndex} disabled={inFlight} onChange={(event) => setClaimShareIndex(Number.parseInt(event.target.value, 10) || 0)}>
                {shareOptions.map(([index, label]) => <option key={index} value={index}>{label}</option>)}
              </select>
            </label>
          ) : null}
        </div>

        <div className="qtb-dialog__actions">
          <button className="qst-button" type="button" disabled={inFlight} onClick={onClose}>Keep ordering</button>
          <button className="qst-button qst-button--primary" type="button" disabled={incomplete || inFlight} aria-busy={inFlight} onClick={() => void confirm()}>
            {inFlight ? "Preparing…" : "Prepare bill"}
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
