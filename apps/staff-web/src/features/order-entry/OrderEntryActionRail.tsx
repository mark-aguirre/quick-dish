"use client";

import { ShoppingBag } from "lucide-react";
import { useDemoControlProps } from "../shared/demo";
import { formatPhp } from "../shared/format";
import type { StatutoryClaim } from "./ClaimEntryDialog";

/**
 * Shortens a table label for display: removes "Demo " prefix if present, normalizes
 * "Table N" to "Table NN" with zero-padding, and keeps other labels as-is.
 */
function formatTableButtonLabel(label: string): string {
  // Remove "Demo " prefix if present (case-insensitive)
  const cleaned = label.replace(/^demo\s+/i, "");
  // If the label is now a plain number, zero-pad to 2 digits and prefix with "Table"
  if (/^\d+$/.test(cleaned)) {
    return `Table ${cleaned.padStart(2, "0")}`;
  }
  // If the label is "Table N", normalize to "Table NN"
  const match = cleaned.match(/^table\s+(\d+)$/i);
  if (match) {
    return `Table ${match[1].padStart(2, "0")}`;
  }
  return cleaned;
}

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
  /** The chosen table's label, or undefined while a dine-in order has none. */
  tableLabel?: string;
  /** True when the channel needs a table (dine-in) and the button should be shown. */
  showTablePicker?: boolean;
  claim: StatutoryClaim | null;
  /**
   * True while this cart is correcting a sale that was already created, which is what makes the pay button say
   * so: it cancels that order and creates its replacement in one act, rather than selling a second one.
   */
  correcting?: boolean;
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
  /** How many carts are parked at this restaurant's counters, shown as a badge on the held-orders button. */
  heldCount?: number;
  onClear: () => void;
  onClaim: () => void;
  onPay: () => void;
  onTakeCash: () => void;
  onViewReceipt: () => void;
  onStartAnother: () => void;
  onSendRound?: () => void;
  /** Parks the cart so the next customer can be served. Absent in round mode, where the tab already holds it. */
  onHold?: () => void;
  /** Opens the carts parked at this restaurant's counters. Absent in round mode. */
  onOpenHeldCarts?: () => void;
  /** Opens the table picker dialog. Absent in round mode. */
  onOpenTables?: () => void;
  /**
   * Reopens the created order as a cart to be keyed again. It is offered only before any money is taken: once
   * cash is in the drawer the sale is refunded rather than corrected.
   */
  onCorrect?: () => void;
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
  tableLabel,
  showTablePicker = false,
  claim,
  correcting = false,
  roundMode = false,
  roundSent = false,
  tabHref,
  heldCount,
  onClear,
  onClaim,
  onPay,
  onTakeCash,
  onViewReceipt,
  onStartAnother,
  onSendRound,
  onHold,
  onOpenHeldCarts,
  onOpenTables,
  onCorrect,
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
            {/*
              * Nobody has paid yet, so the sale can still be put right. It cancels this order and creates its
              * replacement in one act: an order's lines cannot be edited, and the customer gets a new number.
              */}
            {onCorrect ? <button type="button" className="qoe-rail__button" {...demo} onClick={onCorrect}>Correct order</button> : null}
            <button type="button" className="qoe-rail__button qoe-rail__button--pay" {...demo} onClick={onTakeCash}>Take cash</button>
          </>
        )}
      </div>
    );
  }

  return (
    <div className="qoe-rail">
      {/* Table picker at start, shown only for dine-in when channel needs a table */}
      {showTablePicker && onOpenTables ? (
        <button
          type="button"
          className="qoe-rail__button qoe-rail__table"
          aria-haspopup="dialog"
          disabled={created || busy}
          onClick={onOpenTables}
        >
          {tableLabel ? formatTableButtonLabel(tableLabel) : "Choose table"}
        </button>
      ) : null}
      <button type="button" className="qoe-rail__button" disabled={lineCount === 0 || busy} onClick={onClear}>Clear order</button>
      <button type="button" className="qoe-rail__button" disabled={busy} onClick={onClaim}>
        {claim ? `${claim.type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD"} discount added` : "Add Senior or PWD discount"}
      </button>
      {/*
        * Parking the cart charges nobody and reserves nothing: it is the keystrokes kept so the queue can move
        * while one customer makes up their mind. A correction in progress cannot be parked, because the order it
        * replaces is still live and only this screen knows that.
        */}
      {onHold && !correcting ? (
        <button type="button" className="qoe-rail__button" disabled={lineCount === 0 || busy} {...demo} onClick={onHold}>Hold order</button>
      ) : null}
      {/* The way back to carts somebody parked. Placed right after Hold order so both held-cart controls are together. */}
      {onOpenHeldCarts ? (
        <button type="button" className="qoe-rail__button qoe-rail__held" aria-haspopup="dialog" {...demo} onClick={onOpenHeldCarts}>
          <ShoppingBag aria-hidden="true" focusable="false" />
          <span>Held orders</span>
          {heldCount !== undefined && heldCount > 0 ? <span className="qoe-rail__badge">{heldCount}</span> : null}
        </button>
      ) : null}
      {tableMissing && lineCount > 0 ? <p className="qoe-rail__hint">Choose a table before creating this order.</p> : null}
      <button
        type="button"
        className="qoe-rail__button qoe-rail__button--pay"
        disabled={lineCount === 0 || tableMissing || busy}
        aria-busy={busy}
        {...demo}
        onClick={onPay}
      >
        {busy ? (correcting ? "Correcting…" : "Creating…") : `${correcting ? "Correct order" : "Pay"} ${formatPhp(totalCentavos)}`}
      </button>
    </div>
  );
}
