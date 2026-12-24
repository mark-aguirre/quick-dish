"use client";

import { Printer, X } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import type { StaffRole } from "../../lib/staff-access";
import { AdminApiError, adminRequest, adminRequestOrNone } from "../shared/admin-api";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { useDemoControlProps } from "../shared/demo";
import { formatManilaDate, formatManilaDateTime, formatPhp } from "../shared/format";
import { CashCountDialog } from "./CashCountDialog";
import { DrawerMovementDialog } from "./DrawerMovementDialog";
import { OpenShiftDialog } from "./OpenShiftDialog";
import { RegisterReadView } from "./RegisterReadView";
import { ShiftHistoryTable } from "./ShiftHistoryTable";
import { currentShiftViewSchema, registerListSchema, registerReadViewSchema, shiftPageSchema, shiftViewSchema, zReadPageSchema, zReadViewSchema } from "./shift-schema";
import {
  MOVEMENT_KIND_LABELS,
  MOVEMENT_REASON_LABELS,
  businessDateChoice,
  businessDateLabel,
  canApproveVariance,
  canCloseBusinessDay,
  defaultRegisterId,
  openableRegisters,
  readRefusal,
  shiftRefusal,
} from "./shift-view";
import type { CurrentShiftView, Register, RegisterRead, ShiftView, ZRead } from "./shift-view";

interface ShiftWorkspaceProps {
  /** The roles of the signed-in member, from the verified session cookie. The API enforces its own. */
  roles: readonly StaffRole[];
}

type LoadState = "loading" | "ready" | "error";
type Notice = { tone: "status" | "alert"; text: string };
type Dialog =
  | { kind: "none" }
  | { kind: "open-shift" }
  /** The count carries the shift's id, so the verdict panel survives the reload that follows the close. */
  | { kind: "count"; shiftId: string }
  | { kind: "movement"; shiftId: string }
  | { kind: "read"; document: RegisterRead; registerName?: string };

/**
 * The drawer screen: a cashier opens a shift on one register, records what moves in and out of it, takes an
 * X-read and counts it blind at the end; a manager closes the business day with a Z-read.
 *
 * Everything above the business-day panel is one register's. The chooser at the top says which drawer the screen
 * is working, each register is counted on its own, and two of them can be trading at the same time; the Z-read
 * below is the restaurant's, and adds every register's closed shifts together.
 *
 * Nothing on the open-shift panel states what the drawer should hold. The expected total exists on the server
 * and appears only once a count has been submitted, which is the whole reason a count means anything.
 */
export function ShiftWorkspace({ roles }: Readonly<ShiftWorkspaceProps>) {
  const demo = useDemoControlProps();
  const [registers, setRegisters] = useState<readonly Register[]>([]);
  const [registerId, setRegisterId] = useState<string>();
  const [current, setCurrent] = useState<CurrentShiftView>();
  const [shifts, setShifts] = useState<readonly ShiftView[]>([]);
  const [zReads, setZReads] = useState<readonly ZRead[]>([]);
  const [state, setState] = useState<LoadState>("loading");
  const [attempt, setAttempt] = useState(0);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<Notice>();
  const [dialog, setDialog] = useState<Dialog>({ kind: "none" });

  const closesTheDay = canCloseBusinessDay(roles);
  const dateChoice = businessDateChoice();
  const [businessDate, setBusinessDate] = useState<string>(dateChoice.suggested ?? "");

  const load = useCallback(async (signal: AbortSignal) => {
    try {
      const chosen = registerId === undefined ? "" : `?registerId=${encodeURIComponent(registerId)}`;
      const [registerList, openShift, shiftPage, zReadPage] = await Promise.all([
        adminRequest("/api/shifts/registers", registerListSchema, { signal }),
        adminRequestOrNone(`/api/shifts/current${chosen}`, currentShiftViewSchema, { signal }),
        adminRequest("/api/shifts?size=10", shiftPageSchema, { signal }),
        closesTheDay ? adminRequest("/api/z-reads?size=5", zReadPageSchema, { signal }) : Promise.resolve(undefined),
      ]);
      if (signal.aborted) return;
      setRegisters(registerList.items);
      // Until a drawer is chosen, the screen follows the one that is trading, so a cashier who opens it
      // mid-shift lands on their own drawer rather than on an empty chooser.
      setRegisterId(defaultRegisterId(registerList.items, registerId));
      setCurrent(openShift);
      setShifts(shiftPage.items);
      setZReads(zReadPage?.items ?? []);
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, [closesTheDay, registerId]);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [attempt, load]);

  function refresh() {
    setAttempt((count) => count + 1);
  }

  async function takeXRead(shiftId: string, registerName?: string) {
    if (busy) return;
    setBusy(true);
    setNotice(undefined);
    try {
      const document = await adminRequest(`/api/shifts/${shiftId}/x-reads`, registerReadViewSchema, { method: "POST" });
      setDialog({ kind: "read", document, registerName });
    } catch (error) {
      setNotice({ tone: "alert", text: readRefusal(error instanceof AdminApiError ? error.code : undefined) });
    } finally {
      setBusy(false);
    }
  }

  async function approveVariance(shiftId: string) {
    if (busy) return;
    setBusy(true);
    setNotice(undefined);
    try {
      await adminRequest(`/api/shifts/${shiftId}/variance-approval`, shiftViewSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId: crypto.randomUUID() }),
      });
      setNotice({ tone: "status", text: "The variance is approved and on the record." });
      refresh();
    } catch (error) {
      setNotice({ tone: "alert", text: shiftRefusal(error instanceof AdminApiError ? error.code : undefined) });
    } finally {
      setBusy(false);
    }
  }

  async function takeZRead() {
    if (busy || businessDate === "") return;
    setBusy(true);
    setNotice(undefined);
    try {
      const zRead = await adminRequest("/api/z-reads", zReadViewSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId: crypto.randomUUID(), businessDate }),
      });
      setNotice({ tone: "status", text: `Z-read ${zRead.zNumber} closed ${businessDateLabel(zRead.businessDate)}.` });
      setDialog({ kind: "read", document: zRead });
      refresh();
    } catch (error) {
      setNotice({ tone: "alert", text: readRefusal(error instanceof AdminApiError ? error.code : undefined) });
    } finally {
      setBusy(false);
    }
  }

  const shift = current?.shift;
  const drawer = current?.drawer;
  const live = openableRegisters(registers);
  const chosenRegister = registers.find((register) => register.id === registerId);
  // Every drawer still trading, not just the one on screen: the Z-read is the restaurant's and is refused while
  // any of them is open, so the day panel has to count them all.
  const openShiftCount = registers.filter((register) => register.openShiftId !== null).length;

  return (
    <section className="qsh-workspace" aria-labelledby="shift-title">
      <header className="qst-header">
        <div>
          <h1 id="shift-title" className="qd-title-accent">Shift</h1>
          <p>The cash drawer, its count at the end, and the read that closes a business day.</p>
        </div>
        <div className="qst-header__actions">
          {live.length > 1 ? (
            <label className="qsh-field qsh-field--inline">
              <span>Register</span>
              <select
                value={registerId ?? ""}
                disabled={busy}
                data-testid="shift-register-chooser"
                onChange={(event) => { setRegisterId(event.target.value); setNotice(undefined); }}
              >
                {live.map((register) => (
                  <option key={register.id} value={register.id}>{register.name}</option>
                ))}
              </select>
            </label>
          ) : null}
          <button type="button" className="qsh-button" disabled={busy} onClick={refresh}>Refresh</button>
        </div>
      </header>

      {state === "loading" ? <p className="qst-state" role="status">Loading the drawer…</p> : null}
      {state === "error" ? (
        <div className="qst-state" role="alert">
          <h2>The drawer could not load</h2>
          <p>Check the connection and try again.</p>
          <button className="qsh-button qsh-button--primary" type="button" onClick={() => { setState("loading"); refresh(); }}>Try again</button>
        </div>
      ) : null}

      {notice ? <p className={`qst-notice qst-notice--${notice.tone}`} role={notice.tone}>{notice.text}</p> : null}

      {state === "ready" ? (
        <div className="qsh-panels">
          <section className="qsh-panel" aria-labelledby="shift-drawer-title">
            <h2 id="shift-drawer-title">{shift ? `This shift · ${shift.registerName}` : "This shift"}</h2>

            {shift && drawer ? (
              <>
                <p className="qsh-panel__meta" data-testid="shift-open-since">
                  Opened {formatManilaDateTime(shift.openedAt)} by {shift.openedBy.displayName} · business date {formatManilaDate(`${shift.businessDate}T00:00:00Z`)}
                </p>
                <dl className="qsh-drawer" data-testid="shift-live-drawer">
                  <div><dt>Opening float</dt><dd className="qo-money">{formatPhp(drawer.openingFloatCentavos)}</dd></div>
                  <div><dt>Cash sales ({drawer.cashSaleCount})</dt><dd className="qo-money">{formatPhp(drawer.cashSalesCentavos)}</dd></div>
                  <div><dt>Cash refunded</dt><dd className="qo-money">-{formatPhp(drawer.cashRefundedCentavos)}</dd></div>
                  <div><dt>Money in</dt><dd className="qo-money">{formatPhp(drawer.paidInCentavos)}</dd></div>
                  <div><dt>Money out</dt><dd className="qo-money">-{formatPhp(drawer.paidOutCentavos)}</dd></div>
                </dl>
                <p className="qsh-hint">Count the drawer before you read what it should hold. The expected total is shown with your count.</p>

                <div className="qsh-actions">
                  <button type="button" className="qsh-button" disabled={busy} {...demo} onClick={() => setDialog({ kind: "movement", shiftId: shift.id })}>Record money in or out</button>
                  <button type="button" className="qsh-button" disabled={busy} aria-busy={busy} {...demo} onClick={() => void takeXRead(shift.id, shift.registerName)}>Take X-read</button>
                  <button type="button" className="qsh-button qsh-button--primary" disabled={busy} {...demo} onClick={() => setDialog({ kind: "count", shiftId: shift.id })}>Count and close</button>
                </div>

                <h3 className="qsh-subhead">Drawer movements</h3>
                {shift.movements.length === 0 ? (
                  <p className="qsh-empty">Nothing has been put in or taken out of this drawer.</p>
                ) : (
                  <ul className="qsh-movements" data-testid="shift-movements">
                    {shift.movements.map((movement) => (
                      <li key={movement.id}>
                        <span>
                          {MOVEMENT_KIND_LABELS[movement.kind]} · {MOVEMENT_REASON_LABELS[movement.reasonCode]} · {formatManilaDateTime(movement.recordedAt)}
                          <small>{movement.actor.displayName}{movement.approvedBy ? ` · approved by ${movement.approvedBy.displayName}` : ""}{movement.note ? ` · ${movement.note}` : ""}</small>
                        </span>
                        <span className="qo-money">{movement.kind === "PAID_OUT" ? "-" : ""}{formatPhp(movement.amountCentavos)}</span>
                      </li>
                    ))}
                  </ul>
                )}
              </>
            ) : (
              <>
                <p className="qsh-empty" data-testid="shift-none-open">
                  {chosenRegister
                    ? `No shift is open on ${chosenRegister.name}. Cash can only be taken or returned against an open drawer.`
                    : "No shift is open. Cash can only be taken or returned against an open drawer."}
                </p>
                <div className="qsh-actions">
                  <button type="button" className="qsh-button qsh-button--primary" disabled={busy} {...demo} onClick={() => setDialog({ kind: "open-shift" })}>Open a shift</button>
                </div>
              </>
            )}
          </section>

          {closesTheDay ? (
            <section className="qsh-panel" aria-labelledby="shift-day-title" data-testid="shift-business-day">
              <h2 id="shift-day-title">Business day</h2>
              <p className="qsh-panel__meta">
                A Z-read is numbered, stored and never changes. Taking it locks the date it names: no shift can be opened for that date or
                any earlier one afterwards.
              </p>

              <label className="qsh-field">
                <span>Business date this read closes</span>
                <select value={businessDate} disabled={busy} onChange={(event) => setBusinessDate(event.target.value)}>
                  {dateChoice.mustChoose ? <option value="">Choose a date</option> : null}
                  <option value={dateChoice.today}>{businessDateLabel(dateChoice.today)} (today)</option>
                  <option value={dateChoice.yesterday}>{businessDateLabel(dateChoice.yesterday)} (yesterday)</option>
                </select>
                <small>
                  {dateChoice.mustChoose
                    ? "It is past midnight, so say which day this read closes. A read taken now usually means the night that just ended."
                    : businessDate === ""
                      ? "Choose the date this read closes."
                      : `This will lock ${businessDateLabel(businessDate)}.`}
                </small>
              </label>

              {openShiftCount > 0 ? (
                <p className="qsh-hint" data-testid="shift-day-blocked">
                  {openShiftCount === 1
                    ? "A shift is still open. Count and close it before closing the day."
                    : `${openShiftCount} shifts are still open. Count and close each drawer before closing the day.`}
                </p>
              ) : null}

              <div className="qsh-actions">
                <button
                  type="button"
                  className="qsh-button qsh-button--primary"
                  disabled={busy || businessDate === "" || openShiftCount > 0}
                  aria-busy={busy}
                  {...demo}
                  onClick={() => void takeZRead()}
                >
                  Take Z-read
                </button>
              </div>

              <h3 className="qsh-subhead">Last reads</h3>
              {zReads.length === 0 ? (
                <p className="qsh-empty">No business day has been closed yet.</p>
              ) : (
                <ul className="qsh-reads" data-testid="shift-z-reads">
                  {zReads.map((zRead) => (
                    <li key={zRead.zReadId}>
                      <span>
                        Z {zRead.zNumber} · {businessDateLabel(zRead.businessDate)}
                        <small>{zRead.takenBy.displayName} · {formatManilaDateTime(zRead.takenAt)}</small>
                      </span>
                      <span className="qo-money">{formatPhp(zRead.sales.netSalesCentavos)}</span>
                      <a className="qsh-button qd-focusable" href={`/shift/z-reads/${zRead.zReadId}`}>Open</a>
                    </li>
                  ))}
                </ul>
              )}
            </section>
          ) : null}
        </div>
      ) : null}

      {state === "ready" ? (
        <section className="qsh-panel" aria-labelledby="shift-history-title">
          <h2 id="shift-history-title">Shifts</h2>
          <ShiftHistoryTable
            shifts={shifts}
            canApprove={canApproveVariance(roles)}
            busy={busy}
            onApprove={(shiftId) => void approveVariance(shiftId)}
            onRead={(shiftId) => void takeXRead(shiftId, shifts.find((row) => row.id === shiftId)?.registerName)}
          />
        </section>
      ) : null}

      {dialog.kind === "open-shift" ? (
        <OpenShiftDialog
          registers={registers}
          registerId={registerId}
          onOpened={(opened) => {
            setDialog({ kind: "none" });
            setRegisterId(opened.registerId);
            setNotice({ tone: "status", text: `${opened.registerName} is open. Cash taken at that counter now belongs to this drawer.` });
            refresh();
          }}
          onClose={() => setDialog({ kind: "none" })}
        />
      ) : null}

      {dialog.kind === "count" ? (
        <CashCountDialog
          shiftId={dialog.shiftId}
          onClosed={(closed) => setNotice({ tone: closed.withinTolerance === false ? "alert" : "status", text: "The drawer is counted and the shift is closed." })}
          onClose={() => { setDialog({ kind: "none" }); refresh(); }}
        />
      ) : null}

      {dialog.kind === "movement" ? (
        <DrawerMovementDialog
          shiftId={dialog.shiftId}
          onRecorded={() => { setDialog({ kind: "none" }); setNotice({ tone: "status", text: "The movement is on the record." }); refresh(); }}
          onClose={() => setDialog({ kind: "none" })}
        />
      ) : null}

      {dialog.kind === "read" ? (
        <AccessibleDialog className="qsh-read-dialog" labelledBy="shift-read-title" onClose={() => setDialog({ kind: "none" })}>
          <header className="qo-detail__header qsh-read-dialog__bar">
            <div>
              <h2 id="shift-read-title">{dialog.document.kind === "Z" ? "Z-read" : "X-read"}</h2>
              <p className="qo-detail__eyebrow">
                {dialog.document.kind === "Z"
                  ? "The day is closed, across every register. This document never changes."
                  : "A reading of this drawer. Nothing is stored and nothing is locked."}
              </p>
            </div>
            <div className="qsh-read-dialog__actions">
              <button type="button" className="qsh-button qsh-button--primary qd-focusable" data-testid="shift-read-print" onClick={() => window.print()}>
                <Printer aria-hidden="true" />Print
              </button>
              <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" data-dialog-initial-focus onClick={() => setDialog({ kind: "none" })}><X aria-hidden="true" /></button>
            </div>
          </header>
          <RegisterReadView document={dialog.document} registerName={dialog.registerName} />
        </AccessibleDialog>
      ) : null}
    </section>
  );
}
