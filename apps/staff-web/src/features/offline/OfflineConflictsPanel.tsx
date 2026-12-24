"use client";

import { useCallback, useEffect, useState } from "react";
import { adminRequest } from "../shared/admin-api";
import { offlineConflictPageSchema } from "./offline-schema";
import { OFFLINE_COMMAND_LABELS, conflictSentence } from "./offline-view";
import type { OfflineConflict } from "./offline-view";

type LoadState = "loading" | "ready" | "error";

/**
 * What the server refused when a terminal synced, for the manager who decides what to do about the sale each act
 * describes.
 *
 * <p>A refused act took no money and wrote nothing: there is no payment to void and no receipt to cancel. The
 * screen is therefore a reading, not a queue of buttons — the manager sees what the till recorded, why the server
 * would not apply it, and rings the sale up again if it is still owed. Nothing here can turn a refused act into a
 * sale, which is the whole point of refusing it.
 */
export function OfflineConflictsPanel() {
  const [conflicts, setConflicts] = useState<readonly OfflineConflict[]>([]);
  const [state, setState] = useState<LoadState>("loading");
  const [attempt, setAttempt] = useState(0);

  const load = useCallback(async (signal: AbortSignal) => {
    setState("loading");
    try {
      const page = await adminRequest("/api/offline/conflicts?page=0&size=50", offlineConflictPageSchema, { signal });
      if (signal.aborted) return;
      setConflicts(page.items);
      setState("ready");
    } catch {
      if (!signal.aborted) setState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [attempt, load]);

  return (
    <section className="qof-panel" aria-labelledby="offline-conflicts-title">
      <header className="qof-panel__header">
        <div>
          <h2 id="offline-conflicts-title">Refused offline acts</h2>
          <p className="qof-panel__meta">
            Each of these took no money and wrote nothing. Ring the sale up again if it is still owed.
          </p>
        </div>
        <button type="button" className="qof-panel__refresh qd-focusable" onClick={() => setAttempt((count) => count + 1)}>
          Refresh
        </button>
      </header>

      {state === "loading" ? <p className="qof-panel__meta">Reading…</p> : null}
      {state === "error" ? (
        <p className="qof-panel__error" role="alert">Couldn&apos;t read the refused acts. Check your connection and refresh.</p>
      ) : null}
      {state === "ready" && conflicts.length === 0 ? (
        <p className="qof-panel__meta" data-testid="offline-conflicts-empty">Nothing has been refused.</p>
      ) : null}

      {conflicts.length === 0 ? null : (
        <ul className="qof-conflicts">
          {conflicts.map((conflict) => (
            <li key={conflict.id} className="qof-conflict">
              <p className="qof-conflict__head">
                <strong>{OFFLINE_COMMAND_LABELS[conflict.kind]}</strong>
                <span className="qof-panel__meta">{conflict.registerName}</span>
              </p>
              <p className="qof-conflict__why">{conflictSentence(conflict.conflictCode)}</p>
              <p className="qof-panel__meta">{conflict.summary}</p>
              <p className="qof-panel__meta">
                Taken at the till {new Date(conflict.occurredAt).toLocaleString()}, refused{" "}
                {new Date(conflict.createdAt).toLocaleString()}.
              </p>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
