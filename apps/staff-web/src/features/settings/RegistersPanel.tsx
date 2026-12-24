"use client";

import { useCallback, useEffect, useState } from "react";
import { StatusBadge } from "@quickdish/ui";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { useDemoControlProps } from "../shared/demo";
import { formatManilaDate } from "../shared/format";
import { registerListSchema, registerSchema } from "../shift/shift-schema";
import { MAX_REGISTER_NAME_LENGTH, registerNameError, registerRefusal } from "../shift/shift-view";
import type { Register } from "../shift/shift-view";

type LoadState = "loading" | "ready" | "error";
type Notice = { tone: "status" | "alert"; text: string };

/**
 * The restaurant's named drawers: what they are called, which of them are still in use, and which is trading
 * right now.
 *
 * A register is retired, never deleted. A retired drawer still names the shifts, payments and Z-reads it took,
 * and its name stays reserved, because reusing it would make two different drawers read as one on a report. A
 * drawer with an open shift refuses retirement outright: its money has not been counted yet.
 */
export function RegistersPanel() {
  const demo = useDemoControlProps();
  const [registers, setRegisters] = useState<readonly Register[]>([]);
  const [state, setState] = useState<LoadState>("loading");
  const [attempt, setAttempt] = useState(0);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<Notice>();
  const [name, setName] = useState("");
  const [renaming, setRenaming] = useState<{ id: string; name: string }>();

  const load = useCallback(async (signal: AbortSignal) => {
    try {
      const list = await adminRequest("/api/shifts/registers", registerListSchema, { signal });
      if (signal.aborted) return;
      setRegisters(list.items);
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [attempt, load]);

  async function save(body: { registerId?: string; name: string; active?: boolean }, success: string) {
    if (busy) return;
    setBusy(true);
    setNotice(undefined);
    try {
      await adminRequest("/api/shifts/registers", registerSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId: crypto.randomUUID(), ...body }),
      });
      setNotice({ tone: "status", text: success });
      setAttempt((count) => count + 1);
    } catch (error) {
      setNotice({ tone: "alert", text: registerRefusal(error instanceof AdminApiError ? error.code : undefined) });
    } finally {
      setBusy(false);
    }
  }

  const addError = name.trim() === "" ? undefined : registerNameError(name);
  const renameError = renaming === undefined ? undefined : registerNameError(renaming.name);

  return (
    <section className="qst-card" aria-labelledby="qst-registers-title">
      <div className="qst-card__head">
        <h2 id="qst-registers-title">Registers</h2>
        <button className="qst-button" type="button" disabled={busy} onClick={() => setAttempt((count) => count + 1)}>Refresh</button>
      </div>
      <p className="qst-hint">
        Each register is its own drawer: its own opening float, its own movements and its own count. The Z-read
        adds every register together for the business day.
      </p>

      {state === "loading" ? <p className="qst-hint" role="status">Loading the registers…</p> : null}
      {state === "error" ? (
        <p className="qst-error" role="alert">The registers could not load. Check the connection and refresh.</p>
      ) : null}
      {notice ? <p className={notice.tone === "alert" ? "qst-error" : "qst-hint"} role={notice.tone}>{notice.text}</p> : null}

      {state === "ready" ? (
        <ul className="qst-list" data-testid="registers-list">
          {registers.map((register) => (
            <li key={register.id} className="qst-list__item">
              {renaming?.id === register.id ? (
                <div className="qst-field">
                  <label htmlFor={`qst-register-${register.id}`}>New name for {register.name}</label>
                  <input
                    id={`qst-register-${register.id}`}
                    value={renaming.name}
                    maxLength={MAX_REGISTER_NAME_LENGTH}
                    disabled={busy}
                    aria-invalid={renameError ? true : undefined}
                    onChange={(event) => setRenaming({ id: register.id, name: event.target.value })}
                  />
                  {renameError ? <p className="qst-error" role="alert">{renameError}</p> : null}
                  <div className="qst-dialog__actions">
                    <button className="qst-button" type="button" disabled={busy} onClick={() => setRenaming(undefined)}>Cancel</button>
                    <button
                      className="qst-button qst-button--primary"
                      type="button"
                      disabled={busy || renameError !== undefined || renaming.name.trim() === ""}
                      {...demo}
                      onClick={() => { const next = renaming.name.trim(); setRenaming(undefined); void save({ registerId: register.id, name: next, active: register.active }, `The register is now called ${next}.`); }}
                    >
                      Save name
                    </button>
                  </div>
                </div>
              ) : (
                <>
                  <span className="qst-list__text">
                    <span className="qst-list__title">{register.name}</span>
                    <small>
                      Added {formatManilaDate(register.createdAt)}
                      {register.openShiftId ? " · a shift is open on it" : ""}
                    </small>
                  </span>
                  <StatusBadge tone={register.active ? "success" : "warning"} label="Register">
                    {register.active ? "In use" : "Retired"}
                  </StatusBadge>
                  <span className="qst-list__actions">
                    <button className="qst-button" type="button" disabled={busy} onClick={() => setRenaming({ id: register.id, name: register.name })}>Rename</button>
                    {register.active ? (
                      <button
                        className="qst-button"
                        type="button"
                        disabled={busy || register.openShiftId !== null}
                        {...demo}
                        onClick={() => void save({ registerId: register.id, name: register.name, active: false }, `${register.name} is retired. Its past shifts and reads are untouched.`)}
                      >
                        Retire
                      </button>
                    ) : (
                      <button
                        className="qst-button"
                        type="button"
                        disabled={busy}
                        {...demo}
                        onClick={() => void save({ registerId: register.id, name: register.name, active: true }, `${register.name} is in use again.`)}
                      >
                        Put back in use
                      </button>
                    )}
                  </span>
                </>
              )}
            </li>
          ))}
        </ul>
      ) : null}

      <div className="qst-field">
        <label htmlFor="qst-register-new">Add a register</label>
        <input
          id="qst-register-new"
          value={name}
          maxLength={MAX_REGISTER_NAME_LENGTH}
          disabled={busy || state !== "ready"}
          placeholder="Register 2"
          aria-invalid={addError ? true : undefined}
          aria-describedby={addError ? "qst-register-new-error" : "qst-register-new-hint"}
          onChange={(event) => setName(event.target.value)}
        />
        <p className="qst-hint" id="qst-register-new-hint">The name a report and the register chooser show. It has to be unique in this restaurant.</p>
        {addError ? <p className="qst-error" id="qst-register-new-error" role="alert">{addError}</p> : null}
        <button
          className="qst-button qst-button--primary"
          type="button"
          disabled={busy || state !== "ready" || name.trim() === "" || addError !== undefined}
          {...demo}
          onClick={() => { const next = name.trim(); setName(""); void save({ name: next }, `${next} is ready. A cashier can open a shift on it now.`); }}
        >
          Add register
        </button>
      </div>
    </section>
  );
}
