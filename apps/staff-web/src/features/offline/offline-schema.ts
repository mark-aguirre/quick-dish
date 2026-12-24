import { z } from "zod";
import type { CatalogSnapshot, OfflineConflict, OfflineSyncResult } from "./offline-view";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const uuid = z.string().regex(UUID);

const commandKind = z.enum(["COLLECT_ORDER_CASH", "COLLECT_SHARE_CASH", "RECORD_DRAWER_MOVEMENT", "HOLD_CART"]);
const conflictCode = z.enum([
  "STOCK_UNAVAILABLE",
  "PROMOTION_LAPSED",
  "CLAIM_NEEDS_VERIFICATION",
  "RECEIPT_ALREADY_ISSUED",
  "SHIFT_CLOSED_ELSEWHERE",
  "SNAPSHOT_UNKNOWN",
  "SNAPSHOT_RETIRED",
  "SUBJECT_ALREADY_SETTLED",
]);

/**
 * The offline documents as the contract defines them, field for field. Unknown fields are dropped, so a field the
 * server adds and this schema does not name never reaches a screen. The snapshot's signature is deliberately
 * absent from the contract itself: it is the server's own and is checked by the server alone.
 */
export const catalogSnapshotSchema: z.ZodType<CatalogSnapshot> = z.object({
  version: z.number().int().min(1),
  digest: z.string().regex(/^[0-9a-f]{64}$/),
  issuedAt: z.string().max(64),
  document: z.record(z.string(), z.unknown()),
});

export const offlineSyncResultSchema: z.ZodType<OfflineSyncResult> = z.object({
  appliedCount: z.number().int().min(0),
  rejectedCount: z.number().int().min(0),
  results: z.array(z.object({
    id: uuid,
    state: z.enum(["QUEUED", "APPLIED", "REJECTED"]),
    conflictCode: conflictCode.nullable(),
    appliedAt: z.string().max(64).nullable(),
  })),
  unsyncedCount: z.number().int().min(0),
});

export const offlineConflictSchema: z.ZodType<OfflineConflict> = z.object({
  id: uuid,
  registerId: uuid,
  registerName: z.string().max(60),
  kind: commandKind,
  conflictCode,
  occurredAt: z.string().max(64),
  createdAt: z.string().max(64),
  summary: z.string().max(280),
});

export const offlineConflictPageSchema = z.object({
  items: z.array(offlineConflictSchema),
  page: z.number().int().min(0),
  size: z.number().int().min(1).max(100),
  totalElements: z.number().int().min(0),
  totalPages: z.number().int().min(0),
});
