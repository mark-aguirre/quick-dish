"use client";

import { useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { ROLE_OPTIONS } from "./staff-view";
import type { StaffMember } from "./staff-view";
import type { StaffRole } from "../../lib/staff-access";

interface RoleEditorDialogProps {
  member: StaffMember;
  /** Why the change cannot be made, when a rule already rules it out. */
  blockedReason?: string;
  busy: boolean;
  onSave(roles: StaffRole[]): void;
  onClose(): void;
}

/** Replaces one member's roles. The whole set is sent, so what the dialog shows is what the member will hold. */
export function RoleEditorDialog({ member, blockedReason, busy, onSave, onClose }: RoleEditorDialogProps) {
  const [roles, setRoles] = useState<StaffRole[]>([...member.roles]);
  const [error, setError] = useState<string>();

  function toggle(role: StaffRole) {
    setRoles((current) => (current.includes(role) ? current.filter((held) => held !== role) : [...current, role]));
    setError(undefined);
  }

  function submit() {
    if (roles.length === 0) {
      setError("Choose what they can open.");
      return;
    }
    onSave(roles);
  }

  return (
    <AccessibleDialog labelledBy="qsm-roles-title" onClose={onClose}>
      <h2 id="qsm-roles-title">Change roles</h2>
      <p>What {member.displayName} can open in the console.</p>
      <fieldset className="qsm-roles">
        <legend className="qsm-visually-hidden">Roles</legend>
        {ROLE_OPTIONS.map((option) => (
          <label key={option.role} className="qsm-roles__option">
            <input
              type="checkbox"
              checked={roles.includes(option.role)}
              disabled={blockedReason !== undefined}
              onChange={() => toggle(option.role)}
            />
            <span>{option.label} — {option.hint}</span>
          </label>
        ))}
      </fieldset>
      {blockedReason && <p className="qsm-hint">{blockedReason}.</p>}
      {error && <p className="qsm-error" role="alert">{error}</p>}
      <div className="qsm-dialog__actions">
        <button className="qsm-button" type="button" onClick={onClose} disabled={busy}>Cancel</button>
        <button
          className="qsm-button qsm-button--primary"
          type="button"
          onClick={submit}
          disabled={busy || blockedReason !== undefined}
        >
          {busy ? "Saving…" : "Save roles"}
        </button>
      </div>
    </AccessibleDialog>
  );
}
