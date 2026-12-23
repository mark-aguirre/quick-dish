"use client";

import { StaffStatusBadge } from "../../components/StaffStatusBadge";
import { useDemoControlProps } from "../shared/demo";
import { accessBlockedReason, actionsFor, inviteDetail, roleLabels } from "./staff-view";
import type { StaffAction, StaffMember } from "./staff-view";

interface StaffListProps {
  members: readonly StaffMember[];
  /** The signed-in administrator, so their own row can explain why its access actions are unavailable. */
  signedInId: string;
  busyMemberId?: string;
  onAction(action: StaffAction, member: StaffMember): void;
}

const ACTION_LABELS: Readonly<Record<StaffAction, string>> = {
  resend: "Resend invite",
  roles: "Change roles",
  reset: "Send password reset",
  deactivate: "Deactivate",
  reactivate: "Reactivate",
};

/** Which actions the two self-lockout rules take away from a row. */
const ACCESS_ACTIONS: ReadonlySet<StaffAction> = new Set<StaffAction>(["roles", "deactivate"]);

/**
 * One card per member on a phone, one table row from the tablet breakpoint up. The same markup serves both: the
 * stylesheet turns the list into a table, so there is one DOM and one source of truth for a row's actions.
 */
export function StaffList({ members, signedInId, busyMemberId, onAction }: StaffListProps) {
  const demo = useDemoControlProps();
  return (
    <ul className="qsm-list">
      <li className="qsm-list__head" aria-hidden="true">
        <span>Name</span>
        <span>Roles</span>
        <span>Status</span>
        <span>Actions</span>
      </li>
      {members.map((member) => {
        const blocked = accessBlockedReason(member, members, signedInId);
        const detail = inviteDetail(member);
        const busy = busyMemberId === member.id;
        return (
          <li key={member.id} className="qsm-row">
            <div className="qsm-row__person">
              <p className="qsm-row__name">{member.displayName}</p>
              <p className="qsm-row__email">{member.email}</p>
              {detail && <p className="qsm-row__detail">{detail}</p>}
            </div>
            <div className="qsm-row__roles">
              {roleLabels(member.roles).map((label) => (
                <span key={label} className="qsm-chip">{label}</span>
              ))}
            </div>
            <div className="qsm-row__status">
              <StaffStatusBadge status={member.status} />
            </div>
            <div className="qsm-row__actions">
              {actionsFor(member.status).map((action) => {
                const unavailable = blocked !== undefined && ACCESS_ACTIONS.has(action);
                return (
                  <button
                    key={action}
                    className="qsm-button"
                    type="button"
                    disabled={busy || unavailable}
                    title={unavailable ? blocked : undefined}
                    {...demo}
                    aria-describedby={unavailable ? `qsm-blocked-${member.id}` : undefined}
                    onClick={() => onAction(action, member)}
                  >
                    {ACTION_LABELS[action]}
                  </button>
                );
              })}
              {blocked && <p className="qsm-row__blocked" id={`qsm-blocked-${member.id}`}>{blocked}</p>}
            </div>
          </li>
        );
      })}
    </ul>
  );
}
