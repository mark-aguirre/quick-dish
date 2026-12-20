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

## ISSUE-003: A category added while the Categories page is still loading disappears
- Found by: the full `pnpm e2e` run, `e2e/staff-admin.spec.ts` in WebKit ("administrator manages catalog items and chair-specific table QR codes"). It failed the same way twice in a row.
- Symptom: the administrator adds a category, the page says "Category saved. Desserts … is on your menu.", and the list still shows the old categories without the new one.
- Root cause: `CategoriesWorkspace.load` waits for four requests with `Promise.allSettled` (categories, products, kitchen board, stations) and then replaces the category list. In the failing trace `/api/kitchen/stations` took 3.4 s, so the first load resolved after the `POST /api/catalog/categories`. It then overwrote the list with the category page it had read before the write.
- Fix: the workspace counts its own category writes. A load that finds a write landed while it was in flight reads again instead of painting stale data. Regression test: `CategoriesWorkspace.test.tsx`, "keeps a category added while the first load is still in flight" (fails without the fix).

## ISSUE-004: The staff list fails axe colour contrast once an order exists
- Found by: `e2e/staff-management.spec.ts` in Chromium and WebKit (the axe check on the staff list), the known pre-existing failure.
- Symptom: axe reported `color-contrast` on the navigation's count badge as soon as there was an order to count, so the staff page failed its accessibility check.
- Root cause: the badge drew white 13px bold text on `--color-warning` `#f36f32`, a 2.95:1 ratio against the 4.5:1 that axe requires.
- Fix: commit 577da4e. The badge sits on a new `--color-warning-strong` `#b8431a` (white on it is 5.45:1) in `apps/staff-web/src/styles/staff.css`. `--color-warning` is unchanged, so every warning pill looks as before. The test was not changed; both staff-management cases pass.
## Not bugs, recorded so nobody re-reports them

- A claim with no consent block is accepted until the restaurant's `consentRequiredFrom` (default: seven days after creation), by design. The spec sets the cutoff in the past through the settings replace before asserting the 400 `consent-required`.
- A well-formed but stale `noticeVersion` is stored as sent and not refused (contract: "a stale cache is not something a diner can fix"). A malformed version is a 400.
- A `STATUTORY_RETENTION` refusal on a still-pending claim has no `eligibleAt`, because a pending claim has no retention period yet. A purge of a pending claim is `409 dsr-not-purgeable`.

- The kitchen board has two actions, not four. The FEAT-002 brief described four (Start preparing, Begin cooking, Mark ready, Mark served). The product has two by design, a two-tap workflow: "Start order" (NEW to PREPARING) and "Complete order" (ACCEPTED, PREPARING or READY to COMPLETED). `e2e/scan-order-pay-kitchen.spec.ts` was not stale. It now also asserts the PREPARING transition request, the ticket's buttons after it, and the diner's status page ("Order received", then "Being prepared") before completion.
- Before 04:00 Manila the Z-read has no default business date and "Take Z-read" stays disabled until one is chosen (design D10). `counter-sales-and-day-close.spec.ts` did not choose one and timed out when the suite ran past midnight. The spec now picks the business date of the shift it opened when the console asks.

- Live suite: production has the console count badge, so the Kitchen sidebar link is named "Kitchen 4 kitchen orders". `e2e-live/navigation.spec.ts` matched the exact name "Kitchen" and timed out. The test now allows the badge text; the product is correct. No product bug was found while porting the privacy, shift-drawer and kitchen scenarios to `e2e-live/`.
## Open divergence: a drawer movement never names the approving manager (not fixed, needs a product decision)
- Found by: `e2e/shift-drawer.spec.ts` (a cashier's money-out approved by a manager).
- Symptom: the contract (`CashMovementView.approvedBy`: "the manager whose override authorised it") and the console (`ShiftWorkspace` renders "approved by ...") both expect the approver on the movement. The API always returns `approvedBy: null`, so the console never shows it.
- Root cause: `ShiftService.movementView` hard-codes null on purpose (its Javadoc says the approver belongs in the audit trail), and `cash_movements` has no approver column. The audit log does show "Approved by <manager>", and the spec asserts that.
- Fix: not made. Showing it needs a migration on an append-only table, or a join to the override grant, and that is the owner's call. Either implement it, or drop `approvedBy` from the contract and the console.
