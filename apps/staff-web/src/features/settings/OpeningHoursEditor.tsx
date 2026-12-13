"use client";

import { END_OF_DAY, MAX_WINDOWS_A_DAY, dayLabel, hoursError } from "./settings-view";
import type { DayDraft, WindowDraft } from "./settings-view";

interface OpeningHoursEditorProps {
  hours: readonly DayDraft[];
  openNow: boolean;
  busy: boolean;
  onChange(hours: DayDraft[]): void;
}

/**
 * Seven day rows with up to two windows each, in Philippine clock time. A time input cannot express
 * midnight at the end of the day, so that one closing time has its own checkbox; everything else is picked.
 * Hours are what diners read: they never stop ordering, which is the pause switch's job alone.
 */
export function OpeningHoursEditor({ hours, openNow, busy, onChange }: OpeningHoursEditorProps) {
  const error = hoursError(hours);

  function replaceDay(dayOfWeek: number, windows: WindowDraft[]) {
    onChange(hours.map((day) => (day.dayOfWeek === dayOfWeek ? { dayOfWeek, windows } : day)));
  }

  function updateWindow(day: DayDraft, index: number, change: Partial<WindowDraft>) {
    replaceDay(day.dayOfWeek, day.windows.map((window, position) => (position === index ? { ...window, ...change } : window)));
  }

  return (
    <section className="qst-card" aria-labelledby="qst-hours-title">
      <div className="qst-card__head">
        <h2 id="qst-hours-title">Opening hours</h2>
        <p>Times are in Philippine time. For service past midnight, add a window that ends at midnight and another that starts at 00:00 the next day.</p>
      </div>
      <p className="qst-hint">{openNow ? "Your hours say you are open right now." : "Your hours say you are closed right now."}</p>
      <ul className="qst-days">
        {hours.map((day) => (
          <li className="qst-day" key={day.dayOfWeek}>
            <p className="qst-day__name">{dayLabel(day.dayOfWeek)}</p>
            <div className="qst-day__windows">
              {day.windows.length === 0 && <p className="qst-day__closed">Closed</p>}
              {day.windows.map((window, index) => {
                const midnight = window.closesAt === END_OF_DAY;
                const which = `${dayLabel(day.dayOfWeek)} window ${index + 1}`;
                return (
                  <div className="qst-window" key={index}>
                    <label>
                      <span className="qa-sr-only">{`${which} opens at`}</span>
                      <input type="time" value={window.opensAt} disabled={busy} onChange={(event) => updateWindow(day, index, { opensAt: event.target.value })} />
                    </label>
                    <span aria-hidden="true">to</span>
                    <label>
                      <span className="qa-sr-only">{`${which} closes at`}</span>
                      <input type="time" value={midnight ? "" : window.closesAt} disabled={busy || midnight} onChange={(event) => updateWindow(day, index, { closesAt: event.target.value })} />
                    </label>
                    <label className="qst-check">
                      <input type="checkbox" checked={midnight} disabled={busy} onChange={(event) => updateWindow(day, index, { closesAt: event.target.checked ? END_OF_DAY : "" })} />
                      <span>Midnight<span className="qa-sr-only">{` closing for ${which}`}</span></span>
                    </label>
                    <button className="qst-button qst-button--quiet" type="button" disabled={busy} onClick={() => replaceDay(day.dayOfWeek, day.windows.filter((_, position) => position !== index))}>
                      Remove<span className="qa-sr-only">{` ${which}`}</span>
                    </button>
                  </div>
                );
              })}
              {day.windows.length < MAX_WINDOWS_A_DAY && (
                <button className="qst-button" type="button" disabled={busy} onClick={() => replaceDay(day.dayOfWeek, [...day.windows, { opensAt: "", closesAt: "" }])}>
                  Add window<span className="qa-sr-only">{` on ${dayLabel(day.dayOfWeek)}`}</span>
                </button>
              )}
            </div>
          </li>
        ))}
      </ul>
      {error && <p className="qst-error" role="alert">{error}</p>}
      <p className="qst-hint">Diners see these hours. Ordering stops only when you pause it.</p>
    </section>
  );
}
