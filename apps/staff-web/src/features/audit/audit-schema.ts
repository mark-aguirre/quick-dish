import type { components } from "@quickdish/api-client";
import { z } from "zod";
import { AUDIT_EVENT_LABELS, CATEGORIES } from "./audit-view";
import type { AuditCategory, AuditEventName } from "./audit-view";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const uuid = z.string().regex(UUID);
const staffRoleName = z.enum(["ADMIN", "MANAGER", "CASHIER", "KITCHEN"]);

// The names the labels cover are the names this console accepts, so the two can never drift: an event the
// contract adds without a label is a build failure in audit-view.ts, not an unreadable row here.
const eventNames = Object.keys(AUDIT_EVENT_LABELS) as [AuditEventName, ...AuditEventName[]];
export const auditEventNameSchema: z.ZodType<AuditEventName> = z.enum(eventNames);
export const auditCategorySchema: z.ZodType<AuditCategory> = z.enum(CATEGORIES as unknown as [AuditCategory, ...AuditCategory[]]);

const auditActorSchema: z.ZodType<components["schemas"]["AuditActor"]> = z.object({
  id: uuid,
  displayName: z.string().max(200),
  roles: z.array(staffRoleName).max(4),
});

const auditOverrideApprovalSchema: z.ZodType<components["schemas"]["AuditOverrideApproval"]> = z.object({
  grantId: uuid,
  managerId: uuid,
  managerDisplayName: z.string().max(200),
});

/**
 * One recorded act. Every field the contract declares is named here, because Zod drops what it does not know and
 * a dropped actor or subject would read as "nobody did this to nothing" on the one screen whose job is to say
 * who did what. `details` is free-form by contract and is rendered key by key, never interpreted.
 */
export const auditEventSchema: z.ZodType<components["schemas"]["AuditEvent"]> = z.object({
  id: uuid,
  occurredAt: z.string(),
  event: auditEventNameSchema,
  category: auditCategorySchema,
  source: z.enum(["STAFF_CONSOLE", "SYSTEM", "INTERNAL_API"]),
  actor: auditActorSchema.nullable(),
  subjectType: z.string().max(32),
  subjectId: uuid.nullable(),
  subjectLabel: z.string().max(120).nullable(),
  details: z.record(z.string(), z.unknown()),
  overrideApprovedBy: auditOverrideApprovalSchema.nullable(),
  requestId: z.string().max(64).nullable(),
});

export const auditEventPageSchema: z.ZodType<components["schemas"]["AuditEventPage"]> = z.object({
  items: z.array(auditEventSchema),
  page: z.number().int().min(0),
  size: z.number().int().min(1).max(100),
  totalElements: z.number().int().min(0),
  totalPages: z.number().int().min(0),
});
