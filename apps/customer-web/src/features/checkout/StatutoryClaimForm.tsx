"use client";

import { useId, useState } from "react";
import { Button } from "@quickdish/ui";
import { ChevronRightIcon, IdentificationIcon } from "../../components/icons";
import type { StatutoryClaimInput } from "./checkout-request";

export function StatutoryClaimForm({ value, onChange }: Readonly<{
  value: StatutoryClaimInput | null;
  onChange: (claim: StatutoryClaimInput | null) => void;
}>) {
  const [expanded, setExpanded] = useState(false);
  const [collapsedWithValue, setCollapsedWithValue] = useState(false);
  const regionId = useId();
  const titleId = useId();
  const open = value !== null ? !collapsedWithValue : expanded;

  const select = (type: StatutoryClaimInput["type"]) => {
    setExpanded(true);
    setCollapsedWithValue(false);
    onChange({ type, customerName: "", idType: type === "SENIOR_CITIZEN" ? "NCSC" : "PWD_ID", idReference: "" });
  };
  const update = (patch: Partial<StatutoryClaimInput>) => value && onChange({ ...value, ...patch });

  function remove() {
    onChange(null);
    setExpanded(false);
    setCollapsedWithValue(false);
  }

  return (
    <section className="cm-disclosure cm-claim" aria-labelledby={titleId}>
      <h2 className="qd-sr-only" id={titleId}>Senior or PWD discount</h2>
      <button
        type="button"
        className="cm-disclosure__trigger qd-focusable"
        aria-expanded={open}
        aria-controls={regionId}
        onClick={() => (value !== null ? setCollapsedWithValue((current) => !current) : setExpanded((current) => !current))}
      >
        <span className="cm-disclosure__icon" aria-hidden="true"><IdentificationIcon /></span>
        <span className="cm-disclosure__copy">
          <span className="cm-disclosure__title">Senior / PWD discount</span>
          <span className="cm-disclosure__hint">{value ? `${value.type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD"} details added` : "Eligible? Add your discount details"}</span>
        </span>
        <span className="cm-disclosure__action">{value ? "Added" : open ? "Close" : "Add"}</span>
        <ChevronRightIcon className="cm-disclosure__chevron" />
      </button>
      {open ? (
        <fieldset className="cm-disclosure__region cm-claim__region" id={regionId}>
          <legend className="qd-sr-only">Choose a statutory discount</legend>
          <p className="cm-claim__hint">Choose one benefit for the person ordering from this chair.</p>
          <div className="cm-claim__choices">
            <label><input type="radio" name="statutory-claim" checked={value?.type === "SENIOR_CITIZEN"} onChange={() => select("SENIOR_CITIZEN")} /> Senior Citizen</label>
            <label><input type="radio" name="statutory-claim" checked={value?.type === "PWD"} onChange={() => select("PWD")} /> PWD</label>
          </div>
          {value ? (
            <div className="cm-claim__fields">
              <label htmlFor="claim-customer-name">Customer name</label>
              <input id="claim-customer-name" required maxLength={120} autoComplete="name" value={value.customerName} onChange={(event) => update({ customerName: event.target.value })} />
              <label htmlFor="claim-id-type">ID type</label>
              <select id="claim-id-type" required value={value.idType} onChange={(event) => update({ idType: event.target.value })}>
                {value.type === "SENIOR_CITIZEN" ? (
                  <><option value="NCSC">Senior Citizen ID</option><option value="DIGITAL_SENIOR_ID">Digital Senior Citizen ID</option><option value="OTHER">Other accepted ID</option></>
                ) : (
                  <><option value="PWD_ID">PWD ID</option><option value="DIGITAL_PWD_ID">Digital PWD ID</option><option value="OTHER">Other accepted ID</option></>
                )}
              </select>
              <label htmlFor="claim-id-reference">ID reference</label>
              <input id="claim-id-reference" required maxLength={100} autoComplete="off" value={value.idReference} onChange={(event) => update({ idReference: event.target.value })} />
              <p className="cm-claim__privacy">Enter the reference only. Do not upload an ID image. Restaurant staff will verify the claim before payment.</p>
              <Button variant="secondary" onClick={remove}>Remove discount details</Button>
            </div>
          ) : null}
        </fieldset>
      ) : null}
    </section>
  );
}
