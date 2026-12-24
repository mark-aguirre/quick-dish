"use client";

import { adminRequest } from "../shared/admin-api";
import { catalogSnapshotSchema, offlineSyncResultSchema } from "./offline-schema";
import { forgetCommands, listQueuedCommands, rememberTerminal } from "./offline-store";
import type { QueuedCommand } from "./offline-store";
import type { CatalogSnapshot, OfflineSyncResult } from "./offline-view";

/**
 * Replaying what this terminal took while it could not reach the API.
 *
 * <p>A retry is safe by construction. Each act carries the id this terminal generated when the cashier confirmed
 * it, which is the server's idempotency key for it: the same batch may be sent as often as anyone likes and is
 * applied at most once, so "press Sync again" is always a correct instruction. Nothing is dropped from this
 * device until the server has said what happened to it, and an act the server left `QUEUED` — one it cannot
 * settle without a manager — stays here and keeps holding the shift close.
 */

/** How many acts one request carries, which is the contract's own cap as well. */
export const OFFLINE_SYNC_BATCH = 100;

export interface SyncOutcome {
  appliedCount: number;
  rejectedCount: number;
  /** How many acts this register still has queued on the server after the batch. */
  unsyncedCount: number;
}

/** The signed catalog this terminal may trade from, remembered for the outage it is fetched against. */
export async function fetchCatalogSnapshot(signal?: AbortSignal): Promise<CatalogSnapshot> {
  const snapshot = await adminRequest("/api/offline/catalog-snapshot", catalogSnapshotSchema, { signal });
  await rememberTerminal({ snapshot });
  return snapshot;
}

/**
 * Sends one batch of queued acts for one register and forgets the ones the server settled.
 *
 * @returns what the server did, or undefined when there was nothing queued for this register
 */
export async function syncQueuedCommands(registerId: string, snapshotVersion: number): Promise<SyncOutcome | undefined> {
  const queued = await listQueuedCommands(registerId);
  if (queued.length === 0) return undefined;
  const batch = queued.slice(0, OFFLINE_SYNC_BATCH);
  const result: OfflineSyncResult = await adminRequest("/api/offline/commands", offlineSyncResultSchema, {
    method: "POST",
    body: JSON.stringify({
      clientRequestId: crypto.randomUUID(),
      registerId,
      snapshotVersion,
      commands: batch.map(submission),
    }),
  });
  // Only what the server decided leaves this device. An act it left queued is retried on the next sync, with the
  // same id, so it can still only ever be applied once.
  const settled = result.results.filter((answer) => answer.state !== "QUEUED").map((answer) => answer.id);
  await forgetCommands(settled);
  return {
    appliedCount: result.appliedCount,
    rejectedCount: result.rejectedCount,
    unsyncedCount: result.unsyncedCount,
  };
}

/** One queued act in the shape the sync route takes. The payload is sent exactly as the till recorded it. */
function submission(command: QueuedCommand) {
  return {
    id: command.id,
    kind: command.kind,
    snapshotVersion: command.snapshotVersion,
    payload: command.payload,
    occurredAt: command.occurredAt,
  };
}
