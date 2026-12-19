"use client";

import Link from "next/link";
import { useId, useState } from "react";
import { Button } from "@quickdish/ui";
import { IdentificationIcon, InformationIcon } from "../../components/icons";
import { Sheet } from "../../components/Sheet";
import { consentLabel, consentSummary, privacyNoticePath } from "../../lib/privacy-notice";
import type { PublicPrivacyNotice } from "../menu/menu-model";
import type { StatutoryComparison } from "../promotions/promotion-schema";
import { DEFAULT_DISCOUNT_PREFERENCE, type DiscountPreference, type StatutoryClaimInput } from "./checkout-request";
import { DiscountChoice } from "./DiscountChoice";

interface StatutoryClaimFormProps {
  chairLabel: string;
  /** The table this claim is made at, so the notice opens on this scene's own page. */
  scene: string;
  /** The notice the diner is shown here, and whose version the consent record names. */
  privacy: PublicPrivacyNotice;
  value: StatutoryClaimInput | null;
  /**
   * What each of the two lawful options would cost this cart, once the server has priced the claim type
   * the diner chose. Null until then, and on a cart the comparison does not apply to.
   */
  comparison?: StatutoryComparison | null;
  /** Whether today's deals priced this cart at all; with no deal there is no second option to choose. */
  merchantDealApplies?: boolean;
  onChange: (claim: StatutoryClaimInput | null) => void;
}

const defaultIdType = (type: StatutoryClaimInput["type"]) => type === "SENIOR_CITIZEN" ? "NCSC" : "PWD_ID";

function isComplete(claim: StatutoryClaimInput | null): claim is StatutoryClaimInput {
  // The acknowledgement is part of a complete claim, not a step after it: evidence this form collected without
  // it is evidence nobody agreed to give.
  return claim !== null && claim.consent?.acknowledged === true && [claim.customerName, claim.idReference]
    .every((value) => value.trim().length > 0 && !/[\u0000-\u001f\u007f]/.test(value));
}

/** Collects one chair-scoped Senior Citizen or PWD claim without retaining unfinished evidence. */
export function StatutoryClaimForm({ chairLabel, scene, privacy, value, comparison = null, merchantDealApplies = false, onChange }: Readonly<StatutoryClaimFormProps>) {
  const [open, setOpen] = useState(false);
  const [draft, setDraft] = useState<StatutoryClaimInput | null>(null);
  const titleId = useId();
  const dialogId = useId();
  const consentId = useId();
  const selectedType = draft?.type;
  const idLabel = selectedType === "SENIOR_CITIZEN" ? "Senior Citizen ID number" : "PWD ID number";

  function openSheet() {
    setDraft(value);
    setOpen(true);
  }

  function closeSheet() {
    setDraft(null);
    setOpen(false);
  }

  function select(type: StatutoryClaimInput["type"]) {
    setDraft((current) => ({
      type,
      // A diner who has not chosen asks for the better of the two, which is what BEST means.
      preference: current?.preference ?? DEFAULT_DISCOUNT_PREFERENCE,
      // The version travels with the draft from the moment the form opens, so the record names the notice this
      // page actually displayed rather than whatever the server renders by the time the claim arrives.
      consent: current?.consent ?? { noticeVersion: privacy.noticeVersion, acknowledged: false },
      customerName: current?.customerName ?? "",
      idType: defaultIdType(type),
      idReference: current?.idReference ?? "",
    }));
  }

  function update(patch: Partial<Pick<StatutoryClaimInput, "customerName" | "idReference">>) {
    setDraft((current) => current ? { ...current, ...patch } : current);
  }

  function acknowledge(acknowledged: boolean) {
    setDraft((current) => current ? { ...current, consent: { noticeVersion: privacy.noticeVersion, acknowledged } } : current);
  }

  function choose(preference: DiscountPreference) {
    setDraft((current) => current ? { ...current, preference } : current);
  }

  function save() {
    if (!isComplete(draft)) return;
    onChange(draft);
    closeSheet();
  }

  function remove() {
    onChange(null);
    closeSheet();
  }

  const typeName = value?.type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD";

  return (
    <section className="cm-disclosure cm-claim" aria-labelledby={titleId}>
      <h2 className="qd-sr-only" id={titleId}>Senior or PWD discount</h2>
      <button
        type="button"
        className="cm-disclosure__trigger qd-focusable"
        aria-expanded={open}
        aria-haspopup="dialog"
        aria-controls={open ? dialogId : undefined}
        onClick={openSheet}
      >
        <span className="cm-disclosure__icon" aria-hidden="true"><IdentificationIcon /></span>
        <span className="cm-disclosure__copy">
          <span className="cm-disclosure__title">Senior / PWD discount</span>
          <span className="cm-disclosure__hint">{value ? `${typeName} discount added` : "Eligible? Add your discount details"}</span>
        </span>
        <span className="cm-disclosure__action">{value ? "Edit" : "Add"}</span>
      </button>
      {open ? (
        <Sheet
          id={dialogId}
          title="Add Senior / PWD discount"
          onClose={closeSheet}
          footer={(
            <div className="cm-claim__footer">
              <Button className="cm-claim__submit" disabled={!isComplete(draft)} onClick={save}>Add discount</Button>
              <button type="button" className="cm-claim__cancel qd-focusable" onClick={closeSheet}>Cancel</button>
            </div>
          )}
        >
          <div className="cm-claim__sheet">
            <p className="cm-claim__context">For the guest ordering from {chairLabel}.</p>
            <fieldset className="cm-claim__fieldset">
              <legend className="cm-claim__legend">Discount type</legend>
              <div className="cm-claim__choices">
                <label className="cm-claim__choice" data-selected={selectedType === "SENIOR_CITIZEN" || undefined}>
                  <input type="radio" name="statutory-claim-type" checked={selectedType === "SENIOR_CITIZEN"} onChange={() => select("SENIOR_CITIZEN")} />
                  <span>Senior Citizen</span>
                </label>
                <label className="cm-claim__choice" data-selected={selectedType === "PWD" || undefined}>
                  <input type="radio" name="statutory-claim-type" checked={selectedType === "PWD"} onChange={() => select("PWD")} />
                  <span>PWD</span>
                </label>
              </div>
            </fieldset>
            {draft ? (
              <div className="cm-claim__fields">
                <div className="cm-claim__field">
                  <label htmlFor="claim-customer-name">Full name on ID</label>
                  <input id="claim-customer-name" required maxLength={120} autoComplete="name" placeholder="Enter full name" value={draft.customerName} onChange={(event) => update({ customerName: event.target.value })} />
                </div>
                <div className="cm-claim__field">
                  <label htmlFor="claim-id-reference">{idLabel}</label>
                  <input id="claim-id-reference" required maxLength={100} autoComplete="off" placeholder="Enter ID number" value={draft.idReference} onChange={(event) => update({ idReference: event.target.value })} />
                  <p className="cm-claim__helper">Your restaurant may ask to see your valid ID. Enter the number only. Do not upload an ID image.</p>
                </div>
                <div className="cm-consent">
                  <p className="cm-consent__summary">{consentSummary(privacy)}</p>
                  <Link className="cm-link qd-focusable" href={privacyNoticePath(scene)} prefetch={false} target="_blank" rel="noreferrer">Read the privacy notice</Link>
                  <label className="cm-consent__check" htmlFor={consentId}>
                    <input
                      id={consentId}
                      type="checkbox"
                      required
                      checked={draft.consent?.acknowledged === true}
                      onChange={(event) => acknowledge(event.target.checked)}
                    />
                    <span>{consentLabel(privacy)}</span>
                  </label>
                </div>
                {value ? <Button variant="secondary" className="cm-claim__remove" onClick={remove}>Remove discount</Button> : null}
              </div>
            ) : null}
            {/*
              The choice can only be offered once the server has priced this claim type, because the two
              amounts come from it. A draft of a different type has no comparison yet, so the diner adds
              their details first and the choice appears with the amounts it is about.
            */}
            {draft && comparison && value?.type === draft.type ? (
              <DiscountChoice comparison={comparison} merchantDealApplies={merchantDealApplies} claimType={draft.type} preference={draft.preference} onChange={choose} />
            ) : null}
            <div className="cm-claim__notice">
              <InformationIcon aria-hidden="true" />
              <p>Your total will be recalculated after you add your details. Discount eligibility and applicable offers will be checked.</p>
            </div>
          </div>
        </Sheet>
      ) : null}
    </section>
  );
}
