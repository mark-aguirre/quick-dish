"use client";

import { useCallback, useEffect, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { AdminApiError, adminRequest, adminVoid } from "../shared/admin-api";
import { useDemoControlProps } from "../shared/demo";
import { kitchenStationListSchema, kitchenStationSchema } from "../kitchen/kitchen-schema";
import type { KitchenStation, StationDestination } from "../kitchen/kitchen-schema";

const NAME_MAX = 40;
const POSITION_MAX = 10_000;

/** Where a station's work is acknowledged, in the order an administrator meets the choices. */
const DESTINATIONS: ReadonlyArray<{ value: StationDestination; label: string }> = [
  { value: "KITCHEN_BOARD", label: "Kitchen board (default)" },
  { value: "SEPARATE_BOARD", label: "Its own board" },
  { value: "NO_TICKET", label: "No ticket (ready immediately)" },
];

/** What an administrator reads when a station cannot be saved. Backend wording is never shown. */
function failureMessage(error: unknown, name: string): string {
  if (error instanceof AdminApiError) {
    if (error.code === "station-name-taken") return `Another station is already called ${name}. Use a different name.`;
    if (error.code === "station-limit-reached") return "You can have up to 12 stations. Delete one you no longer use first.";
    if (error.code === "station-has-open-tickets") return `${name} still has orders on its board. Complete them, then delete the station.`;
    if (error.status === 400) return "Check the station name, where its orders go, and its display order, then try again.";
    if (error.status === 404) return "That station is already deleted. Reload the page.";
  }
  return "We couldn't save that station. Try again.";
}

function nameError(raw: string): string | undefined {
  const name = raw.trim();
  if (!name) return "Enter a station name, for example Bar.";
  if (name.length > NAME_MAX) return `Use at most ${NAME_MAX} characters.`;
  return undefined;
}

function positionError(raw: string): string | undefined {
  if (!/^\d+$/.test(raw.trim())) return "Use a whole number, for example 1.";
  if (Number(raw) > POSITION_MAX) return `Use a number between 0 and ${POSITION_MAX}.`;
  return undefined;
}

/**
 * The restaurant's kitchen stations: where each category's dishes are made, which the kitchen board filters by
 * and the printed ticket is headed with. Only administrators reach this card, because the Settings route is
 * administrator-only and every write here is an ADMIN operation in the proxy's own table.
 *
 * A restaurant with no stations is the default: every line reads as the default kitchen ticket and the kitchen
 * screen looks exactly as it did before anyone opened this card.
 */
export function StationsCard() {
  const demo = useDemoControlProps();
  const [stations, setStations] = useState<readonly KitchenStation[]>([]);
  const [loadState, setLoadState] = useState<"loading" | "ready" | "error">("loading");
  const [newName, setNewName] = useState("");
  const [newPosition, setNewPosition] = useState("");
  const [newDestination, setNewDestination] = useState<StationDestination>("KITCHEN_BOARD");
  const [drafts, setDrafts] = useState<
    Record<string, { name: string; displayPosition: string; destination: StationDestination }>
  >({});
  const [busyId, setBusyId] = useState<string>();
  const [deleting, setDeleting] = useState<KitchenStation>();
  const [notice, setNotice] = useState<{ tone: "status" | "alert"; text: string }>();

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const list = await adminRequest("/api/kitchen/stations", kitchenStationListSchema, { signal });
      if (signal?.aborted) return;
      setStations(list.stations);
      setDrafts(Object.fromEntries(list.stations.map((station) => [
        station.id,
        { name: station.name, displayPosition: String(station.displayPosition), destination: station.destination },
      ])));
      setLoadState("ready");
    } catch {
      if (!signal?.aborted) setLoadState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [load]);

  /** Edits one field of a row, keeping the two the administrator did not touch. */
  function editDraft(
    station: KitchenStation,
    change: Partial<{ name: string; displayPosition: string; destination: StationDestination }>,
  ) {
    setDrafts((all) => ({
      ...all,
      [station.id]: {
        name: all[station.id]?.name ?? station.name,
        displayPosition: all[station.id]?.displayPosition ?? String(station.displayPosition),
        destination: all[station.id]?.destination ?? station.destination,
        ...change,
      },
    }));
  }

  async function add() {
    const position = newPosition.trim() === "" ? String(stations.length + 1) : newPosition;
    const invalid = nameError(newName) ?? positionError(position);
    if (invalid) { setNotice({ tone: "alert", text: invalid }); return; }
    setBusyId("new");
    setNotice(undefined);
    try {
      const saved = await adminRequest("/api/kitchen/stations", kitchenStationSchema, {
        method: "POST",
        body: JSON.stringify({
          name: newName.trim(),
          displayPosition: Number(position),
          destination: newDestination,
        }),
      });
      setStations((all) => [...all, saved].sort((left, right) => left.displayPosition - right.displayPosition));
      setDrafts((all) => ({
        ...all,
        [saved.id]: {
          name: saved.name,
          displayPosition: String(saved.displayPosition),
          destination: saved.destination,
        },
      }));
      setNewName("");
      setNewPosition("");
      setNewDestination("KITCHEN_BOARD");
      setNotice({ tone: "status", text: `${saved.name} is a station now. New orders follow it from now on.` });
    } catch (error) {
      setNotice({ tone: "alert", text: failureMessage(error, newName.trim()) });
    } finally {
      setBusyId(undefined);
    }
  }

  async function save(station: KitchenStation) {
    const draft = drafts[station.id];
    if (!draft) return;
    const invalid = nameError(draft.name) ?? positionError(draft.displayPosition);
    if (invalid) { setNotice({ tone: "alert", text: invalid }); return; }
    setBusyId(station.id);
    setNotice(undefined);
    try {
      const saved = await adminRequest(`/api/kitchen/stations/${station.id}`, kitchenStationSchema, {
        method: "PUT",
        // A whole-document replace, so where this station's orders go travels with every save.
        body: JSON.stringify({
          name: draft.name.trim(),
          displayPosition: Number(draft.displayPosition),
          destination: draft.destination,
        }),
      });
      setStations((all) => all
        .map((item) => (item.id === saved.id ? saved : item))
        .sort((left, right) => left.displayPosition - right.displayPosition));
      setNotice({
        tone: "status",
        text: saved.destination === station.destination
          ? `${saved.name} is saved.`
          : `${saved.name} is saved. Orders placed from now on follow it; orders already on a board stay there.`,
      });
    } catch (error) {
      setNotice({ tone: "alert", text: failureMessage(error, draft.name.trim()) });
    } finally {
      setBusyId(undefined);
    }
  }

  async function remove(station: KitchenStation) {
    setBusyId(station.id);
    try {
      await adminVoid(`/api/kitchen/stations/${station.id}`, { method: "DELETE" });
      setStations((all) => all.filter((item) => item.id !== station.id));
      setDeleting(undefined);
      setNotice({
        tone: "status",
        text: `${station.name} is deleted. Its categories and products go to the kitchen board again.`,
      });
    } catch (error) {
      setNotice({ tone: "alert", text: failureMessage(error, station.name) });
    } finally {
      setBusyId(undefined);
    }
  }

  return (
    <section className="qst-card" aria-labelledby="qst-stations-title" data-testid="stations-card">
      <div className="qst-card__head">
        <h2 id="qst-stations-title">Kitchen stations</h2>
        <p>Stations group dishes on the kitchen screen and head each printed ticket. Assign a category to a station on the Categories page.</p>
        <p>
          Each station also decides where its orders go: the kitchen board with everything else, its own board
          for a bar or counter that works its own tickets, or no ticket at all for a drink that is ready as soon
          as the order is paid. A change applies to orders placed from then on; orders already on a board stay
          there until someone completes them.
        </p>
      </div>

      {loadState === "loading" && <p className="qst-state" role="status">Loading stations…</p>}
      {loadState === "error" && (
        <div className="qst-state" role="alert">
          <p>Stations could not load. Check your connection and try again.</p>
          <button className="qst-button" type="button" onClick={() => { setLoadState("loading"); void load(); }}>Try again</button>
        </div>
      )}

      {notice && <p className={`qst-notice qst-notice--${notice.tone}`} role={notice.tone}>{notice.text}</p>}

      {loadState === "ready" && (
        <>
          {stations.length === 0 ? (
            <p className="qst-state">You have no stations yet. Every dish prints on one kitchen ticket.</p>
          ) : (
            <ul className="qst-stations" aria-label="Kitchen stations">
              {stations.map((station) => (
                <li className="qst-stations__row" key={station.id}>
                  <label>
                    <span className="qa-sr-only">{`Name for ${station.name}`}</span>
                    <input
                      value={drafts[station.id]?.name ?? station.name}
                      maxLength={NAME_MAX}
                      aria-label={`Name for ${station.name}`}
                      onChange={(event) => editDraft(station, { name: event.target.value })}
                    />
                  </label>
                  <label>
                    <span className="qa-sr-only">{`Where orders go for ${station.name}`}</span>
                    <select
                      value={drafts[station.id]?.destination ?? station.destination}
                      aria-label={`Where orders go for ${station.name}`}
                      onChange={(event) => editDraft(station, { destination: event.target.value as StationDestination })}
                    >
                      {DESTINATIONS.map((option) => (
                        <option key={option.value} value={option.value}>{option.label}</option>
                      ))}
                    </select>
                  </label>
                  <label>
                    <span className="qa-sr-only">{`Display order for ${station.name}`}</span>
                    <input
                      type="number"
                      min="0"
                      max={POSITION_MAX}
                      step="1"
                      value={drafts[station.id]?.displayPosition ?? String(station.displayPosition)}
                      aria-label={`Display order for ${station.name}`}
                      onChange={(event) => editDraft(station, { displayPosition: event.target.value })}
                    />
                  </label>
                  <button
                    className="qst-button"
                    type="button"
                    disabled={busyId !== undefined}
                    {...demo}
                    onClick={() => void save(station)}
                  >
                    Save station
                  </button>
                  <button
                    className="qst-button qst-button--danger"
                    type="button"
                    disabled={busyId !== undefined}
                    {...demo}
                    onClick={() => { setNotice(undefined); setDeleting(station); }}
                  >
                    Delete station
                  </button>
                </li>
              ))}
            </ul>
          )}

          <div className="qst-stations__add">
            <label>
              Station name
              <input
                value={newName}
                maxLength={NAME_MAX}
                autoComplete="off"
                onChange={(event) => setNewName(event.target.value)}
              />
            </label>
            <label>
              Where its orders go
              <select
                value={newDestination}
                onChange={(event) => setNewDestination(event.target.value as StationDestination)}
              >
                {DESTINATIONS.map((option) => (
                  <option key={option.value} value={option.value}>{option.label}</option>
                ))}
              </select>
            </label>
            <label>
              Display order
              <input
                type="number"
                min="0"
                max={POSITION_MAX}
                step="1"
                value={newPosition}
                placeholder={String(stations.length + 1)}
                onChange={(event) => setNewPosition(event.target.value)}
              />
            </label>
            <button
              className="qst-button qst-button--primary"
              type="button"
              disabled={busyId !== undefined}
              {...demo}
              onClick={() => void add()}
            >
              Add station
            </button>
          </div>
        </>
      )}

      {deleting && (
        <AccessibleDialog labelledBy="qst-station-delete-title" className="qst-dialog" onClose={() => setDeleting(undefined)}>
          <h2 id="qst-station-delete-title">Delete {deleting.name}?</h2>
          <p>
            Deleting a station moves its categories and products back to the kitchen board. No dish is deleted.
            Finish the orders on its board first: a station with open orders cannot be deleted.
          </p>
          <div className="qst-dialog__actions">
            <button className="qst-button" type="button" data-dialog-initial-focus onClick={() => setDeleting(undefined)}>
              Keep station
            </button>
            <button
              className="qst-button qst-button--danger"
              type="button"
              disabled={busyId === deleting.id}
              {...demo}
              onClick={() => void remove(deleting)}
            >
              Delete station
            </button>
          </div>
        </AccessibleDialog>
      )}
    </section>
  );
}
