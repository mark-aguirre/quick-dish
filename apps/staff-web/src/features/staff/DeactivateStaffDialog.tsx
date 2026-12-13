"use client";

import { AccessibleDialog } from "../shared/AccessibleDialog";
import type { StaffMember } from "./staff-view";

interface DeactivateStaffDialogProps {
  member: StaffMember;
  busy: boolean;
  onConfirm(): void;
  onClose(): void;
}

/**
 * Confirms removing someone's access. A pending invitation is withdrawn by the same action, so the dialog says
 * which of the two is about to happen.
 */
export function DeactivateStaffDialog({ member, busy, onConfirm, onClose }: DeactivateStaffDialogProps) {
  const pending = member.status === "INVITED";
  return (
    <AccessibleDialog labelledBy="qsm-deactivate-title" onClose={onClose}>
      <h2 id="qsm-deactivate-title">
        {pending ? `Withdraw ${member.displayName}'s invite?` : `Deactivate ${member.displayName}?`}
      </h2>
      <p>
        {pending
          ? "Their invite link stops working. You can invite them again later."
          : "They'll be signed out right away and their links stop working. You can reactivate them later."}
      </p>
      <div className="qsm-dialog__actions">
        <button className="qsm-button" type="button" onClick={onClose} disabled={busy}>Keep access</button>
        <button className="qsm-button" type="button" onClick={onConfirm} disabled={busy}>
          {busy ? "Saving…" : pending ? "Withdraw invite" : "Deactivate"}
        </button>
      </div>
    </AccessibleDialog>
  );
}
