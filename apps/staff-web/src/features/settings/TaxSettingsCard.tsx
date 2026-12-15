"use client";

import { MAX_BIR_TEXT_LENGTH, MAX_BUSINESS_ADDRESS_LENGTH, MAX_REGISTERED_NAME_LENGTH, taxError } from "./settings-view";
import type { TaxDraft, VatRegistration } from "./settings-view";

interface TaxSettingsCardProps {
  tax: TaxDraft;
  /** True once the restaurant has entered permit information, which is what heads a receipt "Official receipt". */
  official: boolean;
  busy: boolean;
  onChange(tax: TaxDraft): void;
}

const REGISTRATIONS: readonly { value: VatRegistration; label: string; hint: string }[] = [
  { value: "VAT_REGISTERED", label: "VAT-registered", hint: "Your menu prices include 12% VAT." },
  { value: "NON_VAT", label: "Non-VAT", hint: "Your menu prices carry no VAT, and receipts read Non-VAT." },
];

/**
 * The restaurant's tax identity, as its BIR Certificate of Registration states it. Everything here is printed
 * on a receipt word for word, so each field says what it does to the document rather than describing the
 * record behind it.
 */
export function TaxSettingsCard({ tax, official, busy, onChange }: Readonly<TaxSettingsCardProps>) {
  const error = taxError(tax);

  function update(change: Partial<TaxDraft>) {
    onChange({ ...tax, ...change });
  }

  return (
    <section className="qst-card" aria-labelledby="qst-tax-title" data-testid="tax-settings-card">
      <div className="qst-card__head">
        <h2 id="qst-tax-title">Tax and BIR</h2>
        <p>Enter the details exactly as they appear on your BIR Certificate of Registration (Form 2303).</p>
      </div>

      <fieldset className="qst-methods">
        <legend>VAT registration</legend>
        {REGISTRATIONS.map((registration) => (
          <label className="qst-check" key={registration.value}>
            <input
              type="radio"
              name="vat-registration"
              value={registration.value}
              checked={tax.vatRegistration === registration.value}
              disabled={busy}
              data-testid={registration.value === "VAT_REGISTERED" ? "tax-vat-registered" : "tax-non-vat"}
              onChange={() => update({ vatRegistration: registration.value })}
            />
            <span>{registration.label}</span>
          </label>
        ))}
      </fieldset>
      <p className="qst-hint">{REGISTRATIONS.find((registration) => registration.value === tax.vatRegistration)?.hint}</p>

      <div className="qst-field">
        <label htmlFor="qst-registered-name">Registered business name</label>
        <input
          id="qst-registered-name"
          value={tax.registeredName}
          maxLength={MAX_REGISTERED_NAME_LENGTH}
          autoComplete="organization"
          disabled={busy}
          data-testid="tax-registered-name"
          onChange={(event) => update({ registeredName: event.target.value })}
        />
      </div>

      <div className="qst-field">
        <label htmlFor="qst-tin">TIN</label>
        <input
          id="qst-tin"
          inputMode="numeric"
          value={tax.tin}
          maxLength={20}
          disabled={busy}
          aria-describedby="qst-tin-hint"
          data-testid="tax-tin"
          onChange={(event) => update({ tin: event.target.value })}
        />
        <p className="qst-hint" id="qst-tin-hint">Nine digits, or twelve with the branch suffix. Dashes are optional.</p>
      </div>

      <div className="qst-field">
        <label htmlFor="qst-business-address">Business address</label>
        <textarea
          id="qst-business-address"
          rows={2}
          value={tax.businessAddress}
          maxLength={MAX_BUSINESS_ADDRESS_LENGTH}
          disabled={busy}
          data-testid="tax-business-address"
          onChange={(event) => update({ businessAddress: event.target.value })}
        />
      </div>

      <div className="qst-field">
        <label htmlFor="qst-branch-code">Branch code</label>
        <input
          id="qst-branch-code"
          inputMode="numeric"
          value={tax.branchCode}
          maxLength={5}
          disabled={busy}
          aria-describedby="qst-branch-hint"
          data-testid="tax-branch-code"
          onChange={(event) => update({ branchCode: event.target.value })}
        />
        <p className="qst-hint" id="qst-branch-hint">Optional. Three to five digits, for a branch of a registered business.</p>
      </div>

      <div className="qst-field">
        <label htmlFor="qst-bir-permit">BIR permit</label>
        <textarea
          id="qst-bir-permit"
          rows={2}
          value={tax.birPermit}
          maxLength={MAX_BIR_TEXT_LENGTH}
          disabled={busy}
          aria-describedby="qst-permit-hint"
          data-testid="tax-bir-permit"
          onChange={(event) => update({ birPermit: event.target.value })}
        />
        <p className="qst-hint" id="qst-permit-hint">Optional. Printed on every receipt word for word. Until you enter it, receipts are headed “System-generated receipt”.</p>
      </div>

      <div className="qst-field">
        <label htmlFor="qst-invoice-series">Invoice series</label>
        <textarea
          id="qst-invoice-series"
          rows={2}
          value={tax.invoiceSeries}
          maxLength={MAX_BIR_TEXT_LENGTH}
          disabled={busy}
          aria-describedby="qst-series-hint"
          data-testid="tax-invoice-series"
          onChange={(event) => update({ invoiceSeries: event.target.value })}
        />
        <p className="qst-hint" id="qst-series-hint">Optional. The authorized series as your permit states it.</p>
      </div>

      {error ? <p className="qst-error" role="alert" data-testid="tax-error">{error}</p> : null}
      <p className="qst-hint" data-testid="tax-official-state">
        {official
          ? "Receipts are headed “Official receipt” and print your permit details."
          : "Receipts are headed “System-generated receipt”. QuickDish is not BIR-accredited: register your invoice format and ask your accountant to sign off before you rely on it for tax filing."}
      </p>
    </section>
  );
}
