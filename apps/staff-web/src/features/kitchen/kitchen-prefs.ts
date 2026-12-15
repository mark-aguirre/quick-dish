import { z } from "zod";

/**
 * Per-device kitchen preferences. These are facts about the tablet, not about the restaurant: the screen by
 * the fryer wants sound and the office laptop does not, so they live in localStorage under one versioned key
 * and never reach the server. Anything malformed falls back to the defaults rather than throwing, because a
 * kitchen screen must still open on a device whose storage is full, private or written by an older build.
 */

export const PAPER_SIZES = ["58mm", "80mm", "a4"] as const;
export type PaperSize = (typeof PAPER_SIZES)[number];

/** The board's station filter: every station, the restaurant's default station, or one station's id. */
export const ALL_STATIONS = "all";
export const DEFAULT_STATION = "default";
export type StationFilter = string;

const prefsSchema = z.object({
  sound: z.boolean(),
  volume: z.number().min(0).max(1),
  autoPrint: z.boolean(),
  paper: z.enum(PAPER_SIZES),
  /** `all`, `default`, or a station id. A station that no longer exists reads back as `all`. */
  stationId: z.string(),
});

export type KitchenPrefs = z.infer<typeof prefsSchema>;

export const DEFAULT_PREFS: KitchenPrefs = {
  sound: false,
  volume: 0.6,
  autoPrint: false,
  paper: "80mm",
  stationId: ALL_STATIONS,
};

const PREFS_KEY = "qd.kitchen.prefs.v1";
const PRINTED_KEY = "qd.kitchen.printed.v1";

/** How many printed order ids one device remembers, newest last. */
export const PRINTED_LIMIT = 200;

function storage(): Storage | null {
  try {
    return window.localStorage;
  } catch {
    return null;
  }
}

export function readPrefs(): KitchenPrefs {
  const raw = storage()?.getItem(PREFS_KEY);
  if (!raw) return DEFAULT_PREFS;
  try {
    const parsed = prefsSchema.safeParse(JSON.parse(raw));
    return parsed.success ? parsed.data : DEFAULT_PREFS;
  } catch {
    return DEFAULT_PREFS;
  }
}

/**
 * The preferences as one external store, so a screen reads them through `useSyncExternalStore` instead of
 * copying them into state inside an effect. The snapshot is cached because `useSyncExternalStore` compares it
 * by identity, and a private-mode device that cannot write keeps the change in that cache for the session.
 */
let snapshot: KitchenPrefs | undefined;
const listeners = new Set<() => void>();

export function subscribePrefs(listener: () => void): () => void {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

export function prefsSnapshot(): KitchenPrefs {
  snapshot ??= readPrefs();
  return snapshot;
}

/** What the server renders: a device's preferences are unknowable there, so it renders the defaults. */
export function serverPrefsSnapshot(): KitchenPrefs {
  return DEFAULT_PREFS;
}

/** Merges a change into the stored preferences and answers the preferences that are now in force. */
export function writePrefs(change: Partial<KitchenPrefs>): KitchenPrefs {
  const next = { ...prefsSnapshot(), ...change };
  snapshot = next;
  try {
    storage()?.setItem(PREFS_KEY, JSON.stringify(next));
  } catch {
    // A full or read-only store keeps the change for this session only; nothing here is worth an error state.
  }
  listeners.forEach((listener) => listener());
  return next;
}

/** Forgets the cached snapshot, so the next read goes back to storage. Tests use this between cases. */
export function resetPrefsCache(): void {
  snapshot = undefined;
}

const printedSchema = z.array(z.string());

export function readPrintedIds(): string[] {
  const raw = storage()?.getItem(PRINTED_KEY);
  if (!raw) return [];
  try {
    const parsed = printedSchema.safeParse(JSON.parse(raw));
    return parsed.success ? parsed.data : [];
  } catch {
    return [];
  }
}

export function hasPrinted(orderId: string, printed: readonly string[] = readPrintedIds()): boolean {
  return printed.includes(orderId);
}

/** Records a printed ticket, oldest entries first out of the list. */
export function recordPrinted(orderId: string): void {
  const printed = readPrintedIds().filter((id) => id !== orderId);
  printed.push(orderId);
  try {
    storage()?.setItem(PRINTED_KEY, JSON.stringify(printed.slice(-PRINTED_LIMIT)));
  } catch {
    // Same trade as writePrefs: a ticket still prints when the device cannot remember that it did.
  }
}

/** The ticket URL one order prints under, for the board's current station and this device's paper. */
export function ticketHref(
  orderId: string,
  options: { station?: StationFilter; paper?: PaperSize; autoPrint?: boolean } = {},
): string {
  const params = new URLSearchParams({
    station: options.station ?? ALL_STATIONS,
    paper: options.paper ?? DEFAULT_PREFS.paper,
  });
  if (options.autoPrint) params.set("autoprint", "1");
  return `/kitchen/tickets/${orderId}?${params.toString()}`;
}
