import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";
import { formatPhp } from "./format";

/**
 * PHP 10,000, the most change one cash sale can give back. It is the API's own bound (`CashChange`), mirrored
 * here so the confirm button is disabled before a tender with an extra zero in it is ever sent.
 */
export const MAX_CHANGE_CENTAVOS = 1_000_000;

/** The notes a cashier is handed, in the order the keypad lists them. "Exact" is the amount due itself. */
export const TENDER_PRESET_CENTAVOS: readonly number[] = [2_000, 5_000, 10_000, 20_000, 50_000, 100_000];

/**
 * The change to give back, which is the tender less the amount due in exact centavos. There is no rounding: a
 * rounding rule would move the VAT base and the receipt's amount block. This mirrors the server's arithmetic for
 * display only — the change that is stored is the one the API computed and the one the response carries back.
 */
export function changeCentavos(amountDueCentavos: number, tenderedCentavos: number): number {
  return Math.max(0, tenderedCentavos - amountDueCentavos);
}

/** True when this tender may be confirmed: it covers the amount due and gives back no more than the cap. */
export function tenderIsAcceptable(amountDueCentavos: number, tenderedCentavos: number | undefined): boolean {
  if (tenderedCentavos === undefined || amountDueCentavos <= 0) return false;
  return tenderedCentavos >= amountDueCentavos && tenderedCentavos - amountDueCentavos <= MAX_CHANGE_CENTAVOS;
}

/**
 * What the amount field says about a tender that cannot be confirmed, or undefined when it can. An empty field
 * is not a mistake yet, so it carries the hint rather than an error.
 */
export function tenderHint(amountDueCentavos: number, tenderedCentavos: number | undefined, typed: boolean): string {
  if (!typed) return `Enter what the customer handed over. ${formatPhp(amountDueCentavos)} is due.`;
  if (tenderedCentavos === undefined) return "Enter the tender in pesos, such as 500 or 500.50.";
  if (tenderedCentavos < amountDueCentavos) return `That doesn't cover the ${formatPhp(amountDueCentavos)} due.`;
  if (tenderedCentavos - amountDueCentavos > MAX_CHANGE_CENTAVOS) return `A tender may be at most ${formatPhp(MAX_CHANGE_CENTAVOS)} above the amount due.`;
  return `Change ${formatPhp(changeCentavos(amountDueCentavos, tenderedCentavos))}.`;
}

/**
 * How much of a bill one tender may settle, given what the bill still owes. An allocation above the balance is
 * refused by the API and unrepresentable in its database; checking it here is what disables Confirm instead of
 * letting a cashier take money the server will not record.
 */
export function allocationIsAcceptable(remainingCentavos: number, allocatedCentavos: number | undefined): boolean {
  if (allocatedCentavos === undefined) return false;
  return allocatedCentavos >= 1 && allocatedCentavos <= remainingCentavos;
}

/** What the amount field says about an allocation that cannot be confirmed, or undefined when it can. */
export function allocationHint(remainingCentavos: number, allocatedCentavos: number | undefined, typed: boolean): string | undefined {
  if (!typed) return `Leave this to settle the whole ${formatPhp(remainingCentavos)} balance.`;
  if (allocatedCentavos === undefined) return "Enter the amount in pesos, such as 500 or 500.50.";
  if (allocatedCentavos < 1) return "An allocation has to be at least ₱0.01.";
  if (allocatedCentavos > remainingCentavos) return `This bill only has ${formatPhp(remainingCentavos)} left to pay.`;
  return undefined;
}

/**
 * What staff read when a tender is refused. The console says it in its own words: the API's detail names
 * amounts and states a cashier has no use for, and nothing from the backend is ever shown as prose.
 */
export function cashRefusalSentence(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "cash-tender-invalid":
      return "Check the tender. It has to cover the amount due and can't be more than ₱10,000 above it.";
    case "cash-amount-changed":
      return "The amount due changed. Check the new amount and take the tender again.";
    case "cash-not-collectable":
      return "This can't be settled with cash any more. Refresh to see where it stands.";
    case "payment-in-progress":
      return "Someone may still be paying for this online. Wait a moment and try again.";
    case "payment-already-settled":
      return "This has already been paid. Take no money and refresh.";
    case "overpayment-refused":
      return "That's more than this bill still owes. Take the balance, or less.";
    case "shift-not-open":
      return "Open a shift before taking cash.";
    case "request-key-reused":
      return "That request key was already used for another tender. Close this and try again.";
    case "forbidden":
      return "Your account can't take cash.";
    case "not-found":
      return "This was not found. Refresh and try again.";
    default:
      return "We couldn't take this tender. Nothing was collected. Try again.";
  }
}
