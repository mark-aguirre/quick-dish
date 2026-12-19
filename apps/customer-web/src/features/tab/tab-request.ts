import { z } from "zod";
import type { components } from "@quickdish/api-client";
import { CLIENT_REQUEST_ID_PATTERN } from "../checkout/checkout-request";

export type CreateSplitRequest = components["schemas"]["CreateSplitRequest"];
export type TabSplitAssignment = components["schemas"]["TabSplitAssignment"];
export type TabShareClaimRequest = components["schemas"]["TabShareClaimRequest"];

/** The contract's limits, repeated so the browser can explain a refusal before the server has to. */
export const MIN_EVEN_SHARES = 2;
export const MAX_EVEN_SHARES = 20;
export const MAX_ASSIGNMENTS = 200;

const uuid = z.string().regex(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i);
const evidence = (max: number) => z.string().trim().min(1).max(max).refine((value) => !/[\u0000-\u001f\u007f]/.test(value));

const assignmentSchema = z.strictObject({
  roundPublicId: uuid,
  orderItemId: uuid,
  quantity: z.number().int().min(1).max(99),
  shareIndex: z.number().int().min(0).max(MAX_EVEN_SHARES - 1),
});

/**
 * The claimant's acknowledgement of the privacy notice, in the same shape the checkout body carries it. A
 * share is claimed on the diner's own device, so the tick is theirs and the version is the one their page
 * displayed.
 */
const consentSchema = z.strictObject({
  noticeVersion: z.string().min(1).max(40).regex(/^[A-Z0-9_.]+$/),
  acknowledged: z.literal(true),
});

const claimSchema = z.strictObject({
  shareIndex: z.number().int().min(0).max(MAX_EVEN_SHARES - 1),
  type: z.enum(["SENIOR_CITIZEN", "PWD"]),
  preference: z.enum(["BEST", "STATUTORY", "MERCHANT"]).optional(),
  consent: consentSchema,
  customerName: evidence(120),
  idType: evidence(40),
  idReference: evidence(40),
});

/**
 * The browser-to-BFF split body. It is strict: an amount, a total or any other field is rejected rather than
 * ignored, because every figure on this path is the server's. `shareCount` belongs to an even split only;
 * `assignments` is required by a split by item, optional for a split by seat and refused for the other two,
 * which is the same rule the contract states.
 */
export const createSplitRequestSchema: z.ZodType<CreateSplitRequest> = z
  .strictObject({
    clientRequestId: z.string().regex(CLIENT_REQUEST_ID_PATTERN),
    mode: z.enum(["FULL", "EVEN", "ITEMS", "SEATS"]),
    shareCount: z.number().int().min(MIN_EVEN_SHARES).max(MAX_EVEN_SHARES).optional(),
    assignments: z.array(assignmentSchema).min(1).max(MAX_ASSIGNMENTS).optional(),
    statutoryClaim: claimSchema.optional(),
  })
  .refine((body) => (body.mode === "EVEN") === (body.shareCount !== undefined))
  // Assignments belong to the two modes that name units, and a seat split that names none is derived from each
  // round's own chair, which is the common case and what the diner's sheet sends.
  .refine((body) => (body.assignments === undefined) || body.mode === "ITEMS" || body.mode === "SEATS")
  .refine((body) => body.mode !== "ITEMS" || body.assignments !== undefined);

/** The body of a round: the tab it joins, and the ordinary order the kitchen will cook. */
export const roundRequestSchema = z.strictObject({
  tabId: uuid,
  order: z.unknown(),
});
