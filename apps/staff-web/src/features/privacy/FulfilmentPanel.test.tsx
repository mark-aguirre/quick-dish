import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { FulfilmentPanel } from "./FulfilmentPanel";
import type { DataSubjectRequestDetail, DsrLinkedClaim } from "./privacy-view";

const onFulfil = vi.fn();
const onClose = vi.fn();

const CLAIM: DsrLinkedClaim = {
  claimId: "33333333-3333-4333-8333-333333333333",
  type: "SENIOR_CITIZEN",
  status: "VERIFIED",
  idType: "SENIOR_CITIZEN_ID",
  idReferenceMasked: "****-1234",
  submittedAt: "2026-03-01T02:00:00Z",
  decidedAt: "2026-03-01T02:05:00Z",
  evidenceState: "AVAILABLE",
  evidencePurgedAt: null,
  evidenceEligibleAt: "2031-01-01T16:00:00Z",
};

function request(overrides: Partial<DataSubjectRequestDetail> = {}): DataSubjectRequestDetail {
  return {
    id: "11111111-1111-4111-8111-111111111111",
    subjectKind: "DINER",
    requestKind: "ACCESS",
    channel: "IN_PERSON",
    state: "IDENTITY_VERIFIED",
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
    verificationMethod: "ID_PRESENTED",
    verifiedBy: "22222222-2222-4222-8222-222222222222",
    verifiedAt: "2026-12-01T03:00:00Z",
    closedBy: null,
    note: null,
    fulfilmentAction: null,
    linkedClaims: [],
    ...overrides,
  } as DataSubjectRequestDetail;
}

function openPanel(detail: DataSubjectRequestDetail, busy = false) {
  return render(<FulfilmentPanel request={detail} busy={busy} onFulfil={onFulfil} onClose={onClose} />);
}

beforeEach(() => {
  onFulfil.mockReset();
  onClose.mockReset();
});

afterEach(cleanup);

describe("FulfilmentPanel", () => {
  it("offers only the actions that answer this kind of request for this kind of subject", () => {
    openPanel(request({ requestKind: "CORRECTION", linkedClaims: [CLAIM] }));

    expect(screen.getByRole("option", { name: "Correct the name on a claim" })).toBeInTheDocument();
    expect(screen.getByRole("option", { name: "Record a corrected ID number against a claim" }))
      .toBeInTheDocument();
    expect(screen.queryByRole("option", { name: "Print the access pack" })).toBeNull();
    expect(screen.queryByRole("option", { name: "Delete the claim evidence now" })).toBeNull();
  });

  it("offers a team member's own record, never a diner's actions", () => {
    openPanel(request({ subjectKind: "STAFF", requestKind: "DELETION" }));

    expect(screen.getByRole("option", { name: "Erase the team member's name and email" })).toBeInTheDocument();
    expect(screen.queryByRole("option", { name: "Delete the claim evidence now" })).toBeNull();
  });

  it("prints an access pack with no claim and no corrected value to name", () => {
    openPanel(request());

    expect(screen.queryByLabelText("Which claim")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Print the access pack" }));

    expect(onFulfil).toHaveBeenCalledWith("DINER_ACCESS_PACK", null, null, null);
  });

  it("asks which claim and what the corrected value is, and refuses each in turn", () => {
    openPanel(request({ requestKind: "CORRECTION", linkedClaims: [CLAIM] }));

    fireEvent.click(screen.getByRole("button", { name: "Correct the name on a claim" }));
    expect(screen.getByRole("alert")).toHaveTextContent("Choose which claim this applies to.");

    fireEvent.change(screen.getByLabelText("Which claim"), { target: { value: CLAIM.claimId } });
    fireEvent.click(screen.getByRole("button", { name: "Correct the name on a claim" }));
    expect(screen.getByRole("alert")).toHaveTextContent("Enter the corrected value.");

    fireEvent.change(screen.getByLabelText(/Corrected name/), { target: { value: "  Maria S. Santos  " } });
    fireEvent.click(screen.getByRole("button", { name: "Correct the name on a claim" }));

    expect(onFulfil).toHaveBeenCalledWith("DINER_NAME_CORRECTION", CLAIM.claimId, "Maria S. Santos", null);
  });

  it("says plainly which of the two corrections rewrites the record and which annotates it", () => {
    openPanel(request({ requestKind: "CORRECTION", linkedClaims: [CLAIM] }));
    expect(screen.getByText(/previous value is never kept in clear/)).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText("What you are doing"),
      { target: { value: "DINER_ID_REFERENCE_ANNOTATION" } });

    expect(screen.getByLabelText(/Corrected ID number/)).toBeInTheDocument();
    expect(screen.getByText(/evidence the discount was lawful, so it stays/)).toBeInTheDocument();
  });

  it("names the earliest date a deletion can be honoured, so the refusal is an answer", () => {
    openPanel(request({ requestKind: "DELETION", linkedClaims: [CLAIM] }));

    // The claim's evidence becomes eligible at 2031-01-01T16:00Z, which is 2 January 2031 in Manila: the date a
    // person is told to come back on is their own date, not UTC's.
    expect(screen.getByText(/earliest a linked claim/)).toHaveTextContent("Jan 2, 2031");
    expect(screen.getByText(/the refusal names that date/)).toBeInTheDocument();
  });

  it("warns what a team member's erasure keeps as well as what it replaces", () => {
    openPanel(request({ subjectKind: "STAFF", requestKind: "DELETION" }));

    expect(screen.getByText(/name and email are replaced/)).toBeInTheDocument();
    expect(screen.getByText(/keeps pointing at them/)).toBeInTheDocument();
  });

  it("closes a request as withdrawn with no reason code, because withdrawal is the reason", () => {
    openPanel(request());
    fireEvent.change(screen.getByLabelText("Note for the register"), { target: { value: " Changed her mind. " } });

    fireEvent.click(screen.getByRole("button", { name: "They withdrew it" }));

    expect(onClose).toHaveBeenCalledWith("WITHDRAWN", null, "Changed her mind.");
  });

  it("refuses a request with the reason the person chose", () => {
    openPanel(request({ requestKind: "DELETION", linkedClaims: [CLAIM] }));
    fireEvent.change(screen.getByLabelText("Refuse instead, because"),
      { target: { value: "NOT_THE_DATA_SUBJECT" } });

    fireEvent.click(screen.getByRole("button", { name: "Refuse the request" }));

    expect(onClose).toHaveBeenCalledWith("REFUSED", "NOT_THE_DATA_SUBJECT", null);
  });

  it("never offers withdrawal as a refusal reason", () => {
    openPanel(request());

    const reasons = screen.getByLabelText("Refuse instead, because");
    expect(reasons).not.toHaveTextContent("Withdrawn by the requester");
    expect(reasons).toHaveTextContent("Tax law still requires the records");
  });

  it("bounds the note on closing as well as on answering", () => {
    openPanel(request());
    fireEvent.change(screen.getByLabelText("Note for the register"), { target: { value: "a".repeat(1001) } });

    fireEvent.click(screen.getByRole("button", { name: "Refuse the request" }));

    expect(screen.getByRole("alert")).toHaveTextContent("Keep the note to 1000 characters.");
    expect(onClose).not.toHaveBeenCalled();
  });

  it("clears a stale refusal when the action changes", () => {
    openPanel(request({ requestKind: "CORRECTION", linkedClaims: [CLAIM] }));
    fireEvent.click(screen.getByRole("button", { name: "Correct the name on a claim" }));
    expect(screen.getByRole("alert")).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText("What you are doing"),
      { target: { value: "DINER_ID_REFERENCE_ANNOTATION" } });

    expect(screen.queryByRole("alert")).toBeNull();
  });

  it("cannot pick a claim when the request has none linked yet", () => {
    openPanel(request({ requestKind: "CORRECTION", linkedClaims: [] }));

    expect(screen.getByLabelText("Which claim")).toBeDisabled();
  });

  it("disables every control while an answer is in flight", () => {
    openPanel(request(), true);

    expect(screen.getByLabelText("What you are doing")).toBeDisabled();
    expect(screen.getByLabelText("Note for the register")).toBeDisabled();
    expect(screen.getByRole("button", { name: "Print the access pack" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "They withdrew it" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Refuse the request" })).toBeDisabled();
  });
});
