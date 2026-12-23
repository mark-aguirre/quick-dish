import type { components } from "@quickdish/api-client";
import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";

export type DataSubjectKind = components["schemas"]["DataSubjectKind"];
export type DataSubjectRequestKind = components["schemas"]["DataSubjectRequestKind"];
export type DataSubjectRequestChannel = components["schemas"]["DataSubjectRequestChannel"];
export type DataSubjectRequestState = components["schemas"]["DataSubjectRequestState"];
export type DataSubjectRequestReasonCode = components["schemas"]["DataSubjectRequestReasonCode"];
export type IdentityVerificationMethod = components["schemas"]["IdentityVerificationMethod"];
export type DataSubjectFulfilmentAction = components["schemas"]["DataSubjectFulfilmentAction"];
export type DataSubjectRequest = components["schemas"]["DataSubjectRequest"];
export type DataSubjectRequestDetail = components["schemas"]["DataSubjectRequestDetail"];
export type DataSubjectRequestPage = components["schemas"]["DataSubjectRequestPage"];
export type DsrLinkedClaim = components["schemas"]["DsrLinkedClaim"];
export type ClaimSearchResult = components["schemas"]["ClaimSearchResult"];
export type ClaimSearchPage = components["schemas"]["ClaimSearchPage"];
export type SubjectAccessPack = components["schemas"]["SubjectAccessPack"];
export type PrivacyNoticeDocument = components["schemas"]["PrivacyNoticeDocument"];

/** The service level QuickDish states on the intake form. It is not a statutory deadline. */
export const SERVICE_LEVEL_DAYS = 15;
/** The contract's own cap on the claim search window, repeated so this screen refuses what the API would. */
export const MAX_SEARCH_DAYS = 366;
export const MAX_REQUESTER_NAME_LENGTH = 120;
export const MAX_CONTACT_LENGTH = 254;
export const MAX_NOTE_LENGTH = 1000;
export const MAX_MASKED_REFERENCE_LENGTH = 32;

export const SUBJECT_KIND_LABELS: Readonly<Record<DataSubjectKind, string>> = {
  DINER: "Diner",
  STAFF: "Team member",
};

export const REQUEST_KIND_LABELS: Readonly<Record<DataSubjectRequestKind, string>> = {
  ACCESS: "Tell me what you hold",
  CORRECTION: "Correct what you hold",
  DELETION: "Delete what you hold",
};

export const CHANNEL_LABELS: Readonly<Record<DataSubjectRequestChannel, string>> = {
  IN_PERSON: "In person",
  EMAIL: "Email",
  PHONE: "Phone",
  LETTER: "Letter",
};

/**
 * Where a request is. `WITHDRAWN` is stored as its own state and audited as a refusal with the reason
 * "withdrawn by requester", so the register reads the way the person who closed it meant it.
 */
export const STATE_LABELS: Readonly<Record<DataSubjectRequestState, string>> = {
  RECEIVED: "Received",
  IDENTITY_VERIFIED: "Identity verified",
  FULFILLED: "Fulfilled",
  REFUSED: "Refused",
  WITHDRAWN: "Withdrawn",
};

export const VERIFICATION_LABELS: Readonly<Record<IdentityVerificationMethod, string>> = {
  ID_PRESENTED: "Card shown at the counter",
  ID_ON_FILE_MATCHED: "Card matched against the claim on file",
  STAFF_ACCOUNT_AUTHENTICATED: "Signed in to their own staff account",
};

export const REASON_LABELS: Readonly<Record<DataSubjectRequestReasonCode, string>> = {
  STATUTORY_RETENTION: "Tax law still requires the records",
  IDENTITY_UNVERIFIED: "The requester could not be identified",
  WITHDRAWN_BY_REQUESTER: "Withdrawn by the requester",
  NOT_THE_DATA_SUBJECT: "Not the person the records are about",
  NO_RECORDS_HELD: "No records are held about them",
  MANIFESTLY_UNFOUNDED: "Manifestly unfounded or excessive",
};

/** The reasons a person chooses when refusing. A withdrawal is its own action, so it is not one of them. */
export const REFUSAL_REASONS: readonly DataSubjectRequestReasonCode[] = [
  "STATUTORY_RETENTION",
  "IDENTITY_UNVERIFIED",
  "NOT_THE_DATA_SUBJECT",
  "NO_RECORDS_HELD",
  "MANIFESTLY_UNFOUNDED",
];

export const FULFILMENT_LABELS: Readonly<Record<DataSubjectFulfilmentAction, string>> = {
  DINER_ACCESS_PACK: "Print the access pack",
  DINER_NAME_CORRECTION: "Correct the name on a claim",
  DINER_ID_REFERENCE_ANNOTATION: "Record a corrected ID number against a claim",
  DINER_EVIDENCE_PURGE: "Delete the claim evidence now",
  STAFF_ACCESS_PACK: "Print the team member's record",
  STAFF_ERASURE: "Erase the team member's name and email",
};

/** Which actions answer which kind of request, for which kind of subject. */
export function actionsFor(subjectKind: DataSubjectKind, requestKind: DataSubjectRequestKind): readonly DataSubjectFulfilmentAction[] {
  if (subjectKind === "STAFF") {
    return requestKind === "DELETION" ? ["STAFF_ERASURE"] : ["STAFF_ACCESS_PACK"];
  }
  if (requestKind === "ACCESS") return ["DINER_ACCESS_PACK"];
  if (requestKind === "CORRECTION") return ["DINER_NAME_CORRECTION", "DINER_ID_REFERENCE_ANNOTATION"];
  return ["DINER_EVIDENCE_PURGE"];
}

/** True for the two actions that apply to one linked claim and carry a corrected value. */
export function needsClaimAndValue(action: DataSubjectFulfilmentAction): boolean {
  return action === "DINER_NAME_CORRECTION" || action === "DINER_ID_REFERENCE_ANNOTATION";
}

/** Open requests come first, overdue before the rest, then by the date they are due. */
export function queueOrder(items: readonly DataSubjectRequest[]): DataSubjectRequest[] {
  const open = (request: DataSubjectRequest) => request.state === "RECEIVED" || request.state === "IDENTITY_VERIFIED";
  return [...items].sort((left, right) =>
    Number(open(right)) - Number(open(left))
    || Number(right.overdue) - Number(left.overdue)
    || left.dueAt.localeCompare(right.dueAt)
    || left.id.localeCompare(right.id));
}

/** The contract's own contact rule, so the form refuses what the API would: an email, or 7 to 20 digits. */
export function contactError(contact: string): string | undefined {
  const trimmed = contact.trim();
  if (trimmed === "") return "Enter where the answer should be sent.";
  if (trimmed.length > MAX_CONTACT_LENGTH) return `Keep the contact to ${MAX_CONTACT_LENGTH} characters.`;
  const email = /^[^\s@]+@[^\s@.]+(\.[^\s@.]+)+$/.test(trimmed);
  const phone = /^\+?[0-9]{7,20}$/.test(trimmed.replace(/[ -]/g, ""));
  return email || phone ? undefined : "Enter an email address, or a phone number of 7 to 20 digits.";
}

function controlCharacters(value: string): boolean {
  return /[\u0000-\u001f\u007f]/.test(value);
}

/** The first problem with a typed name, or undefined when it can be sent. */
export function requesterNameError(name: string): string | undefined {
  const trimmed = name.trim();
  if (trimmed === "") return "Enter the name the requester gave.";
  if (trimmed.length > MAX_REQUESTER_NAME_LENGTH) return `Keep the name to ${MAX_REQUESTER_NAME_LENGTH} characters.`;
  if (controlCharacters(trimmed)) return "The name must not contain control characters.";
  return undefined;
}

/** The first problem with a typed note, or undefined when it can be sent. */
export function noteError(note: string): string | undefined {
  const trimmed = note.trim();
  if (trimmed.length > MAX_NOTE_LENGTH) return `Keep the note to ${MAX_NOTE_LENGTH} characters.`;
  if (controlCharacters(trimmed)) return "The note must not contain control characters.";
  return undefined;
}

/** Whether a claim-search window is one the API will accept: both dates, in order, at most 366 days. */
export function isUsableSearchRange(from: string, to: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(from) || !/^\d{4}-\d{2}-\d{2}$/.test(to)) return false;
  const start = Date.parse(`${from}T00:00:00Z`);
  const end = Date.parse(`${to}T00:00:00Z`);
  if (Number.isNaN(start) || Number.isNaN(end) || end < start) return false;
  return (end - start) / 86_400_000 + 1 <= MAX_SEARCH_DAYS;
}

/** What an administrator reads when the register refuses a call. Backend wording is never shown. */
export function privacyRefusalSentence(code: string | undefined, status: number, isDemo = false): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "dsr-state-invalid":
      return "This request has already been answered. Record a new one instead.";
    case "dsr-identity-unverified":
      return "Verify who the requester is before answering the request.";
    case "dsr-not-purgeable":
      return "Tax law still requires these records. Refuse the deletion and name the date they go automatically.";
    case "staff-not-erasable":
      return "Only a deactivated team member can be erased, and never the last administrator.";
    case "privacy-notice-unpublished":
      return "Add a Data Protection Officer contact in Settings before publishing the notice.";
    default:
      break;
  }
  if (status === 400) return "Check the highlighted details and try again.";
  // The access pack is a GET, so a demo session reaches the API and is refused there for the evidence
  // permission it does not hold. Naming the demo is clearer than naming an account the visitor does not have.
  if (status === 403) return isDemo ? "The demo can't open an access pack." : "Your account can't handle data-subject requests.";
  if (status === 404) return "That request is no longer in the register.";
  if (status === 429) return "That's too many requests just now. Try again in a moment.";
  return "The privacy register could not be reached. Check the connection and try again.";
}
