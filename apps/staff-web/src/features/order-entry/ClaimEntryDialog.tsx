"use client";

import type { components } from "@quickdish/api-client";
import { X } from "lucide-react";
import { useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";

export type StatutoryClaim = components["schemas"]["StatutoryClaimRequest"];

interface ClaimEntryDialogProps {
  /** The claim already on this order, so it can be read back and corrected before the order is created. */
  value: StatutoryClaim | null;
  onSave: (claim: StatutoryClaim | null) => void;
  onClose: () => void;
}

/** The identification each benefit is granted against, which is also what the receipt prints as the ID type. */
const ID_TYPES: Readonly<Record<StatutoryClaim["type"], string>> = { SENIOR_CITIZEN: "NCSC", PWD: "PWD_ID" };

function complete(claim: StatutoryClaim): boolean {
  return [claim.customerName, claim.idReference].every((value) => value.trim().length > 0 && !/[\u0000-\u001f\u007f]/.test(value));
}

/**
 * The Senior Citizen or PWD claim a cashier enters while holding the card. It is submitted with the order and
 * verified in that same request, because holding the identification is what verification means — the cashier's
 * name is what the audit trail records against the decision.
 *
 * Nothing typed here is written to storage of any kind: the details live in this dialog until the order carries
 * them, and the screen clears them the moment that order is created.
 */
export function ClaimEntryDialog({ value, onSave, onClose }: Readonly<ClaimEntryDialogProps>) {
  const [draft, setDraft] = useState<StatutoryClaim | null>(value);

  function selectType(type: StatutoryClaim["type"]) {
    setDraft((current) => ({
      type,
      // A cashier who was not asked for a preference asks for the cheaper of the two, which is what BEST means.
      preference: current?.preference ?? "BEST",
      customerName: current?.customerName ?? "",
      idType: ID_TYPES[type],
      idReference: current?.idReference ?? "",
    }));
  }

  const idLabel = draft?.type === "SENIOR_CITIZEN" ? "Senior Citizen ID number" : "PWD ID number";

  return (
    <AccessibleDialog className="qoe-claim" labelledBy="claim-entry-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="claim-entry-title">Senior or PWD discount</h2>
          <p className="qo-detail__eyebrow">Check the customer&apos;s ID before adding it.</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        <fieldset className="qoe-group">
          <legend>Discount type</legend>
          <label className="qoe-option">
            <input type="radio" name="claim-type" checked={draft?.type === "SENIOR_CITIZEN"} onChange={() => selectType("SENIOR_CITIZEN")} />
            <span>Senior Citizen</span>
          </label>
          <label className="qoe-option">
            <input type="radio" name="claim-type" checked={draft?.type === "PWD"} onChange={() => selectType("PWD")} />
            <span>PWD</span>
          </label>
        </fieldset>

        {draft ? (
          <>
            <label className="qoe-field">
              <span>Full name on the ID</span>
              <input type="text" maxLength={120} autoComplete="off" value={draft.customerName} onChange={(event) => setDraft({ ...draft, customerName: event.target.value })} />
            </label>
            <label className="qoe-field">
              <span>{idLabel}</span>
              <input type="text" maxLength={100} autoComplete="off" value={draft.idReference} onChange={(event) => setDraft({ ...draft, idReference: event.target.value })} />
              <small>Enter the number only. Never photograph or upload the card.</small>
            </label>
          </>
        ) : null}

        <div className="qoe-options__actions">
          {value ? <button type="button" className="qst-button" onClick={() => onSave(null)}>Remove discount</button> : null}
          <button type="button" className="qst-button" onClick={onClose}>Cancel</button>
          <button type="button" className="qst-button qst-button--primary" disabled={draft === null || !complete(draft)} onClick={() => draft && onSave(draft)}>
            Add discount
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
