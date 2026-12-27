"use client";

import { Maximize2, Minimize2, Search, ShoppingBag } from "lucide-react";
import { useSyncExternalStore } from "react";
import { CHANNEL_HINTS, CHANNEL_LABELS, channelNeedsTable } from "./order-entry-view";
import type { StaffOrderChannel } from "./order-entry-view";

function subscribeFullscreen(notify: () => void) {
  document.addEventListener("fullscreenchange", notify);
  return () => document.removeEventListener("fullscreenchange", notify);
}

const CHANNELS: readonly StaffOrderChannel[] = ["DINE_IN_STAFF", "TAKEOUT"];

/**
 * Shortens a table label for display in the top bar: removes "Demo " prefix if present, normalizes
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

interface OrderEntryTopBarProps {
  channel: StaffOrderChannel;
  /**
   * The tab this round is going on, as "Tab 7 · Table 3", or undefined on an ordinary counter sale. With a tab
   * there is nothing to choose: the bill and the table are fixed by the tab the cashier opened.
   */
  tabLabel?: string | undefined;
  /** The chosen table's label, or undefined while a dine-in order has none. */
  tableLabel: string | undefined;
  /** The cashier's search over the whole menu. Owned by the workspace so a category tap can clear it. */
  query: string;
  /** False while the menu is empty, which is when there is nothing to search. */
  searchable: boolean;
  disabled: boolean;
  onChannelChange: (channel: StaffOrderChannel) => void;
  onOpenTables: () => void;
  onQueryChange: (query: string) => void;
  /**
   * Opens the carts parked at this restaurant's counters. Absent in round mode, where the cart belongs to a tab
   * that already holds it.
   */
  onOpenHeldCarts?: () => void;
}

/**
 * The band across the top of the counter screen: what kind of order this is, which table it is for, and the
 * search a cashier reaches for when they know the item's name but not its category. It is deliberately one row —
 * every other pixel of the screen belongs to the order on the left and the menu on the right.
 *
 * The table itself is chosen in a dialog: a floor of forty tables cannot be a row of tiles, and the trigger keeps
 * the chosen one in view.
 */
export function OrderEntryTopBar({
  channel,
  tabLabel,
  tableLabel,
  query,
  searchable,
  disabled,
  onChannelChange,
  onOpenTables,
  onQueryChange,
  onOpenHeldCarts,
}: Readonly<OrderEntryTopBarProps>) {
  const round = tabLabel !== undefined;
  const fullscreen = useSyncExternalStore(subscribeFullscreen, () => document.fullscreenElement !== null, () => false);
  const canFullscreen = useSyncExternalStore(subscribeFullscreen, () => document.fullscreenEnabled, () => false);
  const toggleFullscreen = () => {
    const request = document.fullscreenElement
      ? document.exitFullscreen()
      : document.documentElement.requestFullscreen();
    request.catch(() => undefined);
  };
  return (
    <div className="qoe-bar">
      {round ? (
        <p className="qoe-bar__tab" data-testid="order-entry-tab">{tabLabel}</p>
      ) : (
        <fieldset className="qoe-bar__channel" disabled={disabled}>
          <legend className="qd-sr-only">Order type</legend>
          {CHANNELS.map((option) => (
            <label key={option} className="qoe-tile qoe-bar__option">
              <input
                type="radio"
                name="order-channel"
                checked={channel === option}
                onChange={() => onChannelChange(option)}
              />
              <span>{CHANNEL_LABELS[option]}</span>
            </label>
          ))}
        </fieldset>
      )}

      {!round && channelNeedsTable(channel) ? (
        <button
          type="button"
          className="qoe-bar__table qd-focusable"
          aria-haspopup="dialog"
          disabled={disabled}
          onClick={onOpenTables}
        >
          {tableLabel ? formatTableButtonLabel(tableLabel) : (
            <>
              <span className="qoe-bar__table-long">Choose table</span>
              <span className="qoe-bar__table-short">Table</span>
            </>
          )}
        </button>
      ) : null}

      <p className="qoe-bar__hint">
        {round ? "This round goes on the table's tab and is cooked now. Nothing is paid until the bill is split." : CHANNEL_HINTS[channel]}
      </p>

      {/*
        * The way back to a cart somebody parked. It sits here rather than on the action rail because it is not
        * something done to the order being keyed: it is where the other orders are.
        */}
      {!round && onOpenHeldCarts ? (
        <button
          type="button"
          className="qoe-bar__held qd-focusable"
          aria-haspopup="dialog"
          onClick={onOpenHeldCarts}
        >
          <ShoppingBag aria-hidden="true" focusable="false" />
          <span className="qoe-bar__held-label">Held</span>
        </button>
      ) : null}

      {searchable ? (
        <label className="qoe-search">
          <Search aria-hidden="true" focusable="false" />
          <span className="qd-sr-only">Search the menu</span>
          <input
            type="search"
            placeholder="Search all items"
            autoComplete="off"
            value={query}
            onChange={(event) => onQueryChange(event.target.value)}
          />
        </label>
      ) : null}

      {canFullscreen ? (
        <button
          type="button"
          className="qoe-bar__table qoe-bar__fullscreen qd-focusable"
          aria-pressed={fullscreen}
          onClick={toggleFullscreen}
        >
          {fullscreen ? <Minimize2 aria-hidden="true" focusable="false" /> : <Maximize2 aria-hidden="true" focusable="false" />}
          <span className="qd-sr-only">{fullscreen ? "Exit full screen" : "Full screen"}</span>
        </button>
      ) : null}
    </div>
  );
}
