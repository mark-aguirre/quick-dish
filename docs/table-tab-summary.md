# Running table tab, order rounds and split bill

Roadmap item 9 of the feature-gap review (`.agents/tasks/quickdish-feature-gap-review.md`, gap #4), the tab-and-split
half; the service-charge half shipped first (`docs/service-charge-summary.md`). Branch `feature/table-tab`, worktree
`QuickDish-wt-tab`. The design is `docs/table-tab-design.md`, revision 2; this document records what was built, the
decisions the build itself forced, what is still missing, and the PayMongo sandbox checks a person has to make by
hand. It follows the conventions of `docs/receipts-design.md`, `docs/order-refunds-design.md` and
`docs/stock-summary.md`: the contract first, one additive Flyway step with a populated-database case, tenant scoping
on every query, handwritten Zod schemas annotated against the generated contract types, and a decision log that
names the rejected alternative. `--color-text-muted` is not touched.

## What it does

A restaurant setting (`ADMIN`, in the existing Settings page) chooses the payment model. `PAY_PER_ORDER` is today's
behaviour and the default, so every restaurant that existed before this reads and behaves exactly as it did.
`TABLE_TAB` runs the tab:

- A chair QR code joins the table's tab instead of starting that chair's own checkout. The first diner opens it.
- Each order is a *round*. It is created already `NEW`, so it reaches the kitchen board the moment it is placed,
  with stock reserved and the restaurant's promotions applied and redeemed per round. It carries no payment.
- The tab shows a running total: the rounds' net, the service charge snapshotted when the tab opened, and what is
  still owed.
- Asking for the bill creates a *split plan*, which prices every share at once and freezes the amount due. The
  shares sum to the amount due exactly, to the centavo. While the plan is live the tab takes no further rounds.
  The diners choose the whole bill, an even split by N, a split by item that hands each unit to one share, or a
  split by seat, which the chairs that ordered answer themselves.
- Each share is paid as its own PayMongo payment through the existing gateway, webhook inbox, reconciliation pass
  and expiry pass. The tab closes itself when the paid shares sum to the amount due.
- There is one receipt per paid share and none for the tab, because the payer of each share is the purchaser the
  invoice must name.
- Staff see every tab, its rounds and its balance, and can close it with a reason, move it to another table, void
  an unpaid share, refund a paid one and open the staff copy of its receipt.

## Decisions this build made

The design's decision log (D1 to D33) stands. These are the decisions the web half forced, each one made here rather
than waited on, with the alternative that was rejected.

| # | Decision | Reason | Rejected alternative |
|---|---|---|---|
| W1 | **The diner's tab lives at `/t/{scene}/tab/{tabId}`, not at `/tab/{tabId}`.** | The page needs the scene to offer "Add another round", and the scene is already the credential-shaped segment of every diner URL, with `robots: none` and `referrer: no-referrer` on each page. Keeping both in the path means no second place stores which chair this phone scanned. | A `/tab/{tabId}` page that remembers the scene in storage: a second copy of the capability, and a diner who reopens the link from another tab of the browser loses the way back to the menu. |
| W2 | **The tab token is an HttpOnly cookie, `qd_tab_{tabId}`, set by the BFF, exactly as `qd_order_{orderId}` already works.** The browser is sent the tab's public id only. | It is the same capability shape, the same `HttpOnly; Secure; SameSite=Lax` rule and the same "a missing, malformed or wrong cookie is a plain 404" discipline the order token already has, so there is one mechanism to review rather than two. | Keeping the token in browser storage so the page could call the API directly: a bearer capability in reach of any script on the page. |
| W3 | **"Send to kitchen" opens or joins the tab and then places the round: two calls from one button.** | Both calls are safe to repeat and both are idempotent on the same `clientRequestId`, so the pair is replay-safe, and the BFF never has to guess whether this phone already holds a tab. The round route then always has a tab id to name and a cookie to prove. | Letting the round route open the tab implicitly when no token arrives: the first round would set a cookie on a 201 and later rounds would not, so the route would have two shapes and the browser would not know which one it got. |
| W4 | **A Senior or PWD claim is collected on the split sheet, not at checkout.** The checkout screen in tab mode says so in one line. | A claim belongs to the share its claimant pays. A round is not a person, and a senior who shares a round with three others would otherwise exempt their VAT too. The round route refuses a claim with `400` before it reaches the API, so the rule is stated where a diner can read it. | Collecting it at checkout and carrying it to the split: the claim would be made minutes before the shares it prices exist, and a diner who left would still be claiming. |
| W5 | **The console allowlists all seven tab operations, and every one has a screen.** Refunding a paid share is a dialog in the tab detail panel; the staff copy of a share receipt opens in the existing receipt dialog. | The proxy table is the closed set of operations this console has a screen for, and that claim stays true. Refunding a share anywhere but here would bypass `order_refunds`, the share's receipt and every report that reads them, which is the one thing a refund must not do. | Leaving the two out and refunding in the PayMongo dashboard: money moved with no refund row, no credit note and figures that reconcile with nothing. |
| W8 | **The diner's copy of a round carries `orderItemId`, in a new `TabRoundItem` schema rather than on the shared `PublicOrderItem`.** | Splitting by item or by seat means saying which units belong to which share, and a unit has to be nameable to be assigned; without the id the two modes cannot be driven from a phone at all. Putting it on a tab-only schema means the public order status page is unchanged and the id is readable only with a tab token. It grants nothing on its own: `createSplit` resolves every assignment against the tab's own live lines and refuses one that is not there, which `TabRoundIT` and the e2e suite both assert. | Adding it to `PublicOrderItem`: every public order would start carrying a line id for a feature only tabs have. A second lookup that maps a line's position to its id: a second way to name one line, and a position changes meaning the moment a round is cancelled. |
| W9 | **A split by seat sends no assignment at all**, and the contract now says so: `assignments` is required for `ITEMS`, optional for `SEATS`. | The server already derives a seat split from the chair each round was ordered from, which is what makes it a different mode from a split by item. The contract said assignments were required for both, which was stricter than the code and would have made the diner's app build an assignment the server was about to throw away. | Making the phone send the derived assignment: the same answer computed twice, in the one place that cannot see the chair ids. |
| W10 | **A share receipt is printed without a recorded print, and the dialog says so.** | The order receipt records a print before printing, so a print that was never recorded was never made; there is no such operation for a share, and printing silently would make the console claim a trail it does not keep. Saying it in one line leaves the gap visible until the API has the operation. | Hiding the print button: a Senior or PWD claimant must be handed the invoice that names them, and the restaurant has nothing else to hand them. Printing as though a record had been kept: a trail that is not there. |
| W6 | **The staff screen offers close, move and void share, each behind a confirm dialog with one `clientRequestId` generated when the dialog opened.** Close names the money first: "3 shares have not been paid. Closing records ₱1,200.00 as unpaid." | A double-tapped confirm is then the replay the API defines and never a second act, and a staff member reads the consequence before agreeing to it rather than after. | A confirm that sends a fresh key per tap: two acts for one decision. A close with no stated figure: a walkout recorded by someone who never saw the number. |
| W7 | **`orderingMode` is named on every settings save rather than omitted.** | The API reads a missing mode as "leave it as it is" (D25), which protects older clients; this console knows the field, so stating it is what makes the form and the restaurant agree. The one refusal that is not a stale form, `tab-mode-change-blocked`, has its own sentence: "A table still has an open tab. Close every tab, then change the ordering mode." | Omitting it unless it changed: the form would be unable to say "put this restaurant back on pay per order", because saying nothing is how the API is told not to. |

## Shape of the change

Nothing outside these files moved, and no runtime or test dependency was added anywhere.

**Contract and backend** (earlier commits on this branch): `contracts/openapi/quickdish.yaml`, the generated
`packages/api-client` types and operation table, `V33__table_tab.sql`, and the `ph.quickdish.api.tab` package with
its unit and Testcontainers suites. The web half then made one further contract change, W8 and W9: a new
`TabRoundItem` schema carrying `orderItemId` for the lines of a tab round, `assignments` documented as optional for
a seat split, and in the API `TabViews.RoundItem` with `TabStore.roundItems` reading the stored line id. No
migration, no new table and no change to the public order status page.

**`apps/customer-web`**
- `src/lib/tab-api.ts`: the seven tab operations, each reduced to a result kind. Backend prose is never passed on;
  a `409` keeps its problem slug, because a settling tab, a closed tab and a sold-out dish each ask the diner for
  something different.
- `src/lib/tab-bff.ts`: the cookie's name, shape and reader, and the one sentence each refusal becomes.
- `src/app/api/tab/[scene]/route.ts`, `.../rounds/route.ts`, `src/app/api/tabs/[tabId]/[[...rest]]/route.ts`: the
  BFF. The payment route checks the hosted-checkout URL against the same approved-host policy the order checkout
  uses before a phone is sent to it.
- `src/features/tab/`: `tab-schema.ts` (already committed), `tab-request.ts`, `tab-view.ts`, `tab-client.ts`,
  `use-round-send.ts`, `TabScreen.tsx`, `TabSummary.tsx`, `SplitSheet.tsx`, `ShareCard.tsx`, `ShareReceipt.tsx`,
  `tab.fixture.ts`. The split sheet offers all four modes: the whole bill, evenly by a people stepper, by item as
  one share per unit, and by seat with no assignment at all. `tab-view.ts` expands a round into its units,
  groups an assignment back into one entry per line and share, and refuses an assignment the server would refuse
  (a unit with no share, or a share that pays for nothing) before calling it.
- `src/app/t/[scene]/tab/[tabId]/page.tsx` and its `shares/[shareId]/receipt/page.tsx`.
- Changed: `CheckoutSummary.tsx` (tab mode sends a round and never opens a payment), `CartSheet.tsx` and
  `MenuScreen.tsx` (the cart's button reads "Review round" in tab mode), `customer-api.ts` (the API origin, the
  no-store fetch and the retry-after reader are exported rather than copied), `Receipt.tsx` (an optional back link,
  so a share receipt returns to its tab), `styles/tab.css` and `globals.css`.

**`apps/staff-web`**
- `src/features/tabs/`: `tabs-view.ts`, `TabsWorkspace.tsx`, `TabDetailPanel.tsx`, `TabActionDialog.tsx`,
  `ShareRefundDialog.tsx`.
- `src/app/(protected)/tabs/page.tsx`, `src/app/api/tabs/[...path]/route.ts`, `styles/tabs.css`.
- `src/features/settings/OrderingModeCard.tsx`, wired into `SettingsWorkspace.tsx` and `settings-view.ts`.
- Changed: `backend-proxy.ts` (seven operations, `ADMIN`), `staff-access.ts` (the `tabs` route, in Operations after
  Orders), `kitchen-schema.ts` and the two ticket views (the round label), `OrderDetailsDialog.tsx` (the tab number
  and round of an order that is one), `orders/ReceiptDialog.tsx` (optional `receiptPath`, `printsPath` and
  `eyebrow`, so a share receipt opens in the document staff already read).

**Tests and docs**: `e2e/table-tab.spec.ts`, the Vitest files named below, and this document.

## Residual gaps

Everything in §13 of the design still stands. These are the gaps a reader of the shipped code should know about,
starting with the two this build discovered.

- **A printed share receipt leaves no print trail** (W10). The order receipt records a print before printing and
  marks the document a reprint when one was recorded before; a share receipt has no such operation, so the dialog
  prints through the browser and says in one line that QuickDish does not record prints of share receipts yet.
  Closing this is one staff operation, `POST /tabs/{tabId}/shares/{shareId}/receipt/prints`, shaped exactly like
  the order one.
- **A share refund is offered as a full refund or an amount, never as named items.** On an even split every share
  paid for part of each dish, and the API refuses that with `409 tab-line-shared` (D15), so the dialog does not
  offer a mode that is wrong for the commonest split. Refunding one named dish of a by-item split is therefore
  done as the amount of that dish.
- **Cash and counter settlement stay out of scope** (D20): gap #5, untouched. A tab can be closed as
  `SETTLED_OFFLINE`, which records that money was taken outside the product, issues no receipt and is excluded from
  net sales. The console says so in the close dialog. There is no cashier, no shift, no drawer and no staff-entered
  order, and pretending otherwise would produce revenue figures that reconcile with nothing.
- **Staff cannot cancel one round from the Tabs screen.** The design allows cancelling a whole unpaid round (D21)
  and `StaffTabRound.cancellable` says when; the console shows the flag's effect only by not offering the action.
  Cancelling a round is still possible from the Orders screen, which is where order cancellation already lives.
- **No realtime for diners** (D24): the tab page polls at the order-status cadence, 5 seconds while the page is in
  front. Two phones at one table can therefore be up to 5 seconds apart on "has that share been paid?".
- **A leaked chair QR photo lets a stranger read the tab and add rounds to it** (D16). The tab shows no personal
  data and staff can close or void it, but the honest mitigation is physical: the QR is on the table, and the
  restaurant can regenerate a chair's token.
- **Promotion capacity is never given back on the tab path**, and **evenly split items have no unit count in the
  item breakdown**: both as the design states.
- **`backend-proxy.test.ts` asserted 73 operations while the table held 74** before this change, so that one case
  was already failing on this branch when the web work started. It now asserts 79, which is the table as it stands.

These three are what the code review of this branch left behind. The first is a decision the blocking fix made and
the other two are its non-blocking findings, neither of which was changed.

- **A tab that was partly paid takes no second split plan.** A plan prices the whole live bill and nothing deducts
  what an earlier plan's paid share already covered, so `createSplit` now answers `409 tab-partly-paid` whenever
  `paid_centavos` is above zero. The one way to reach that state is a rejected Senior or PWD claim on a tab where
  someone had already paid their share: the unpaid shares are voided and the tab reopens, as before, but the
  diners cannot split it again and staff settle the remainder from the console — a refund of the paid share and a
  fresh bill, or a close that records the rest as unpaid. The alternative, pricing a plan against
  `amountDue − paid` and allocating only the unpaid remainder, is the better end state and is not built: it needs
  a rule for which units a remainder covers when the paid share bought part of every dish, which is the same
  question `tab-line-shared` refuses for refunds.
- **Three files carried mojibake in their comments.** **Fixed** in the `chore/cleanup` pass.
  `payment/RefundService.java` held 8 double-encoded em dashes and section signs where `—` and `§` used to be,
  some on pre-existing Javadoc the branch rewrote for no other reason, and `TabRefundIT` and `TabStatutoryIT`
  held 2 and 1. Compilation was never affected. The sweep that found them covered the whole repository and also
  repaired 4 occurrences in `MigrationOnPopulatedDataIT`; every affected file is re-saved as UTF-8 with the
  original characters and its existing CRLF endings.
- **`StaffTabController.shareReceipt` ignored its `{tabId}`.** **Fixed** in the `chore/cleanup` pass. It passed
  only `shareId` to `ReceiptService.forStaffShare`, so a share id paired with any other tab id of the same
  restaurant answered the same document. Tenant scoping held and the route is `ADMIN` only, so this was
  consistency rather than exposure. The handler now calls `StaffTabService.requireShareOfTab(tabId, shareId)`,
  which answers the same `404` an unknown share answers, the rule the sibling public route already applied.

## Manual PayMongo sandbox checks

The fake gateway proves the arithmetic and the lifecycle; it cannot prove that several live hosted sessions on one
table behave. Run these against the PayMongo sandbox with a real test key before a release, on a restaurant in
`TABLE_TAB`, and add the result to the checklist of `docs/order-refunds-design.md` §11.

1. **Two phones, two shares, at once.** Split a tab evenly by two, open both hosted checkouts on two devices and
   complete them within a few seconds of each other. Both payments must settle, the tab must close exactly once,
   `paidCentavos` must equal `amountDueCentavos`, and two receipts must exist with consecutive numbers.
2. **Four phones, four shares.** The same with four, one of them a Senior share. Check that the four receipts sum
   to the tab's amount due to the centavo, and that only the claimant's receipt carries a statutory block.
3. **A share abandoned on the PayMongo page.** Open a share's checkout, leave the page open and do not pay. The
   expiry pass must expire that session only; the other shares must stay payable and the tab must stay settling.
4. **Pay a share twice from one phone.** Complete a share, then reopen the same hosted-checkout URL from history
   and try again. PayMongo must refuse the spent session, and the tab's `paidCentavos` must not move.
5. **A webhook that arrives late.** Pay a share, then close the tab from the console before the webhook lands.
   The paid share, its receipt and `paidCentavos` must survive the close, and `unpaid_centavos` must be the
   remainder of the unpaid shares only.
6. **A refund of a share.** Refund a paid share from the Tabs screen, both in full and as an amount. The refund
   must appear against that share, the credit note must name the share's receipt, and the reconciliation pass must
   report it rather than silently disagreeing with the receipt. On an even split, check that a refund of a named
   dish is refused with `tab-line-shared` and that the amount refund in its place lands.
7. **A mode switch with a live tab.** With one tab open, try to change the ordering mode in Settings. The console
   must say "A table still has an open tab. Close every tab, then change the ordering mode." and change nothing.

## Testing

Run in this pass:

- `pnpm typecheck` and `pnpm lint` in `apps/customer-web` and `apps/staff-web`: clean. `pnpm check:api`: the
  generated client matches the contract.
- Vitest, the touched files only: `apps/customer-web` `src/features/tab` (3 files, 21 tests) and `apps/staff-web`
  `src/features/tabs`, `src/features/orders`, `src/lib/staff-access.test.ts`, `src/lib/backend-proxy.test.ts`,
  `src/features/settings`, `src/features/kitchen/kitchen-view.test.ts`,
  `src/features/kitchen/useCompletionGracePeriod.test.ts`, `src/features/shared/admin-schemas.test.ts`: all pass.
- Maven, the classes the contract and view change touched: `OpenApiContractTest`, `ModuleBoundaryTest`,
  `TabAllocationTest`, `TabMoneyTest`, `TabStateTest`, `TabShareStateTest` (107 tests) and `TabRoundIT` against a
  real Postgres (9 tests): all pass.

Not run in this pass, and still owed before the branch merges: the full Vitest suites of both apps, the rest of the
API's JUnit and Testcontainers suites, and Playwright. `e2e/table-tab.spec.ts` covers a tab with two rounds, both
rounds on the kitchen board, the console's list and detail, a split by item that gives each dish to the diner who
ordered it, a refused incomplete assignment, a refused assignment naming a line that is not on the tab, a seat
split that names nothing, an even split of two closing the tab on the second payment, a refused third payment and a
refused plan on a closed tab, a Senior share priced on its own consumption, a wrong tab token reading nothing, and
a restaurant switched back to `PAY_PER_ORDER` paying one order with no tabs at all. It runs in Chromium only: what
is under test is the tab's arithmetic, not how a second engine lays it out.
