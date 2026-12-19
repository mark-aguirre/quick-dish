"use client";

import {
  MAX_ACCREDITATION_NUMBER_LENGTH,
  MAX_BIR_TEXT_LENGTH,
  MAX_BUSINESS_ADDRESS_LENGTH,
  MAX_MIN_LENGTH,
  MAX_PERMIT_NUMBER_LENGTH,
  MAX_REGISTERED_NAME_LENGTH,
  MAX_SERIAL_NUMBER_LENGTH,
  MAX_SERIES_PREFIX_LENGTH,
  taxError,
} from "./settings-view";
import type { TaxDraft, VatRegistration } from "./settings-view";

interface TaxSettingsCardProps {
  tax: TaxDraft;
  /** True once the restaurant has entered permit information, which is what heads a receipt "Official receipt". */
  official: boolean;
  /** True once the first receipt has been issued, after which the series start and end cannot move. */
  seriesLocked: boolean;
  /** True once the last issued number passed the series end. It never blocks a sale; it asks for the next series. */
  seriesExhausted: boolean;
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
export function TaxSettingsCard({ tax, official, seriesLocked, seriesExhausted, busy, onChange }: Readonly<TaxSettingsCardProps>) {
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

      <div className="qst-group" data-testid="tax-permit-group">
        <h3>Permit and invoice series</h3>
        <p className="qst-hint">
          Each of these is printed on a receipt word for word and frozen onto it as it is issued, so changing one later never
          rewrites a receipt already handed over.
        </p>

        <div className="qst-field">
          <label htmlFor="qst-bir-permit-number">Permit number</label>
          <input
            id="qst-bir-permit-number"
            value={tax.birPermitNumber}
            maxLength={MAX_PERMIT_NUMBER_LENGTH}
            disabled={busy}
            aria-describedby="qst-permit-number-hint"
            data-testid="tax-bir-permit-number"
            onChange={(event) => update({ birPermitNumber: event.target.value })}
          />
          <p className="qst-hint" id="qst-permit-number-hint">Optional. Entering it heads later receipts “Official receipt”.</p>
        </div>

        <div className="qst-field">
          <label htmlFor="qst-bir-permit-issued-on">Permit issued on</label>
          <input
            id="qst-bir-permit-issued-on"
            type="date"
            value={tax.birPermitIssuedOn}
            disabled={busy}
            data-testid="tax-bir-permit-issued-on"
            onChange={(event) => update({ birPermitIssuedOn: event.target.value })}
          />
        </div>

        <div className="qst-field">
          <label htmlFor="qst-bir-permit-valid-until">Permit valid until</label>
          <input
            id="qst-bir-permit-valid-until"
            type="date"
            value={tax.birPermitValidUntil}
            disabled={busy}
            aria-describedby="qst-permit-valid-hint"
            data-testid="tax-bir-permit-valid-until"
            onChange={(event) => update({ birPermitValidUntil: event.target.value })}
          />
          <p className="qst-hint" id="qst-permit-valid-hint">Optional. Not before the date the permit was issued.</p>
        </div>

        <div className="qst-field">
          <label htmlFor="qst-bir-min">Machine identification number (MIN)</label>
          <input
            id="qst-bir-min"
            value={tax.birMin}
            maxLength={MAX_MIN_LENGTH}
            disabled={busy}
            data-testid="tax-bir-min"
            onChange={(event) => update({ birMin: event.target.value })}
          />
        </div>

        <div className="qst-field">
          <label htmlFor="qst-bir-serial-number">POS serial number</label>
          <input
            id="qst-bir-serial-number"
            value={tax.birSerialNumber}
            maxLength={MAX_SERIAL_NUMBER_LENGTH}
            disabled={busy}
            data-testid="tax-bir-serial-number"
            onChange={(event) => update({ birSerialNumber: event.target.value })}
          />
        </div>

        <div className="qst-field">
          <label htmlFor="qst-bir-accreditation-number">Accreditation number</label>
          <input
            id="qst-bir-accreditation-number"
            value={tax.birAccreditationNumber}
            maxLength={MAX_ACCREDITATION_NUMBER_LENGTH}
            disabled={busy}
            aria-describedby="qst-accreditation-hint"
            data-testid="tax-bir-accreditation-number"
            onChange={(event) => update({ birAccreditationNumber: event.target.value })}
          />
          <p className="qst-hint" id="qst-accreditation-hint">Optional. Your restaurant’s own accreditation number, printed as you enter it.</p>
        </div>

        <div className="qst-field">
          <label htmlFor="qst-invoice-series-prefix">Series prefix</label>
          <input
            id="qst-invoice-series-prefix"
            value={tax.invoiceSeriesPrefix}
            maxLength={MAX_SERIES_PREFIX_LENGTH}
            pattern="[A-Z0-9-]{1,8}"
            autoCapitalize="characters"
            disabled={busy}
            aria-describedby="qst-series-prefix-hint"
            data-testid="tax-invoice-series-prefix"
            onChange={(event) => update({ invoiceSeriesPrefix: event.target.value.toUpperCase() })}
          />
          <p className="qst-hint" id="qst-series-prefix-hint">
            Optional. 1 to 8 characters of A-Z, 0-9 and -, printed before the ten-digit number. Editable at any time.
          </p>
        </div>

        <div className="qst-field">
          <label htmlFor="qst-invoice-series-start">Series start</label>
          <input
            id="qst-invoice-series-start"
            inputMode="numeric"
            value={tax.invoiceSeriesStart}
            maxLength={10}
            disabled={busy || seriesLocked}
            aria-describedby="qst-series-start-hint"
            data-testid="tax-invoice-series-start"
            onChange={(event) => update({ invoiceSeriesStart: event.target.value })}
          />
          <p className="qst-hint" id="qst-series-start-hint">
            {seriesLocked
              ? "Set before your first receipt and fixed since: moving it would mint a number already printed."
              : "The first number of your authorized series, from 1 to 9,999,999,999. It cannot be changed once your first receipt is issued."}
          </p>
        </div>

        <div className="qst-field">
          <label htmlFor="qst-invoice-series-end">Series end</label>
          <input
            id="qst-invoice-series-end"
            inputMode="numeric"
            value={tax.invoiceSeriesEnd}
            maxLength={10}
            disabled={busy || seriesLocked}
            aria-describedby="qst-series-end-hint"
            data-testid="tax-invoice-series-end"
            onChange={(event) => update({ invoiceSeriesEnd: event.target.value })}
          />
          <p className="qst-hint" id="qst-series-end-hint">Optional. Leave it blank for a series with no stated end. Reaching it never stops a sale.</p>
        </div>

        {seriesExhausted ? (
          <p className="qst-notice qst-notice--alert" role="status" data-testid="tax-series-exhausted">
            Your invoice series is used up. Receipts are still issued and numbered; apply for your next series.
          </p>
        ) : null}
      </div>

      {error ? <p className="qst-error" role="alert" data-testid="tax-error">{error}</p> : null}
      <p className="qst-hint" data-testid="tax-official-state">
        {official
          ? "Receipts are headed “Official receipt” and print your permit details."
          : "Receipts are headed “System-generated receipt”."}
        {" "}
        Entering a permit does not make QuickDish BIR-accredited: register your invoice format and ask your accountant to sign off
        before you rely on it for tax filing.
      </p>
    </section>
  );
}
