"use client";

import type { StatutoryClaimInput } from "./checkout-request";

export function StatutoryClaimForm({ value, onChange }: Readonly<{
  value: StatutoryClaimInput | null;
  onChange: (claim: StatutoryClaimInput | null) => void;
}>) {
  const select = (type: StatutoryClaimInput["type"] | null) => {
    if (type === null) onChange(null);
    else onChange({ type, customerName: "", idType: type === "SENIOR_CITIZEN" ? "NCSC" : "PWD_ID", idReference: "" });
  };
  const update = (patch: Partial<StatutoryClaimInput>) => value && onChange({ ...value, ...patch });

  return (
    <fieldset className="cm-claim">
      <legend>Statutory discount</legend>
      <p className="cm-claim__hint">Choose one benefit for the person ordering from this chair.</p>
      <div className="cm-claim__choices">
        <label><input type="radio" name="statutory-claim" checked={value === null} onChange={() => select(null)} /> No statutory discount</label>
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
        </div>
      ) : null}
    </fieldset>
  );
}
