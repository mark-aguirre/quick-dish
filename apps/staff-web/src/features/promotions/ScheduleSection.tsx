import { DAYS, defaultRecurringSchedule, type Day, type PromotionDraft, type RecurringScheduleDraft } from "./promotion-form";

type Props = { draft: PromotionDraft; update: (patch: Partial<PromotionDraft>) => void };
const DAY_LABELS: Record<Day, string> = { MONDAY: "Monday", TUESDAY: "Tuesday", WEDNESDAY: "Wednesday", THURSDAY: "Thursday", FRIDAY: "Friday", SATURDAY: "Saturday", SUNDAY: "Sunday" };

export function ScheduleSection({ draft, update }: Props) {
  function setRecurring(enabled: boolean) {
    update({ recurring: enabled, recurringSchedules: enabled && draft.recurringSchedules.length === 0 ? [defaultRecurringSchedule()] : draft.recurringSchedules });
  }

  function updateSchedule(index: number, patch: Partial<RecurringScheduleDraft>) {
    update({ recurringSchedules: draft.recurringSchedules.map((schedule, position) => position === index ? { ...schedule, ...patch } : schedule) });
  }

  function removeSchedule(index: number) {
    update({ recurringSchedules: draft.recurringSchedules.filter((_, position) => position !== index) });
  }

  return <section className="qp-builder__section" aria-labelledby="qp-schedule-heading">
    <header><span aria-hidden="true">4</span><div><h3 id="qp-schedule-heading">Schedule</h3><p>Dates and recurring hours use Philippine time.</p></div></header>
    <div className="qp-form-grid">
      <label>Starts<input type="datetime-local" step="1" value={draft.startsAt} onChange={(event) => update({ startsAt: event.target.value })} /></label>
      <label>Ends<input type="datetime-local" step="1" value={draft.endsAt} onChange={(event) => update({ endsAt: event.target.value })} /></label>
      <label className="qp-check qp-span"><input type="checkbox" aria-label="Use recurring hours" checked={draft.recurring} onChange={(event) => setRecurring(event.target.checked)} /><span><strong>Use recurring hours</strong><small>For happy hour and weekday offers.</small></span></label>
      {draft.recurring ? <div className="qp-recurring qp-span">
        <div className="qp-recurring__windows">
          {draft.recurringSchedules.map((schedule, index) => <fieldset className="qp-recurring-window" key={`${index}-${schedule.dayOfWeek}`}>
            <legend>Recurring window {index + 1}</legend>
            <label>Day<select aria-label={`Schedule ${index + 1} day`} value={schedule.dayOfWeek} onChange={(event) => updateSchedule(index, { dayOfWeek: event.target.value as Day })}>{DAYS.map((day) => <option key={day} value={day}>{DAY_LABELS[day]}</option>)}</select></label>
            <label>Window starts<input aria-label={`Schedule ${index + 1} start`} type="time" step="1" value={schedule.startsAt} onChange={(event) => updateSchedule(index, { startsAt: event.target.value })} /></label>
            <label>Window ends<input aria-label={`Schedule ${index + 1} end`} type="time" step="1" value={schedule.endsAt} onChange={(event) => updateSchedule(index, { endsAt: event.target.value })} /></label>
            {draft.recurringSchedules.length > 1 ? <button type="button" className="qp-button qp-button--quiet" aria-label={`Remove recurring window ${index + 1}`} onClick={() => removeSchedule(index)}>Remove</button> : null}
          </fieldset>)}
        </div>
        <button type="button" className="qp-button qp-button--quiet qp-recurring__add" onClick={() => update({ recurringSchedules: [...draft.recurringSchedules, defaultRecurringSchedule()] })}>Add recurring window</button>
        <p>Each window must end on the same day. Split an overnight offer into two schedules.</p>
      </div> : null}
    </div>
  </section>;
}
