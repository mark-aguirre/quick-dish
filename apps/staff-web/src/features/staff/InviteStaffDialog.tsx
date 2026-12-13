"use client";

import { useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { ROLE_OPTIONS, inviteError } from "./staff-view";
import type { StaffRole } from "../../lib/staff-access";

interface InviteStaffDialogProps {
  busy: boolean;
  onInvite(input: { email: string; displayName: string; roles: StaffRole[] }): void;
  onClose(): void;
}

/**
 * Invites a person by email and role. It never asks for a password: the person sets their own from the link,
 * so no administrator ever knows a colleague's credential.
 */
export function InviteStaffDialog({ busy, onInvite, onClose }: InviteStaffDialogProps) {
  const [email, setEmail] = useState("");
  const [displayName, setDisplayName] = useState("");
  const [roles, setRoles] = useState<StaffRole[]>(["KITCHEN"]);
  const [error, setError] = useState<string>();

  function toggle(role: StaffRole) {
    setRoles((current) => (current.includes(role) ? current.filter((held) => held !== role) : [...current, role]));
    setError(undefined);
  }

  function submit() {
    const invalid = inviteError(email, displayName, roles);
    if (invalid) {
      setError(invalid);
      return;
    }
    onInvite({ email: email.trim(), displayName: displayName.trim(), roles });
  }

  return (
    <AccessibleDialog labelledBy="qsm-invite-title" onClose={onClose}>
      <h2 id="qsm-invite-title">Invite staff</h2>
      <p>They&apos;ll get an email with a link to set their own password.</p>
      <div className="qsm-field">
        <label htmlFor="qsm-invite-email">Email</label>
        <input
          id="qsm-invite-email"
          data-dialog-initial-focus
          type="email"
          autoComplete="off"
          autoCapitalize="none"
          spellCheck={false}
          maxLength={254}
          value={email}
          onChange={(event) => { setEmail(event.target.value); setError(undefined); }}
        />
      </div>
      <div className="qsm-field">
        <label htmlFor="qsm-invite-name">Name</label>
        <input
          id="qsm-invite-name"
          autoComplete="off"
          maxLength={120}
          value={displayName}
          onChange={(event) => { setDisplayName(event.target.value); setError(undefined); }}
        />
      </div>
      <fieldset className="qsm-roles">
        <legend>What can they open?</legend>
        {ROLE_OPTIONS.map((option) => (
          <label key={option.role} className="qsm-roles__option">
            <input type="checkbox" checked={roles.includes(option.role)} onChange={() => toggle(option.role)} />
            <span>{option.label} — {option.hint}</span>
          </label>
        ))}
      </fieldset>
      {error && <p className="qsm-error" role="alert">{error}</p>}
      <div className="qsm-dialog__actions">
        <button className="qsm-button" type="button" onClick={onClose} disabled={busy}>Cancel</button>
        <button className="qsm-button qsm-button--primary" type="button" onClick={submit} disabled={busy}>
          {busy ? "Sending…" : "Send invite"}
        </button>
      </div>
    </AccessibleDialog>
  );
}
