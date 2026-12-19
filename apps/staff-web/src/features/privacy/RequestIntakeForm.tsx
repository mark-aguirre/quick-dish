"use client";

import { useState } from "react";
import {
  CHANNEL_LABELS,
  MAX_CONTACT_LENGTH,
  MAX_NOTE_LENGTH,
  MAX_REQUESTER_NAME_LENGTH,
  REQUEST_KIND_LABELS,
  SERVICE_LEVEL_DAYS,
  SUBJECT_KIND_LABELS,
  contactError,
  noteError,
  requesterNameError,
} from "./privacy-view";
import type { DataSubjectKind, DataSubjectRequestChannel, DataSubjectRequestKind } from "./privacy-view";

export interface IntakeValues {
  subjectKind: DataSubjectKind;
  requestKind: DataSubjectRequestKind;
  channel: DataSubjectRequestChannel;
  requesterName: string;
  requesterContact: string;
  subjectUserId: string | null;
  note: string | null;
}

interface RequestIntakeFormProps {
  /** The restaurant's own team, for a request a member makes about themselves. */
  team: readonly { id: string; displayName: string }[];
  busy: boolean;
  onCancel(): void;
  onSubmit(values: IntakeValues): void;
}

const SUBJECT_KINDS: readonly DataSubjectKind[] = ["DINER", "STAFF"];
const REQUEST_KINDS: readonly DataSubjectRequestKind[] = ["ACCESS", "CORRECTION", "DELETION"];
const CHANNELS: readonly DataSubjectRequestChannel[] = ["IN_PERSON", "EMAIL", "PHONE", "LETTER"];

/**
 * Records a request a person made to this restaurant. Staff enter it on their behalf: a diner has no account
 * here by design, so identity is checked the way the ID was checked in the first place, by a person at the
 * counter, and that check is the next step rather than part of this form.
 */
export function RequestIntakeForm({ team, busy, onCancel, onSubmit }: Readonly<RequestIntakeFormProps>) {
  const [subjectKind, setSubjectKind] = useState<DataSubjectKind>("DINER");
  const [requestKind, setRequestKind] = useState<DataSubjectRequestKind>("ACCESS");
  const [channel, setChannel] = useState<DataSubjectRequestChannel>("IN_PERSON");
  const [requesterName, setRequesterName] = useState("");
  const [requesterContact, setRequesterContact] = useState("");
  const [subjectUserId, setSubjectUserId] = useState("");
  const [note, setNote] = useState("");
  const [error, setError] = useState<string>();

  function submit() {
    const invalid = requesterNameError(requesterName)
      ?? contactError(requesterContact)
      ?? noteError(note)
      ?? (subjectKind === "STAFF" && subjectUserId === "" ? "Choose the team member the request is about." : undefined);
    if (invalid) { setError(invalid); return; }
    setError(undefined);
    onSubmit({
      subjectKind,
      requestKind,
      channel,
      requesterName: requesterName.trim(),
      requesterContact: requesterContact.trim(),
      subjectUserId: subjectKind === "STAFF" ? subjectUserId : null,
      note: note.trim() === "" ? null : note.trim(),
    });
  }

  return (
    <section className="qpv-card" aria-labelledby="qpv-intake-title">
      <div className="qpv-card__head">
        <h2 id="qpv-intake-title">Record a request</h2>
        <p>
          QuickDish answers within {SERVICE_LEVEL_DAYS} days. That is this restaurant&apos;s own service level, not a
          statutory deadline. A request covers this restaurant only; a diner who ate elsewhere has to ask there too.
        </p>
      </div>

      <div className="qpv-grid">
        <label className="qpv-field">
          Who it is about
          <select value={subjectKind} disabled={busy} onChange={(event) => setSubjectKind(event.target.value as DataSubjectKind)}>
            {SUBJECT_KINDS.map((kind) => <option key={kind} value={kind}>{SUBJECT_KIND_LABELS[kind]}</option>)}
          </select>
        </label>
        <label className="qpv-field">
          What they asked for
          <select value={requestKind} disabled={busy} onChange={(event) => setRequestKind(event.target.value as DataSubjectRequestKind)}>
            {REQUEST_KINDS.map((kind) => <option key={kind} value={kind}>{REQUEST_KIND_LABELS[kind]}</option>)}
          </select>
        </label>
        <label className="qpv-field">
          How it arrived
          <select value={channel} disabled={busy} onChange={(event) => setChannel(event.target.value as DataSubjectRequestChannel)}>
            {CHANNELS.map((option) => <option key={option} value={option}>{CHANNEL_LABELS[option]}</option>)}
          </select>
        </label>
        {subjectKind === "STAFF" && (
          <label className="qpv-field">
            Which team member
            <select value={subjectUserId} disabled={busy || team.length === 0} onChange={(event) => setSubjectUserId(event.target.value)}>
              <option value="">Choose a team member</option>
              {team.map((member) => <option key={member.id} value={member.id}>{member.displayName}</option>)}
            </select>
          </label>
        )}
        <label className="qpv-field">
          Name they gave
          <input value={requesterName} maxLength={MAX_REQUESTER_NAME_LENGTH} disabled={busy} onChange={(event) => setRequesterName(event.target.value)} />
        </label>
        <label className="qpv-field">
          Where to send the answer
          <input value={requesterContact} maxLength={MAX_CONTACT_LENGTH} disabled={busy} onChange={(event) => setRequesterContact(event.target.value)} />
          <small>An email address or a phone number. It is stored encrypted and read back only as a mask.</small>
        </label>
      </div>

      <label className="qpv-field">
        What they asked, in your words
        <textarea rows={3} value={note} maxLength={MAX_NOTE_LENGTH} disabled={busy} onChange={(event) => setNote(event.target.value)} />
      </label>

      {error && <p className="qpv-error" role="alert">{error}</p>}

      <div className="qpv-actions">
        <button type="button" className="qpv-button" disabled={busy} onClick={onCancel}>Cancel</button>
        <button type="button" className="qpv-button qpv-button--primary" disabled={busy} onClick={submit}>Record the request</button>
      </div>
    </section>
  );
}
