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
  onClear: () => void;
  onClaim: () => void;
  onPay: () => void;
  onTakeCash: () => void;
  onViewReceipt: () => void;
  onStartAnother: () => void;
}

/**
 * The band along the bottom of the counter screen: the few things a cashier does to the whole order rather than
 * to one line of it, ending in the one button the order is taken with.
 *
 * `Pay` creates the order — it is the existing create-order action under the name of the amount it is for, so a
 * cashier reads what they are about to charge. Cash is taken afterwards, from `Take cash`, against the figure the
 * server priced; nothing here settles anything on its own.
 */
export function OrderEntryActionRail({
  created,
  collected,
  lineCount,
  totalCentavos,
  busy,
  tableMissing,
  claim,
  onClear,
  onClaim,
  onPay,
  onTakeCash,
  onViewReceipt,
  onStartAnother,
}: Readonly<OrderEntryActionRailProps>) {
  // The counter screen is worth seeing, so the demo keys a whole order; only creating it and taking cash for it
  // are out of reach.
  const demo = useDemoControlProps();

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
