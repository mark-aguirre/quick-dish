import { describe, expect, it } from "vitest";

import {
  CHANNEL_LABELS,
  FULFILMENT_LABELS,
  MAX_CONTACT_LENGTH,
  MAX_NOTE_LENGTH,
  MAX_REQUESTER_NAME_LENGTH,
  MAX_SEARCH_DAYS,
  REASON_LABELS,
  REFUSAL_REASONS,
  REQUEST_KIND_LABELS,
  STATE_LABELS,
  SUBJECT_KIND_LABELS,
  VERIFICATION_LABELS,
  actionsFor,
  contactError,
  isUsableSearchRange,
  needsClaimAndValue,
  noteError,
  privacyRefusalSentence,
  queueOrder,
  requesterNameError,
  type DataSubjectRequest,
} from "./privacy-view";

function request(overrides: Partial<DataSubjectRequest> = {}): DataSubjectRequest {
  return {
    id: "11111111-1111-4111-8111-111111111111",
    subjectKind: "DINER",
    requestKind: "ACCESS",
    channel: "IN_PERSON",
    state: "RECEIVED",
    requesterName: "Maria Santos",
    requesterContactMasked: "m•••@example.test",
    contactPurgedAt: null,
    subjectUserId: null,
    receivedBy: "22222222-2222-4222-8222-222222222222",
    receivedAt: "2026-12-01T02:00:00Z",
    dueAt: "2026-12-16T02:00:00Z",
    closedAt: null,
    reasonCode: null,
    eligibleAt: null,
    overdue: false,
    ...overrides,
  } as DataSubjectRequest;
}

describe("which action answers which request", () => {
  it("offers a diner exactly one way to be told, corrected or deleted", () => {
    expect(actionsFor("DINER", "ACCESS")).toEqual(["DINER_ACCESS_PACK"]);
    expect(actionsFor("DINER", "CORRECTION")).toEqual([
      "DINER_NAME_CORRECTION",
      "DINER_ID_REFERENCE_ANNOTATION",
    ]);
    expect(actionsFor("DINER", "DELETION")).toEqual(["DINER_EVIDENCE_PURGE"]);
  });

  it("offers a team member their own record or its erasure and nothing of the diner's", () => {
    expect(actionsFor("STAFF", "ACCESS")).toEqual(["STAFF_ACCESS_PACK"]);
    expect(actionsFor("STAFF", "CORRECTION")).toEqual(["STAFF_ACCESS_PACK"]);
    expect(actionsFor("STAFF", "DELETION")).toEqual(["STAFF_ERASURE"]);
  });

  it("names a claim and a corrected value for the two corrections and for nothing else", () => {
    expect(needsClaimAndValue("DINER_NAME_CORRECTION")).toBe(true);
    expect(needsClaimAndValue("DINER_ID_REFERENCE_ANNOTATION")).toBe(true);
    expect(needsClaimAndValue("DINER_ACCESS_PACK")).toBe(false);
    expect(needsClaimAndValue("DINER_EVIDENCE_PURGE")).toBe(false);
    expect(needsClaimAndValue("STAFF_ERASURE")).toBe(false);
  });

  it("has a label for every action, state, reason, channel, kind and verification method", () => {
    for (const labels of [
      SUBJECT_KIND_LABELS,
      REQUEST_KIND_LABELS,
      CHANNEL_LABELS,
      STATE_LABELS,
      VERIFICATION_LABELS,
      REASON_LABELS,
      FULFILMENT_LABELS,
    ]) {
      for (const [key, label] of Object.entries(labels)) {
        expect(label, key).not.toBe("");
        expect(label, key).not.toMatch(/^[A-Z_]+$/);
      }
    }
  });

  it("does not offer withdrawal as a refusal reason, because withdrawing is its own act", () => {
    expect(REFUSAL_REASONS).not.toContain("WITHDRAWN_BY_REQUESTER");
    expect(REASON_LABELS.WITHDRAWN_BY_REQUESTER).toBe("Withdrawn by the requester");
  });
});

describe("the queue a person works down", () => {
  it("puts open requests first, overdue before the rest, then by when they are due", () => {
    const closed = request({ id: "aaaa1111-1111-4111-8111-111111111111", state: "FULFILLED", dueAt: "2026-12-02T00:00:00Z" });
    const dueLater = request({ id: "bbbb1111-1111-4111-8111-111111111111", dueAt: "2026-12-20T00:00:00Z" });
    const dueSooner = request({ id: "cccc1111-1111-4111-8111-111111111111", dueAt: "2026-12-10T00:00:00Z" });
    const overdue = request({ id: "dddd1111-1111-4111-8111-111111111111", dueAt: "2026-12-30T00:00:00Z", overdue: true });

    expect(queueOrder([closed, dueLater, dueSooner, overdue]).map((item) => item.id)).toEqual([
      overdue.id,
      dueSooner.id,
      dueLater.id,
      closed.id,
    ]);
  });

  it("treats a verified request as still open and leaves the caller's array alone", () => {
    const verified = request({ id: "eeee1111-1111-4111-8111-111111111111", state: "IDENTITY_VERIFIED" });
    const refused = request({ id: "ffff1111-1111-4111-8111-111111111111", state: "REFUSED", dueAt: "2026-11-01T00:00:00Z" });
    const input = [refused, verified];

    expect(queueOrder(input).map((item) => item.id)).toEqual([verified.id, refused.id]);
    expect(input.map((item) => item.id)).toEqual([refused.id, verified.id]);
  });

  it("breaks a tie on the id, so the same page never reorders itself between reads", () => {
    const first = request({ id: "11111111-1111-4111-8111-111111111111" });
    const second = request({ id: "22222222-2222-4222-8222-222222222222" });

    expect(queueOrder([second, first]).map((item) => item.id)).toEqual([first.id, second.id]);
  });
});

describe("what the intake form refuses before the API has to", () => {
  it("takes an email address or a plain phone number", () => {
    expect(contactError("maria.santos@example.test")).toBeUndefined();
    expect(contactError("09171234567")).toBeUndefined();
    expect(contactError("+63 917 123 4567")).toBeUndefined();
    expect(contactError("0917-123-4567")).toBeUndefined();
  });

  it("refuses an empty contact, a malformed one and one that is too long", () => {
    expect(contactError("   ")).toBe("Enter where the answer should be sent.");
    expect(contactError("maria")).toMatch(/email address, or a phone number/);
    expect(contactError("maria@localhost")).toMatch(/email address, or a phone number/);
    expect(contactError("123456")).toMatch(/email address, or a phone number/);
    expect(contactError(`${"a".repeat(MAX_CONTACT_LENGTH)}@example.test`))
      .toBe(`Keep the contact to ${MAX_CONTACT_LENGTH} characters.`);
  });

  it("refuses a blank name, an over-long one and one carrying control characters", () => {
    expect(requesterNameError("Maria Santos")).toBeUndefined();
    expect(requesterNameError("  ")).toBe("Enter the name the requester gave.");
    expect(requesterNameError("a".repeat(MAX_REQUESTER_NAME_LENGTH + 1)))
      .toBe(`Keep the name to ${MAX_REQUESTER_NAME_LENGTH} characters.`);
    expect(requesterNameError("Maria\u0007Santos")).toMatch(/control characters/);
    expect(requesterNameError("a".repeat(MAX_REQUESTER_NAME_LENGTH))).toBeUndefined();
  });

  it("accepts an empty note, because a note is optional, and bounds the rest", () => {
    expect(noteError("")).toBeUndefined();
    expect(noteError("Card shown at the counter.")).toBeUndefined();
    expect(noteError("a".repeat(MAX_NOTE_LENGTH))).toBeUndefined();
    expect(noteError("a".repeat(MAX_NOTE_LENGTH + 1))).toBe(`Keep the note to ${MAX_NOTE_LENGTH} characters.`);
    expect(noteError("line\u0000break")).toMatch(/control characters/);
  });
});

describe("the claim-search window", () => {
  it("accepts a window up to its cap and refuses one past it", () => {
    expect(isUsableSearchRange("2026-01-01", "2026-01-01")).toBe(true);
    expect(isUsableSearchRange("2026-01-01", "2027-01-01")).toBe(true);
    expect(isUsableSearchRange("2026-01-01", "2027-01-02")).toBe(false);
    expect(MAX_SEARCH_DAYS).toBe(366);
  });

  it("refuses a half-typed date, an unparseable one and an end before its start", () => {
    expect(isUsableSearchRange("", "2026-01-31")).toBe(false);
    expect(isUsableSearchRange("2026-1-1", "2026-01-31")).toBe(false);
    expect(isUsableSearchRange("2026-13-01", "2026-13-31")).toBe(false);
    expect(isUsableSearchRange("2026-01-31", "2026-01-01")).toBe(false);
  });
});

describe("what an administrator reads when the register refuses", () => {
  it("explains each refusal in the restaurant's own terms", () => {
    expect(privacyRefusalSentence("dsr-state-invalid", 409)).toMatch(/already been answered/);
    expect(privacyRefusalSentence("dsr-identity-unverified", 409)).toMatch(/Verify who the requester is/);
    expect(privacyRefusalSentence("dsr-not-purgeable", 409)).toMatch(/Tax law still requires/);
    expect(privacyRefusalSentence("staff-not-erasable", 409)).toMatch(/deactivated team member/);
    expect(privacyRefusalSentence("privacy-notice-unpublished", 409))
      .toMatch(/Data Protection Officer contact/);
  });

  it("falls back to the status when the code is unknown or missing", () => {
    expect(privacyRefusalSentence(undefined, 400)).toMatch(/highlighted details/);
    expect(privacyRefusalSentence(undefined, 403)).toMatch(/can't handle data-subject requests/);
    expect(privacyRefusalSentence(undefined, 404)).toMatch(/no longer in the register/);
    expect(privacyRefusalSentence(undefined, 429)).toMatch(/too many requests/);
    expect(privacyRefusalSentence("something-new", 500)).toMatch(/could not be reached/);
  });

  it("never shows a backend problem code to a person", () => {
    for (const code of [
      "dsr-state-invalid",
      "dsr-identity-unverified",
      "dsr-not-purgeable",
      "staff-not-erasable",
      "privacy-notice-unpublished",
      "something-new",
      undefined,
    ]) {
      for (const status of [400, 403, 404, 409, 429, 500]) {
        const sentence = privacyRefusalSentence(code, status);
        if (code !== undefined) {
          expect(sentence, `${code} ${status}`).not.toContain(code);
        }
        expect(sentence, `${code} ${status}`).toMatch(/^[A-Z]/);
        expect(sentence, `${code} ${status}`).toMatch(/[.!]$/);
      }
    }
  });
});
