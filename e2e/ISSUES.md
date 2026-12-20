# E2E issues

Product bugs found by the e2e suite. Each entry: symptom, root cause, fix.

## ISSUE-001: Closing, verifying or answering a data-subject request that already has a note returns 500

- Found by: `e2e/privacy-program.spec.ts` (refusing a request recorded with a note, and verifying one).
- Symptom: `POST /api/staff/v1/privacy/requests/{id}/identity`, `/fulfilment` and `/closure` answered `500 internal-error` whenever the request already carried a note (typed at intake, or left by an earlier step). Verify, fulfil and refuse all failed, so such a request could never be answered.
- Root cause: `DataSubjectRequestStore.mergeNote` joined the existing and new note with a newline, but the column check `data_subject_requests_note_printable` rejects every control character, newline included. The update violated the constraint.
- Fix: the notes are joined with ` | ` and every control character is replaced by a space. Regression test: `DataSubjectRequestNoteTest`.

## ISSUE-002: The console cannot record an identity check

- Found by: `e2e/privacy-program.spec.ts` (verify the requester in the browser).
- Symptom: "Record the check" appeared to do nothing. The "Answer the request" panel never opened, so no request could be fulfilled from the console.
- Root cause: `PrivacyWorkspace` parsed the `/identity` response with the request-detail schema, but the contract (`verifyRequesterIdentity`) answers with the plain request, without `linkedClaims` and the verification fields. The parse failed and the console showed a refusal.
- Fix: after the `/identity` call the console reads the request back with `GET /requests/{id}` and uses that. Regression test: `PrivacyWorkspace.test.tsx`, "records the identity check, which the API answers with the request alone".

## Not bugs, recorded so nobody re-reports them

- A claim with no consent block is accepted until the restaurant's `consentRequiredFrom` (default: seven days after creation), by design. The spec sets the cutoff in the past through the settings replace before asserting the 400 `consent-required`.
- A well-formed but stale `noticeVersion` is stored as sent and not refused (contract: "a stale cache is not something a diner can fix"). A malformed version is a 400.
- A `STATUTORY_RETENTION` refusal on a still-pending claim has no `eligibleAt`, because a pending claim has no retention period yet. A purge of a pending claim is `409 dsr-not-purgeable`.
