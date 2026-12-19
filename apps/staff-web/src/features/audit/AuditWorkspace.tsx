"use client";

import { ShieldCheck } from "lucide-react";
import { useCallback, useEffect, useMemo, useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { staffMemberPageSchema } from "../shared/admin-schemas";
import { AuditEventRow } from "./AuditEventRow";
import { auditEventPageSchema } from "./audit-schema";
import { CATEGORIES, CATEGORY_LABELS, MAX_RANGE_DAYS, PRESET_LABELS, auditQuery, auditRefusalSentence, isUsableRange, rangeForPreset } from "./audit-view";
import type { AuditCategory, AuditEventPage, AuditPreset, AuditRange } from "./audit-view";

type LoadState = "loading" | "ready" | "error";
type Actor = { id: string; displayName: string };

const PRESETS: readonly Exclude<AuditPreset, "custom">[] = ["today", "7-days", "this-month"];
const PAGE_SIZE = 25;

/**
 * The restaurant's own record of who did what. The trail is append-only and starts on the day this restaurant
 * moved to roles and audit, so an empty window says exactly that rather than showing a table of no rows.
 *
 * Every read is bounded: the API refuses a window wider than 92 days, and this screen refuses one too instead of
 * asking for a page it knows will be turned down.
 */
export function AuditWorkspace() {
  const [preset, setPreset] = useState<AuditPreset>("7-days");
  const initial = useMemo(() => rangeForPreset("7-days"), []);
  const [customFrom, setCustomFrom] = useState(initial.from);
  const [customTo, setCustomTo] = useState(initial.to);
  const [category, setCategory] = useState<AuditCategory | "">("");
  const [actorId, setActorId] = useState("");
  const [page, setPage] = useState(0);

  const [events, setEvents] = useState<AuditEventPage>();
  const [state, setState] = useState<LoadState>("loading");
  const [refusal, setRefusal] = useState<string>();
  const [actors, setActors] = useState<readonly Actor[]>([]);
  const [reloads, setReloads] = useState(0);

  const range: AuditRange = useMemo(
    () => (preset === "custom" ? { from: customFrom, to: customTo } : rangeForPreset(preset)),
    [customFrom, customTo, preset],
  );
  const usable = isUsableRange(range);
  const query = auditQuery(range, { category, actorId, page, size: PAGE_SIZE });

  const reload = useCallback(() => setReloads((value) => value + 1), []);

  // The actor filter names the restaurant's own team. A member who left is still named on their rows, so a
  // failure to read the team only costs the filter, never the trail.
  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      try {
        const team = await adminRequest("/api/staff/members?page=0&size=100", staffMemberPageSchema, { signal: controller.signal });
        if (controller.signal.aborted) return;
        setActors(team.items.map((member) => ({ id: member.id, displayName: member.displayName })));
      } catch {
        if (!controller.signal.aborted) setActors([]);
      }
    })();
    return () => controller.abort();
  }, []);

  // The body runs on a zero timer so no state is set synchronously inside the effect, which would cascade a render.
  useEffect(() => {
    if (!usable) return undefined;
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      setState("loading");
      setRefusal(undefined);
      void adminRequest(`/api/audit?${query}`, auditEventPageSchema, { signal: controller.signal })
        .then((next) => { setEvents(next); setState("ready"); })
        .catch((error: unknown) => {
          if (controller.signal.aborted) return;
          const status = error instanceof AdminApiError ? error.status : 500;
          setRefusal(auditRefusalSentence(error instanceof AdminApiError ? error.code : undefined, status));
          setState("error");
        });
    }, 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [query, reloads, usable]);

  function choosePreset(next: AuditPreset) {
    setPreset(next);
    setPage(0);
    if (next !== "custom") {
      const chosen = rangeForPreset(next);
      setCustomFrom(chosen.from);
      setCustomTo(chosen.to);
    }
  }

  return (
    <div className="qau-workspace">
      <header className="qau-header">
        <div>
          <h1 className="qd-title-accent">Audit log</h1>
          <p>Who changed what, who approved it, and when. Nothing here can be edited or removed.</p>
        </div>
      </header>

      <section className="qau-filters" aria-label="Audit filters">
        <div className="qau-filters__presets" role="group" aria-label="Date range presets">
          {PRESETS.map((option) => (
            <button key={option} type="button" className="qd-focusable" aria-pressed={preset === option} onClick={() => choosePreset(option)}>
              {PRESET_LABELS[option]}
            </button>
          ))}
          <button type="button" className="qd-focusable" aria-pressed={preset === "custom"} onClick={() => choosePreset("custom")}>Custom</button>
        </div>
        <div className="qau-filters__fields">
          <label>From<input type="date" value={customFrom} max={customTo || undefined} onChange={(event) => { setCustomFrom(event.target.value); setPreset("custom"); setPage(0); }} /></label>
          <label>To<input type="date" value={customTo} min={customFrom || undefined} onChange={(event) => { setCustomTo(event.target.value); setPreset("custom"); setPage(0); }} /></label>
          <label>
            Area
            <select value={category} onChange={(event) => { setCategory(event.target.value as AuditCategory | ""); setPage(0); }}>
              <option value="">All areas</option>
              {CATEGORIES.map((option) => <option key={option} value={option}>{CATEGORY_LABELS[option]}</option>)}
            </select>
          </label>
          <label>
            Who
            <select value={actorId} disabled={actors.length === 0} onChange={(event) => { setActorId(event.target.value); setPage(0); }}>
              <option value="">Anyone</option>
              {actors.map((actor) => <option key={actor.id} value={actor.id}>{actor.displayName}</option>)}
            </select>
          </label>
        </div>
      </section>

      {!usable && (
        <p className="qau-state" role="alert">Choose a start date on or before the end date, and a range of {MAX_RANGE_DAYS} days or fewer.</p>
      )}

      {usable && state === "loading" && <p className="qau-state" role="status" aria-busy="true">Loading the audit log…</p>}

      {usable && state === "error" && (
        <div className="qau-state" role="alert">
          <p>{refusal}</p>
          <button type="button" className="qd-focusable" onClick={reload}>Try again</button>
        </div>
      )}

      {usable && state === "ready" && events && (
        events.items.length === 0 ? (
          <p className="qau-state">
            Nothing was recorded in this window. The trail starts on the day your restaurant moved to roles and
            audit; anything older is not in it.
          </p>
        ) : (
          <>
            <div className="qau-table-wrap">
              <table className="qau-table">
                <caption className="qa-sr-only">Recorded acts from {range.from} to {range.to}</caption>
                <thead>
                  <tr>
                    <th scope="col">When</th>
                    <th scope="col">Act</th>
                    <th scope="col">Who</th>
                    <th scope="col">What</th>
                    <th scope="col">Details</th>
                  </tr>
                </thead>
                <tbody>
                  {events.items.map((event) => <AuditEventRow key={event.id} event={event} />)}
                </tbody>
              </table>
            </div>
            {events.totalPages > 1 && (
              <nav className="qau-pagination" aria-label="Audit log pages">
                <button type="button" className="qd-focusable" disabled={page === 0} onClick={() => setPage((value) => value - 1)}>Previous</button>
                <span>Page {page + 1} of {events.totalPages}</span>
                <button type="button" className="qd-focusable" disabled={page + 1 >= events.totalPages} onClick={() => setPage((value) => value + 1)}>Next</button>
              </nav>
            )}
          </>
        )
      )}

      <aside className="qau-help">
        <ShieldCheck aria-hidden="true" />
        <span>A row names the roles someone held at the time, and the manager who approved an act they could not do alone.</span>
      </aside>
    </div>
  );
}
