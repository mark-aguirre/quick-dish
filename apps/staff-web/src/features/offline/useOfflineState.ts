"use client";

import { useCallback, useEffect, useState } from "react";
import { adminRequestOrNone } from "../shared/admin-api";
import { currentShiftViewSchema } from "../shift/shift-schema";
import { fetchCatalogSnapshot, syncQueuedCommands } from "./offline-queue";
import { countQueuedCommands, enqueueCommand, readTerminal, rememberTerminal } from "./offline-store";
import type { OfflineCommandKind } from "./offline-view";

/**
 * Whether this terminal can reach the API, which catalog it holds, and how much it still has to replay.
 *
 * <p>The three facts travel together because every screen that acts on one needs the others: a cash dialog has to
 * know it is offline, which catalog version to price against and which drawer the act belongs to, and the shell
 * has to show the count that is holding the day close.
 *
 * <p>Offline mode is entered on the browser's own answer, not on a failed request. A read that fails while the
 * browser still reports a connection is far more often an API having a bad minute than a terminal that has lost
 * the line, and queueing cash locally when the server could have taken it would be the worse mistake: a payment
 * QuickDish records itself is a payment nothing has confirmed. So a terminal queues only once
 * `navigator.onLine` says there is nothing to reach.
 */
export interface OfflineState {
  /** True while the API has answered. A screen refuses an online payment whenever this is false. */
  online: boolean;
  /** The catalog this terminal priced against, or undefined when it has never loaded one. */
  snapshotVersion?: number;
  /** The drawer this terminal is working, remembered so an offline act can still name it. */
  registerId?: string;
  /** How many acts are waiting on this device, which is the count the shell shows. */
  unsyncedCount: number;
  /** Whether the first read has finished, so a screen does not flash "offline" while it is still looking. */
  ready: boolean;
  /**
   * Queues one cash act and answers its id, or undefined when this terminal cannot queue — it has no drawer or no
   * stored catalog, and an act that names neither could never be replayed.
   */
  queue: (kind: OfflineCommandKind, payload: Record<string, unknown>) => Promise<string | undefined>;
  /** Replays whatever is queued. Safe to call as often as anyone likes: every act carries its own key. */
  sync: () => Promise<void>;
  /** Reads the catalog, the drawer and the count again. */
  refresh: () => void;
}

/** What the browser says about the network. A browser that cannot say is treated as connected. */
function browserOnline(): boolean {
  return typeof navigator === "undefined" || navigator.onLine !== false;
}

/**
 * @param loadsCatalog whether this caller is the one that fetches the signed catalog, reads which drawer the
 *        terminal is working and replays the queue on reconnection. Exactly one component per screen should: the
 *        console shell's banner does it, and every other caller reads what the shell remembered rather than
 *        asking the API the same two questions again.
 */
export function useOfflineState({ loadsCatalog = false }: { loadsCatalog?: boolean } = {}): OfflineState {
  const [online, setOnline] = useState(browserOnline);
  const [snapshotVersion, setSnapshotVersion] = useState<number>();
  const [registerId, setRegisterId] = useState<string>();
  const [unsyncedCount, setUnsyncedCount] = useState(0);
  const [ready, setReady] = useState(false);
  const [attempt, setAttempt] = useState(0);

  const refresh = useCallback(() => setAttempt((count) => count + 1), []);

  const sync = useCallback(async () => {
    const terminal = await readTerminal();
    const drawer = terminal.registerId;
    const version = terminal.snapshot?.version;
    if (drawer === undefined || version === undefined) return;
    try {
      await syncQueuedCommands(drawer, version);
    } catch {
      // A sync that could not be sent changes nothing: every act keeps its id and is sent again next time.
    }
    setUnsyncedCount(await countQueuedCommands());
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      void (async () => {
        // What this terminal remembered, read first, so an offline reload still knows its catalog and its drawer.
        const terminal = await readTerminal();
        if (controller.signal.aborted) return;
        setSnapshotVersion(terminal.snapshot?.version);
        setRegisterId(terminal.registerId);
        setUnsyncedCount(await countQueuedCommands());
        setOnline(browserOnline());
        if (loadsCatalog && browserOnline()) {
          try {
            const snapshot = await fetchCatalogSnapshot(controller.signal);
            const current = await adminRequestOrNone("/api/shifts/current", currentShiftViewSchema, { signal: controller.signal });
            if (controller.signal.aborted) return;
            const drawer = current?.shift.registerId;
            if (drawer) await rememberTerminal({ registerId: drawer });
            setSnapshotVersion(snapshot.version);
            if (drawer) setRegisterId(drawer);
            // Back on the network with work waiting: replay it without anyone pressing anything.
            await sync();
          } catch {
            // The catalog or the drawer could not be read. The terminal stays online — the server is who takes
            // cash whenever it can be reached — and keeps whatever it remembered for a real outage.
          }
        }
        if (!controller.signal.aborted) setReady(true);
      })();
    }, 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [attempt, loadsCatalog, sync]);

  // Losing the line puts the terminal in offline mode at once; getting it back reads the catalog, the drawer and
  // the queue again, which is also what replays whatever was taken while the line was down.
  useEffect(() => {
    const onOnline = () => { setOnline(true); refresh(); };
    const onOffline = () => setOnline(false);
    window.addEventListener("online", onOnline);
    window.addEventListener("offline", onOffline);
    return () => {
      window.removeEventListener("online", onOnline);
      window.removeEventListener("offline", onOffline);
    };
  }, [refresh]);

  const queue = useCallback(async (kind: OfflineCommandKind, payload: Record<string, unknown>) => {
    const terminal = await readTerminal();
    const drawer = terminal.registerId;
    const version = terminal.snapshot?.version;
    if (drawer === undefined || version === undefined) return undefined;
    const id = crypto.randomUUID();
    await enqueueCommand({
      id,
      kind,
      registerId: drawer,
      snapshotVersion: version,
      payload,
      occurredAt: new Date().toISOString(),
    });
    setUnsyncedCount(await countQueuedCommands());
    return id;
  }, []);

  return { online, snapshotVersion, registerId, unsyncedCount, ready, queue, sync, refresh };
}
