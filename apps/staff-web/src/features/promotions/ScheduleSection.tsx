import { DAYS, type Day, type PromotionDraft } from "./promotion-form";

type Props = { draft: PromotionDraft; update: (patch: Partial<PromotionDraft>) => void };
const DAY_LABELS: Record<Day, string> = { MONDAY: "Monday", TUESDAY: "Tuesday", WEDNESDAY: "Wednesday", THURSDAY: "Thursday", FRIDAY: "Friday", SATURDAY: "Saturday", SUNDAY: "Sunday" };

export function ScheduleSection({ draft, update }: Props) {
  function toggleDay(day: Day, checked: boolean) {
    update({ days: checked ? [...draft.days, day] : draft.days.filter((candidate) => candidate !== day) });
  }
  return <section className="qp-builder__section" aria-labelledby="qp-schedule-heading">
    <header><span aria-hidden="true">4</span><div><h3 id="qp-schedule-heading">Schedule</h3><p>Dates and recurring hours use Philippine time.</p></div></header>
    <div className="qp-form-grid">
      <label>Starts<input type="datetime-local" value={draft.startsAt} onChange={(event) => update({ startsAt: event.target.value })} /></label>
      <label>Ends<input type="datetime-local" value={draft.endsAt} onChange={(event) => update({ endsAt: event.target.value })} /></label>
      <label className="qp-check qp-span"><input type="checkbox" aria-label="Use recurring hours" checked={draft.recurring} onChange={(event) => update({ recurring: event.target.checked })} /><span><strong>Use recurring hours</strong><small>For happy hour and weekday offers.</small></span></label>
      {draft.recurring ? <div className="qp-recurring qp-span">
        <fieldset><legend>Days</legend>{DAYS.map((day) => <label key={day}><input type="checkbox" checked={draft.days.includes(day)} onChange={(event) => toggleDay(day, event.target.checked)} />{DAY_LABELS[day]}</label>)}</fieldset>
        <div className="qp-time-row"><label>Recurring start<input type="time" value={draft.recurringStart} onChange={(event) => update({ recurringStart: event.target.value })} /></label><label>Recurring end<input type="time" value={draft.recurringEnd} onChange={(event) => update({ recurringEnd: event.target.value })} /></label></div>
        <p>Recurring hours must end on the same day. Split an overnight offer into two schedules.</p>
      </div> : null}
    </div>
  </section>;
}
