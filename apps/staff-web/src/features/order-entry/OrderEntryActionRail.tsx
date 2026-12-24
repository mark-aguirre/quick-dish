"use client";

import { useDemoControlProps } from "../shared/demo";
import { formatPhp } from "../shared/format";
import type { StatutoryClaim } from "./ClaimEntryDialog";

interface OrderEntryActionRailProps {
  /** True once the order exists on the server, which is when the rail becomes the settlement one. */
  created: boolean;
  /** True once cash has been taken for the created order. */
  collected: boolean;
  /** How many lines the cart holds. Nothing can be paid for or cleared at zero. */
  lineCount: number;
  /** The menu value of the cart, which is the only amount this screen has before creation. */
  totalCentavos: number;
  busy: boolean;
  /** True while a dine-in order still has no table, which is the other reason payment is out of reach. */
  tableMissing: boolean;
  claim: StatutoryClaim | null;
  /**
   * True when the cart is a round going on a table's tab. A round is cooked and not paid for, so the rail ends in
   * "Send round to kitchen" instead of "Pay", and no claim, cash or receipt control belongs on it: the claim is
   * made on the share that pays, which is where the money is.
   */
  roundMode?: boolean;
  /** True once this round is on the tab, which is when the rail offers another round or a way back to it. */
  roundSent?: boolean;
  /** Where the tab this round went on is read, so the cashier can get back to the bill. */
  tabHref?: string;
  onClear: () => void;
  onClaim: () => void;
  onPay: () => void;
  onTakeCash: () => void;
  onViewReceipt: () => void;
  onStartAnother: () => void;
  onSendRound?: () => void;
}

/**
 * The band along the bottom of the counter screen: the few things a cashier does to the whole order rather than
 * to one line of it, ending in the one button the order is taken with.
 *
 * `Pay` creates the order — it is the existing create-order action under the name of the amount it is for, so a
 * cashier reads what they are about to charge. Cash is taken afterwards, from `Take cash`, against the figure the
 * server priced; nothing here settles anything on its own.
 *
 * In round mode the cart belongs to a table's tab, so the rail ends in `Send round to kitchen` and carries no
 * cash, receipt or discount control at all: a round is cooked immediately and paid for later, from the share the
 * split gives each diner.
 */
export function OrderEntryActionRail({
  created,
  collected,
  lineCount,
  totalCentavos,
  busy,
  tableMissing,
  claim,
  roundMode = false,
  roundSent = false,
  tabHref,
  onClear,
  onClaim,
  onPay,
  onTakeCash,
  onViewReceipt,
  onStartAnother,
  onSendRound,
}: Readonly<OrderEntryActionRailProps>) {
  // The counter screen is worth seeing, so the demo keys a whole order; only creating it and taking cash for it
  // are out of reach.
  const demo = useDemoControlProps();

  if (roundMode) {
    if (roundSent) {
      return (
        <div className="qoe-rail">
          {tabHref ? <a className="qoe-rail__button" href={tabHref}>Back to tab</a> : null}
          <button type="button" className="qoe-rail__button qoe-rail__button--pay" onClick={onStartAnother}>Add another round</button>
        </div>
      );
    }
    return (
      <div className="qoe-rail">
        <button type="button" className="qoe-rail__button" disabled={lineCount === 0 || busy} onClick={onClear}>Clear round</button>
        {tabHref ? <a className="qoe-rail__button" href={tabHref}>Back to tab</a> : null}
        <button
          type="button"
          className="qoe-rail__button qoe-rail__button--pay"
          disabled={lineCount === 0 || busy}
          aria-busy={busy}
          {...demo}
          onClick={onSendRound}
        >
          {busy ? "Sending…" : `Send round to kitchen · ${formatPhp(totalCentavos)}`}
        </button>
      </div>
    );
  }

  if (created) {
    return (
      <div className="qoe-rail">
        {collected ? (
          <>
            <button type="button" className="qoe-rail__button" onClick={onViewReceipt}>View receipt</button>
            <button type="button" className="qoe-rail__button qoe-rail__button--pay" onClick={onStartAnother}>Start another order</button>
          </>
        ) : (
          <>
            <button type="button" className="qoe-rail__button" onClick={onStartAnother}>Start another order</button>
            <button type="button" className="qoe-rail__button qoe-rail__button--pay" {...demo} onClick={onTakeCash}>Take cash</button>
          </>
        )}
      </div>
    );
  }

  return (
    <div className="qoe-rail">
      <button type="button" className="qoe-rail__button" disabled={lineCount === 0 || busy} onClick={onClear}>Clear order</button>
      <button type="button" className="qoe-rail__button" disabled={busy} onClick={onClaim}>
        {claim ? `${claim.type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD"} discount added` : "Add Senior or PWD discount"}
      </button>
      {tableMissing && lineCount > 0 ? <p className="qoe-rail__hint">Choose a table before creating this order.</p> : null}
      <button
        type="button"
        className="qoe-rail__button qoe-rail__button--pay"
        disabled={lineCount === 0 || tableMissing || busy}
        aria-busy={busy}
        {...demo}
        onClick={onPay}
      >
        {busy ? "Creating…" : `Pay ${formatPhp(totalCentavos)}`}
      </button>
    </div>
  );
}
