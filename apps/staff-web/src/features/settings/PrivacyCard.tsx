"use client";

import { formatManilaDate } from "../shared/format";
import {
  MAX_DPO_EMAIL_LENGTH,
  MAX_DPO_NAME_LENGTH,
  MAX_DPO_PHONE_LENGTH,
  MAX_NPC_NUMBER_LENGTH,
  MAX_RETENTION_DAYS,
  MIN_CLAIM_EVIDENCE_RETENTION_DAYS,
  MIN_RETENTION_DAYS,
  privacyError,
} from "./settings-view";
import type { PrivacyDraft, PrivacySettings } from "./settings-view";

interface PrivacyCardProps {
  privacy: PrivacyDraft;
  /** The program as the server last returned it: the notice state and the two counters. */
  state: PrivacySettings | undefined;
  busy: boolean;
  /** True while the notice is being published, which is its own operation rather than part of a save. */
  publishing: boolean;
  onChange(privacy: PrivacyDraft): void;
  onPublish(): void;
}

/** How many years a period of days comes to, as the notice states it to a diner. */
function years(days: string): string {
  const value = Number(days.trim());
  if (!Number.isFinite(value) || value <= 0) return "";
  const whole = Math.round(value / 365);
  return whole === 1 ? "about 1 year" : `about ${whole} years`;
}

/**
 * The restaurant's Data Privacy Act program: who its Data Protection Officer is, how long it keeps the one
 * piece of sensitive data it holds, and whether it has published its privacy notice. The periods are bounded
 * by the database as well as by this form, because a statutory minimum should not be enforceable and editable
 * by the same person.
 */
export function PrivacyCard({ privacy, state, busy, publishing, onChange, onPublish }: Readonly<PrivacyCardProps>) {
  const error = privacyError(privacy);
  const published = state?.noticeVersion !== null && state?.noticeVersion !== undefined;

  function update(change: Partial<PrivacyDraft>) {
    onChange({ ...privacy, ...change });
  }

  return (
    <section className="qst-card" aria-labelledby="qst-privacy-title" data-testid="privacy-settings-card">
      <div className="qst-card__head">
        <h2 id="qst-privacy-title">Privacy and data retention</h2>
        <p>
          Your restaurant is the personal information controller of the Senior Citizen and PWD evidence it collects.
          QuickDish processes it on your behalf.
        </p>
      </div>

      {!published && (
        <p className="qst-notice qst-notice--alert" role="status" data-testid="privacy-notice-unpublished">
          You have not published a privacy notice. Diners are still shown the standard QuickDish text and can still
          claim their discount, but publishing it with your own DPO contact is your obligation under the Act.
        </p>
      )}

      <div className="qst-group">
        <h3>Privacy notice</h3>
        <p className="qst-hint">
          {published
            ? `Version ${state?.noticeVersion} published${state?.noticePublishedAt ? ` on ${formatManilaDate(state.noticePublishedAt)}` : ""}.`
            : "No version published yet."}
          {" "}Diners read it at checkout and on the claim form.
        </p>
        <button
          type="button"
          className="qst-button qst-button--primary"
          disabled={busy || publishing}
          data-testid="privacy-publish"
          onClick={onPublish}
        >
          {publishing ? "Publishing…" : published ? "Publish the current version" : "Publish the notice"}
        </button>
        <p className="qst-hint">Publishing needs a Data Protection Officer name and email: a notice that names nobody to contact answers no one.</p>
      </div>

      <div className="qst-group">
        <h3>How long records are kept</h3>

        <div className="qst-field">
          <label htmlFor="qst-claim-evidence-days">Senior and PWD evidence (days)</label>
          <input
            id="qst-claim-evidence-days"
            inputMode="numeric"
            value={privacy.claimEvidenceRetentionDays}
            maxLength={5}
            disabled={busy}
            aria-describedby="qst-claim-evidence-hint"
            data-testid="privacy-claim-evidence-days"
            onChange={(event) => update({ claimEvidenceRetentionDays: event.target.value })}
          />
          <p className="qst-hint" id="qst-claim-evidence-hint">
            {MIN_CLAIM_EVIDENCE_RETENTION_DAYS} to {MAX_RETENTION_DAYS} days ({years(privacy.claimEvidenceRetentionDays)}), counted from the end of the
            year the claim was made in. The name and ID number are then deleted; the benefit, the masked ID and every
            centavo stay for ever, because they are what shows the BIR the discount was lawful. Lowering this can make
            records deletable on the next sweep, and nothing brings them back.
          </p>
        </div>

        <div className="qst-field">
          <label htmlFor="qst-staff-change-days">Staff access history (days)</label>
          <input
            id="qst-staff-change-days"
            inputMode="numeric"
            value={privacy.staffChangeRetentionDays}
            maxLength={5}
            disabled={busy}
            aria-describedby="qst-staff-change-hint"
            data-testid="privacy-staff-change-days"
            onChange={(event) => update({ staffChangeRetentionDays: event.target.value })}
          />
          <p className="qst-hint" id="qst-staff-change-hint">
            {MIN_RETENTION_DAYS} to {MAX_RETENTION_DAYS} days. The record of who changed whose access, which a DOLE
            inspection asks for.
          </p>
        </div>

        <div className="qst-field">
          <label htmlFor="qst-dsr-record-days">Request contacts (days)</label>
          <input
            id="qst-dsr-record-days"
            inputMode="numeric"
            value={privacy.dsrRecordRetentionDays}
            maxLength={5}
            disabled={busy}
            aria-describedby="qst-dsr-record-hint"
            data-testid="privacy-dsr-record-days"
            onChange={(event) => update({ dsrRecordRetentionDays: event.target.value })}
          />
          <p className="qst-hint" id="qst-dsr-record-hint">
            {MIN_RETENTION_DAYS} to {MAX_RETENTION_DAYS} days after a request is closed. Only the requester&apos;s contact
            goes; the dates, what they asked and what you did stay, because they are what proves you answered.
          </p>
        </div>

        <p className="qst-hint" data-testid="privacy-audit-retention">
          Audit trail: {state?.auditTrailRetention ?? "kept for ten years"}. Nothing deletes an audit row: it is the first
          thing an examination reads.
        </p>
      </div>

      <div className="qst-group">
        <h3>Data Protection Officer</h3>
        <div className="qst-field">
          <label htmlFor="qst-dpo-name">Name</label>
          <input
            id="qst-dpo-name"
            value={privacy.dpoName}
            maxLength={MAX_DPO_NAME_LENGTH}
            disabled={busy}
            data-testid="privacy-dpo-name"
            onChange={(event) => update({ dpoName: event.target.value })}
          />
        </div>
        <div className="qst-field">
          <label htmlFor="qst-dpo-email">Email</label>
          <input
            id="qst-dpo-email"
            type="email"
            value={privacy.dpoEmail}
            maxLength={MAX_DPO_EMAIL_LENGTH}
            autoComplete="off"
            disabled={busy}
            data-testid="privacy-dpo-email"
            onChange={(event) => update({ dpoEmail: event.target.value })}
          />
        </div>
        <div className="qst-field">
          <label htmlFor="qst-dpo-phone">Phone</label>
          <input
            id="qst-dpo-phone"
            value={privacy.dpoPhone}
            maxLength={MAX_DPO_PHONE_LENGTH}
            disabled={busy}
            data-testid="privacy-dpo-phone"
            onChange={(event) => update({ dpoPhone: event.target.value })}
          />
        </div>
        <div className="qst-field">
          <label htmlFor="qst-npc-number">NPC registration number</label>
          <input
            id="qst-npc-number"
            value={privacy.npcRegistrationNumber}
            maxLength={MAX_NPC_NUMBER_LENGTH}
            disabled={busy}
            aria-describedby="qst-npc-hint"
            data-testid="privacy-npc-number"
            onChange={(event) => update({ npcRegistrationNumber: event.target.value })}
          />
          <p className="qst-hint" id="qst-npc-hint">Optional. Enter it if your restaurant has to register with the National Privacy Commission.</p>
        </div>
      </div>

      {state && (
        <p className="qst-hint" data-testid="privacy-counters">
          {state.claimsWithoutConsentCount === 0
            ? "Every claim on file carries the diner's acknowledgement of your notice."
            : `${state.claimsWithoutConsentCount} ${state.claimsWithoutConsentCount === 1 ? "claim was" : "claims were"} taken before you began recording consent. Nothing is backfilled: nobody was asked.`}
          {" "}
          {state.claimsWithPurgedEvidenceCount === 1
            ? "1 claim has had its evidence deleted under this policy."
            : `${state.claimsWithPurgedEvidenceCount} claims have had their evidence deleted under this policy.`}
        </p>
      )}

      {error ? <p className="qst-error" role="alert" data-testid="privacy-error">{error}</p> : null}
    </section>
  );
}
