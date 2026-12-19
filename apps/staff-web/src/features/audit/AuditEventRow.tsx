import { STAFF_ROLE_LABELS } from "../../lib/staff-access";
import { AuditDetailList } from "./AuditDetailList";
import { CATEGORY_LABELS, eventLabel, formatOccurredAt, subjectSentence } from "./audit-view";
import type { AuditEvent } from "./audit-view";

/**
 * One recorded act. The actor's roles are the ones they held at that moment, which is what an auditor needs and
 * what today's role list cannot answer, so they are shown beside the name rather than looked up again.
 */
export function AuditEventRow({ event }: Readonly<{ event: AuditEvent }>) {
  const roles = event.actor?.roles.map((role) => STAFF_ROLE_LABELS[role]).join(", ");
  return (
    <tr>
      <td className="qau-table__when">
        <time dateTime={event.occurredAt}>{formatOccurredAt(event.occurredAt)}</time>
      </td>
      <th scope="row">
        <span className="qau-table__event">{eventLabel(event.event)}</span>
        <span className={`qau-chip qau-chip--${event.category.toLowerCase()}`}>{CATEGORY_LABELS[event.category]}</span>
      </th>
      <td>
        {event.actor ? (
          <>
            <span className="qau-table__actor">{event.actor.displayName}</span>
            {roles ? <small>{roles}</small> : null}
          </>
        ) : (
          <span className="qau-table__actor">QuickDish</span>
        )}
        {event.overrideApprovedBy ? <small>Approved by {event.overrideApprovedBy.managerDisplayName}</small> : null}
      </td>
      <td>{subjectSentence(event)}</td>
      <td><AuditDetailList details={event.details} /></td>
    </tr>
  );
}
