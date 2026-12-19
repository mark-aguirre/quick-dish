import type { components } from "@quickdish/api-client";
import { z } from "zod";
import { claimEvidenceStateSchema, privacyDpoContactSchema } from "../shared/admin-schemas";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const uuid = z.string().regex(UUID);
const pageFields = { page: z.number().int().min(0), size: z.number().int().min(1), totalElements: z.number().int().min(0), totalPages: z.number().int().min(0) };

const subjectKind = z.enum(["DINER", "STAFF"]);
const requestKind = z.enum(["ACCESS", "CORRECTION", "DELETION"]);
const channel = z.enum(["IN_PERSON", "EMAIL", "PHONE", "LETTER"]);
const state = z.enum(["RECEIVED", "IDENTITY_VERIFIED", "FULFILLED", "REFUSED", "WITHDRAWN"]);
const verificationMethod = z.enum(["ID_PRESENTED", "ID_ON_FILE_MATCHED", "STAFF_ACCOUNT_AUTHENTICATED"]);
const reasonCode = z.enum(["STATUTORY_RETENTION", "IDENTITY_UNVERIFIED", "WITHDRAWN_BY_REQUESTER", "NOT_THE_DATA_SUBJECT", "NO_RECORDS_HELD", "MANIFESTLY_UNFOUNDED"]);
const fulfilmentAction = z.enum(["DINER_ACCESS_PACK", "DINER_NAME_CORRECTION", "DINER_ID_REFERENCE_ANNOTATION", "DINER_EVIDENCE_PURGE", "STAFF_ACCESS_PACK", "STAFF_ERASURE"]);
const claimType = z.enum(["SENIOR_CITIZEN", "PWD"]);
const claimStatus = z.enum(["PENDING", "VERIFIED", "REJECTED", "CANCELLED"]);

/**
 * One request in the register. Every field the contract declares is named here, because Zod drops what it does
 * not know and a dropped due date or state would read as a request nobody has to answer on the one screen
 * whose job is to prove it was answered.
 */
export const dataSubjectRequestSchema: z.ZodType<components["schemas"]["DataSubjectRequest"]> = z.object({
  id: uuid,
  subjectKind,
  requestKind,
  channel,
  state,
  requesterName: z.string().max(120),
  requesterContactMasked: z.string().max(64).nullable(),
  contactPurgedAt: z.string().nullable(),
  subjectUserId: uuid.nullable(),
  receivedBy: uuid,
  receivedAt: z.string(),
  dueAt: z.string(),
  closedAt: z.string().nullable(),
  reasonCode: reasonCode.nullable(),
  eligibleAt: z.string().nullable(),
  overdue: z.boolean(),
});

const linkedClaimSchema: z.ZodType<components["schemas"]["DsrLinkedClaim"]> = z.object({
  claimId: uuid,
  type: claimType,
  status: claimStatus,
  idType: z.string().max(40),
  idReferenceMasked: z.string().max(40),
  submittedAt: z.string(),
  decidedAt: z.string().nullable(),
  evidenceState: claimEvidenceStateSchema,
  evidencePurgedAt: z.string().nullable(),
  evidenceEligibleAt: z.string().nullable(),
});

export const dataSubjectRequestDetailSchema: z.ZodType<components["schemas"]["DataSubjectRequestDetail"]> = z.object({
  id: uuid,
  subjectKind,
  requestKind,
  channel,
  state,
  requesterName: z.string().max(120),
  requesterContactMasked: z.string().max(64).nullable(),
  contactPurgedAt: z.string().nullable(),
  subjectUserId: uuid.nullable(),
  receivedBy: uuid,
  receivedAt: z.string(),
  dueAt: z.string(),
  closedAt: z.string().nullable(),
  reasonCode: reasonCode.nullable(),
  eligibleAt: z.string().nullable(),
  overdue: z.boolean(),
  verificationMethod: verificationMethod.nullable(),
  verifiedBy: uuid.nullable(),
  verifiedAt: z.string().nullable(),
  closedBy: uuid.nullable(),
  note: z.string().max(1000).nullable(),
  fulfilmentAction: fulfilmentAction.nullable(),
  linkedClaims: z.array(linkedClaimSchema).max(50),
});

export const dataSubjectRequestPageSchema: z.ZodType<components["schemas"]["DataSubjectRequestPage"]> = z.object({
  items: z.array(dataSubjectRequestSchema),
  ...pageFields,
});

export const claimSearchPageSchema: z.ZodType<components["schemas"]["ClaimSearchPage"]> = z.object({
  items: z.array(z.object({
    claimId: uuid,
    type: claimType,
    status: claimStatus,
    idType: z.string().max(40),
    idReferenceMasked: z.string().max(40),
    submittedAt: z.string(),
    evidenceState: claimEvidenceStateSchema,
    orderNumber: z.string().max(40).nullable(),
    shareDocumentNumber: z.string().max(40).nullable(),
  })),
  ...pageFields,
});

const consentRecordSchema: z.ZodType<components["schemas"]["ClaimConsentRecord"]> = z.object({
  noticeVersion: z.string().max(40),
  acknowledged: z.boolean(),
  channel: z.enum(["DINER_DEVICE", "COUNTER_STAFF", "LEGACY_PRE_CONSENT"]),
  givenAt: z.string(),
  recordedBy: uuid.nullable(),
  withdrawnAt: z.string().nullable(),
});

/**
 * The access pack. It is the only payload in the product that carries a decrypted name and a full
 * identification number, it is never stored or cached, and it is rendered for the browser's own print dialog.
 */
export const subjectAccessPackSchema: z.ZodType<components["schemas"]["SubjectAccessPack"]> = z.object({
  requestId: uuid,
  subjectKind,
  requesterName: z.string().max(120),
  generatedAt: z.string(),
  claimEvidenceRetentionDays: z.number().int().min(1),
  claims: z.array(z.object({
    claimId: uuid,
    type: claimType,
    status: claimStatus,
    idType: z.string().max(40),
    idReferenceMasked: z.string().max(40),
    customerName: z.string().max(120).nullable(),
    idReference: z.string().max(100).nullable(),
    evidenceState: claimEvidenceStateSchema,
    evidencePurgedAt: z.string().nullable(),
    submittedAt: z.string(),
    decidedAt: z.string().nullable(),
    decidedBy: uuid.nullable(),
    rejectionReason: z.string().max(280).nullable(),
    consent: consentRecordSchema.nullable(),
    discountCentavos: z.number().int().min(0),
    payableCentavos: z.number().int().min(0),
    currency: z.literal("PHP"),
  })).max(50),
  staff: z.object({
    staffId: uuid,
    displayName: z.string().max(200),
    email: z.string().max(254),
    status: z.enum(["INVITED", "ACTIVE", "DEACTIVATED"]),
    roles: z.array(z.enum(["ADMIN", "MANAGER", "CASHIER", "KITCHEN"])),
    createdAt: z.string(),
    deactivatedAt: z.string().nullable(),
    roleHistory: z.array(z.object({
      action: z.string().max(40),
      previousRoles: z.array(z.enum(["ADMIN", "MANAGER", "CASHIER", "KITCHEN"])).nullable(),
      newRoles: z.array(z.enum(["ADMIN", "MANAGER", "CASHIER", "KITCHEN"])).nullable(),
      changedAt: z.string(),
    })),
    auditSummary: z.array(z.object({
      category: z.enum(["MENU", "MONEY", "SETTINGS", "STAFF", "SHIFT", "PRIVACY"]),
      rowCount: z.number().int().min(0),
      earliestAt: z.string(),
      latestAt: z.string(),
    })),
  }).nullable(),
});

const noticeSectionSchema: z.ZodType<components["schemas"]["PrivacyNoticeSection"]> = z.object({
  heading: z.string().max(120),
  paragraphs: z.array(z.string().max(2000)),
});

export const privacyNoticeDocumentSchema: z.ZodType<components["schemas"]["PrivacyNoticeDocument"]> = z.object({
  noticeVersion: z.string().max(40),
  publishedVersion: z.string().max(40).nullable(),
  publishedAt: z.string().nullable(),
  publishedBy: uuid.nullable(),
  dpoContactPresent: z.boolean(),
  controllerName: z.string().max(200),
  retentionYears: z.number().int().min(1),
  dpo: privacyDpoContactSchema.nullable(),
  sections: z.array(noticeSectionSchema),
});

export const privacyNoticeStateSchema: z.ZodType<components["schemas"]["PrivacyNoticeState"]> = z.object({
  noticeVersion: z.string().max(40),
  publishedVersion: z.string().max(40).nullable(),
  publishedAt: z.string().nullable(),
  publishedBy: uuid.nullable(),
  dpoContactPresent: z.boolean(),
});
