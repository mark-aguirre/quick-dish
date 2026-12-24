"use client";

import type { KeptCart } from "../order-entry/order-entry-view";
import type { CatalogSnapshot, OfflineCommandKind } from "./offline-view";

/**
 * Everything this terminal must not lose when the network, the tab or the device goes away: the cart being keyed,
 * the cash acts waiting to be replayed, the signed catalog they were priced against, and which drawer the terminal
 * is working.
 *
 * <p>It is IndexedDB rather than `sessionStorage`, which is the upgrade a durable cart needs: a crashed tab, a
 * killed browser or a terminal that went to sleep keeps the sale, and a queued act survives all three — an act
 * the cashier confirmed and the customer paid for in cash must not depend on one tab staying alive.
 *
 * <p>It still holds no part of a customer's identification. A Senior Citizen or PWD claim is carried by reference
 * only, exactly as the server-side held cart carries it, so no name or ID number is written to this device.
 *
 * <p>Every call answers rather than throws. A browser with IndexedDB blocked, a private window or a quota that is
 * full is a terminal that keeps selling on screen; losing the sale to a storage failure would be worse than
 * losing the storage.
 */

export const OFFLINE_DB_NAME = "quickdish.offline";
export const OFFLINE_DB_VERSION = 1;

const CARTS = "carts";
const COMMANDS = "commands";
const TERMINAL = "terminal";
/** The one row of {@link TERMINAL}: this terminal's catalog and drawer. */
const TERMINAL_KEY = "current";

/** One cash act the cashier confirmed while the terminal could not reach the API. */
export interface QueuedCommand {
  /** The key this terminal generated when the cashier confirmed the act, kept through every retry. */
  id: string;
  kind: OfflineCommandKind;
  registerId: string;
  snapshotVersion: number;
  /** What the act asked for, as this terminal recorded it. The server re-prices it before anything is written. */
  payload: Record<string, unknown>;
  /** When the cashier confirmed it, by this terminal's clock. */
  occurredAt: string;
}

/** What this terminal remembers about itself, so an offline act can still name a catalog and a drawer. */
export interface TerminalMemory {
  snapshot?: CatalogSnapshot;
  registerId?: string;
}

interface TerminalRow extends TerminalMemory {
  key: string;
}

interface CartRow {
  key: string;
  cart: KeptCart;
}

function database(): Promise<IDBDatabase | undefined> {
  if (typeof indexedDB === "undefined") return Promise.resolve(undefined);
  return new Promise((resolve) => {
    let request: IDBOpenDBRequest;
    try {
      request = indexedDB.open(OFFLINE_DB_NAME, OFFLINE_DB_VERSION);
    } catch {
      resolve(undefined);
      return;
    }
    request.onupgradeneeded = () => {
      const db = request.result;
      if (!db.objectStoreNames.contains(CARTS)) db.createObjectStore(CARTS, { keyPath: "key" });
      if (!db.objectStoreNames.contains(COMMANDS)) db.createObjectStore(COMMANDS, { keyPath: "id" });
      if (!db.objectStoreNames.contains(TERMINAL)) db.createObjectStore(TERMINAL, { keyPath: "key" });
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => resolve(undefined);
    request.onblocked = () => resolve(undefined);
  });
}

async function run<T>(store: string, mode: IDBTransactionMode, work: (store: IDBObjectStore) => IDBRequest<T>): Promise<T | undefined> {
  const db = await database();
  if (!db) return undefined;
  return new Promise((resolve) => {
    try {
      const transaction = db.transaction(store, mode);
      const request = work(transaction.objectStore(store));
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => resolve(undefined);
      transaction.onabort = () => resolve(undefined);
    } catch {
      resolve(undefined);
    } finally {
      // The handle is closed once this transaction has been scheduled; a later call opens it again, which is
      // cheap and keeps a long-lived connection from blocking a version upgrade.
      db.close();
    }
  });
}

// ------------------------------------------------------------------------------------------- the cart

/** Keeps the cart being keyed, or drops the row when there is nothing left to keep. */
export async function putCart(key: string, cart: KeptCart): Promise<void> {
  if (cart.lines.length === 0) {
    await clearCart(key);
    return;
  }
  await run<IDBValidKey>(CARTS, "readwrite", (store) => store.put({ key, cart } satisfies CartRow));
}

/** The cart this terminal last kept under that key, or undefined when there is none to restore. */
export async function readCart(key: string): Promise<KeptCart | undefined> {
  const row = await run<CartRow | undefined>(CARTS, "readonly", (store) => store.get(key) as IDBRequest<CartRow | undefined>);
  return row?.cart;
}

export async function clearCart(key: string): Promise<void> {
  await run<undefined>(CARTS, "readwrite", (store) => store.delete(key) as IDBRequest<undefined>);
}

// --------------------------------------------------------------------------------------- the queue

/**
 * Puts one confirmed act in the queue. Writing it with the id the terminal already generated means a second write
 * of the same act replaces the first rather than queueing it twice.
 */
export async function enqueueCommand(command: QueuedCommand): Promise<void> {
  await run<IDBValidKey>(COMMANDS, "readwrite", (store) => store.put(command));
}

/** Everything still waiting to be replayed, oldest first, which is the order a drawer took the money in. */
export async function listQueuedCommands(registerId?: string): Promise<QueuedCommand[]> {
  const rows = await run<QueuedCommand[]>(COMMANDS, "readonly", (store) => store.getAll() as IDBRequest<QueuedCommand[]>);
  const queued = rows ?? [];
  const mine = registerId === undefined ? queued : queued.filter((command) => command.registerId === registerId);
  return [...mine].sort((left, right) => left.occurredAt.localeCompare(right.occurredAt));
}

/** How many acts are waiting, which is the count the console shell shows. */
export async function countQueuedCommands(): Promise<number> {
  const count = await run<number>(COMMANDS, "readonly", (store) => store.count());
  return count ?? 0;
}

/**
 * Drops the acts the server has settled, applied and refused alike. A refused one is kept by the server with its
 * conflict code, so dropping it here loses nothing: the manager reviews it on the conflicts screen.
 */
export async function forgetCommands(ids: readonly string[]): Promise<void> {
  for (const id of ids) {
    await run<undefined>(COMMANDS, "readwrite", (store) => store.delete(id) as IDBRequest<undefined>);
  }
}

// ------------------------------------------------------------------------------------ this terminal

/** Remembers the catalog and the drawer, so an act queued during an outage can still name both. */
export async function rememberTerminal(memory: TerminalMemory): Promise<void> {
  const current = await readTerminal();
  await run<IDBValidKey>(TERMINAL, "readwrite", (store) => store.put({
    key: TERMINAL_KEY,
    snapshot: memory.snapshot ?? current.snapshot,
    registerId: memory.registerId ?? current.registerId,
  } satisfies TerminalRow));
}

export async function readTerminal(): Promise<TerminalMemory> {
  const row = await run<TerminalRow | undefined>(TERMINAL, "readonly", (store) => store.get(TERMINAL_KEY) as IDBRequest<TerminalRow | undefined>);
  return { snapshot: row?.snapshot, registerId: row?.registerId };
}
