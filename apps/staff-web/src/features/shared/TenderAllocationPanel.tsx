"use client";

import type { components } from "@quickdish/api-client";
import { allocationHint } from "./cash-tender";
import { formatPhp } from "./format";
import { applyPadKey } from "./NumberPad";

export type PaymentAllocation = components["schemas"]["PaymentAllocation"];

interface TenderAllocationPanelProps {
  /** What the bill owes in total, frozen when it was created. */
  amountDueCentavos: number;
  /** What is still owed. It is the server's own subtraction, never this screen's. */
  remainingCentavos: number;
  /** Every tender already taken, oldest first. */
  allocations: readonly PaymentAllocation[];
  /** How much of the balance this tender settles, in pesos as typed. Empty means the whole balance. */
  amount: string;
  /** The same figure in centavos, or undefined when the field cannot be read as money. */
  allocatedCentavos: number | undefined;
  disabled: boolean;
  onAmountChange: (amount: string) => void;
}

/** The rails a tender may arrive on, by the words a cashier reads rather than the provider's own. */
const METHOD_LABELS: Record<string, string> = {
  cash: "Cash",
  card: "Card",
  gcash: "GCash",
  paymaya: "Maya",
  qrph: "QR Ph",
};

/** What a tender that has not settled yet says for itself, so a pending row is never read as money taken. */
const STATUS_LABELS: Record<string, string> = {
  CREATING: "Starting",
  PENDING: "Waiting for payment",
  FAILED: "Failed",
  EXPIRED: "Expired",
};

function tenderLabel(allocation: PaymentAllocation): string {
  return METHOD_LABELS[allocation.method ?? ""] ?? (allocation.status === "PAID" ? "Online" : "Online checkout");
}

/**
 * The split-tender half of the cash dialog: what the bill owes, what has already been taken against it, what is
 * left, and how much of that this tender settles.
 *
 * The balance it shows is the one the API answered, never a subtraction of its own, and the amount field is
 * bounded by it: an allocation above the balance leaves `allocationHint` with a sentence and the dialog's Confirm
 * disabled, so a cashier is stopped before the server has to refuse them. The server refuses it too, and the
 * database cannot store it at all; this exists so nobody has to find that out by taking money first.
 */
export function TenderAllocationPanel({
  amountDueCentavos,
  remainingCentavos,
  allocations,
  amount,
  allocatedCentavos,
  disabled,
  onAmountChange,
}: Readonly<TenderAllocationPanelProps>) {
  const typed = amount !== "";
  const hint = allocationHint(remainingCentavos, typed ? allocatedCentavos : 0, typed);
  const settled = allocations.filter((allocation) => allocation.status === "PAID");

  return (
    <section className="qct-split" aria-label="Split this bill">
      <p className="qct-due">
        <span>Balance</span>
        <strong className="qo-money" data-testid="allocation-remaining">{formatPhp(remainingCentavos)}</strong>
      </p>
      {settled.length > 0 ? (
        <dl className="qct-figures" data-testid="allocation-tenders">
          <div>
            <dt>Bill</dt>
            <dd className="qo-money">{formatPhp(amountDueCentavos)}</dd>
          </div>
          {allocations.map((allocation) => (
            <div key={allocation.paymentId}>
              <dt>
                {tenderLabel(allocation)}
                {allocation.status === "PAID" ? null : ` · ${STATUS_LABELS[allocation.status] ?? allocation.status}`}
              </dt>
              <dd className="qo-money">{formatPhp(allocation.amountCentavos)}</dd>
            </div>
          ))}
        </dl>
      ) : null}

      <label className="qct-field">
        <span>Amount to settle now</span>
        <span className="qct-field__box">
          <span className="qct-field__prefix" aria-hidden="true">₱</span>
          <input
            type="text"
            inputMode="none"
            readOnly
            autoComplete="off"
            value={amount}
            disabled={disabled}
            aria-describedby="allocation-amount-hint"
            aria-invalid={hint !== undefined && typed}
            onChange={(event) => onAmountChange(event.target.value)}
            onKeyDown={(event) => {
              if (event.ctrlKey || event.metaKey || event.altKey) return;
              if (/^[0-9.]$/.test(event.key) || event.key === "Backspace") {
                event.preventDefault();
                onAmountChange(applyPadKey(amount, event.key));
              }
            }}
          />
        </span>
        <small id="allocation-amount-hint">{hint ?? `Settling ${formatPhp(allocatedCentavos ?? remainingCentavos)} of this bill.`}</small>
      </label>
    </section>
  );
}
