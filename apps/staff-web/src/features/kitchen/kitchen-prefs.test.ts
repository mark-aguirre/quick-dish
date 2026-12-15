import { afterEach, beforeEach, expect, it } from "vitest";
import {
  DEFAULT_PREFS,
  PRINTED_LIMIT,
  hasPrinted,
  readPrefs,
  readPrintedIds,
  recordPrinted,
  resetPrefsCache,
  ticketHref,
  writePrefs,
} from "./kitchen-prefs";

beforeEach(() => { window.localStorage.clear(); resetPrefsCache(); });
afterEach(() => { window.localStorage.clear(); resetPrefsCache(); });

it("round-trips one preference without disturbing the others", () => {
  expect(readPrefs()).toEqual(DEFAULT_PREFS);

  writePrefs({ sound: true, volume: 0.3 });
  writePrefs({ paper: "58mm" });

  expect(readPrefs()).toEqual({ ...DEFAULT_PREFS, sound: true, volume: 0.3, paper: "58mm" });
});

it("falls back to the defaults on malformed or out-of-range stored preferences", () => {
  window.localStorage.setItem("qd.kitchen.prefs.v1", "{not json");
  expect(readPrefs()).toEqual(DEFAULT_PREFS);

  window.localStorage.setItem("qd.kitchen.prefs.v1", JSON.stringify({ sound: true, volume: 9, autoPrint: false, paper: "a3", stationId: "all" }));
  expect(readPrefs()).toEqual(DEFAULT_PREFS);
});

it("remembers printed tickets newest last and forgets the oldest past the cap", () => {
  recordPrinted("order-a");
  expect(hasPrinted("order-a")).toBe(true);
  expect(hasPrinted("order-b")).toBe(false);

  // The same order printed twice is one entry, so a reprint cannot push the list along.
  recordPrinted("order-a");
  expect(readPrintedIds()).toEqual(["order-a"]);

  for (let index = 0; index < PRINTED_LIMIT; index += 1) recordPrinted(`order-${index}`);
  expect(readPrintedIds()).toHaveLength(PRINTED_LIMIT);
  expect(hasPrinted("order-a")).toBe(false);
  expect(hasPrinted(`order-${PRINTED_LIMIT - 1}`)).toBe(true);
});

it("builds the ticket url from the station, the paper and whether it prints itself", () => {
  expect(ticketHref("order-1", { station: "all", paper: "80mm" })).toBe("/kitchen/tickets/order-1?station=all&paper=80mm");
  expect(ticketHref("order-1", { station: "default", paper: "a4", autoPrint: true }))
    .toBe("/kitchen/tickets/order-1?station=default&paper=a4&autoprint=1");
});
