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
- Each share is paid as its own PayMongo payment through the existing gateway, webhook inbox, reconciliation pass
  and expiry pass. The tab closes itself when the paid shares sum to the amount due.
- There is one receipt per paid share and none for the tab, because the payer of each share is the purchaser the
  invoice must name.
- Staff see every tab, its rounds and its balance, and can close it with a reason, move it to another table and
  void an unpaid share.

## Decisions this build made

The design's decision log (D1 to D33) stands. These are the decisions the web half forced, each one made here rather
than waited on, with the alternative that was rejected.

| # | Decision | Reason | Rejected alternative |
|---|---|---|---|
| W1 | **The diner's tab lives at `/t/{scene}/tab/{tabId}`, not at `/tab/{tabId}`.** | The page needs the scene to offer "Add another round", and the scene is already the credential-shaped segment of every diner URL, with `robots: none` and `referrer: no-referrer` on each page. Keeping both in the path means no second place stores which chair this phone scanned. | A `/tab/{tabId}` page that remembers the scene in storage: a second copy of the capability, and a diner who reopens the link from another tab of the browser loses the way back to the menu. |
| W2 | **The tab token is an HttpOnly cookie, `qd_tab_{tabId}`, set by the BFF, exactly as `qd_order_{orderId}` already works.** The browser is sent the tab's public id only. | It is the same capability shape, the same `HttpOnly; Secure; SameSite=Lax` rule and the same "a missing, malformed or wrong cookie is a plain 404" discipline the order token already has, so there is one mechanism to review rather than two. | Keeping the token in browser storage so the page could call the API directly: a bearer capability in reach of any script on the page. |
| W3 | **"Send to kitchen" opens or joins the tab and then places the round: two calls from one button.** | Both calls are safe to repeat and both are idempotent on the same `clientRequestId`, so the pair is replay-safe, and the BFF never has to guess whether this phone already holds a tab. The round route then always has a tab id to name and a cookie to prove. | Letting the round route open the tab implicitly when no token arrives: the first round would set a cookie on a 201 and later rounds would not, so the route would have two shapes and the browser would not know which one it got. |
| W4 | **A Senior or PWD claim is collected on the split sheet, not at checkout.** The checkout screen in tab mode says so in one line. | A claim belongs to the share its claimant pays. A round is not a person, and a senior who shares a round with three others would otherwise exempt their VAT too. The round route refuses a claim with `400` before it reaches the API, so the rule is stated where a diner can read it. | Collecting it at checkout and carrying it to the split: the claim would be made minutes before the shares it prices exist, and a diner who left would still be claiming. |
| W5 | **The console allowlists five tab operations, not seven.** Refunding a paid share and reading the staff copy of a share receipt are in the contract and the backend but not in the proxy table. | The proxy table is the closed set of operations this console has a screen for, and that claim has to stay true. A refund of a share needs the mode chooser, the amount field and the claim-link panel the order refund dialog has; shipping the route without the screen would make the table a list of what the backend can do rather than what the console does. | Allowlisting all seven now: two operations no screen calls, and a reviewer can no longer read the table as the console's own surface. |
| W6 | **The staff screen offers close, move and void share, each behind a confirm dialog with one `clientRequestId` generated when the dialog opened.** Close names the money first: "3 shares have not been paid. Closing records ₱1,200.00 as unpaid." | A double-tapped confirm is then the replay the API defines and never a second act, and a staff member reads the consequence before agreeing to it rather than after. | A confirm that sends a fresh key per tap: two acts for one decision. A close with no stated figure: a walkout recorded by someone who never saw the number. |
| W7 | **`orderingMode` is named on every settings save rather than omitted.** | The API reads a missing mode as "leave it as it is" (D25), which protects older clients; this console knows the field, so stating it is what makes the form and the restaurant agree. The one refusal that is not a stale form, `tab-mode-change-blocked`, has its own sentence: "A table still has an open tab. Close every tab, then change the ordering mode." | Omitting it unless it changed: the form would be unable to say "put this restaurant back on pay per order", because saying nothing is how the API is told not to. |

## Shape of the change

Nothing outside these files moved, and no runtime or test dependency was added anywhere.

**Contract and backend** (earlier commits on this branch): `contracts/openapi/quickdish.yaml`, the generated
`packages/api-client` types and operation table, `V33__table_tab.sql`, and the `ph.quickdish.api.tab` package with
its unit and Testcontainers suites.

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
  `tab.fixture.ts`.
- `src/app/t/[scene]/tab/[tabId]/page.tsx` and its `shares/[shareId]/receipt/page.tsx`.
- Changed: `CheckoutSummary.tsx` (tab mode sends a round and never opens a payment), `CartSheet.tsx` and
  `MenuScreen.tsx` (the cart's button reads "Review round" in tab mode), `customer-api.ts` (the API origin, the
  no-store fetch and the retry-after reader are exported rather than copied), `Receipt.tsx` (an optional back link,
  so a share receipt returns to its tab), `styles/tab.css` and `globals.css`.

**`apps/staff-web`**
- `src/features/tabs/`: `tabs-view.ts`, `TabsWorkspace.tsx`, `TabDetailPanel.tsx`, `TabActionDialog.tsx`.
- `src/app/(protected)/tabs/page.tsx`, `src/app/api/tabs/[...path]/route.ts`, `styles/tabs.css`.
- `src/features/settings/OrderingModeCard.tsx`, wired into `SettingsWorkspace.tsx` and `settings-view.ts`.
- Changed: `backend-proxy.ts` (five operations, `ADMIN`), `staff-access.ts` (the `tabs` route, in Operations after
  Orders), `kitchen-schema.ts` and the two ticket views (the round label), `OrderDetailsDialog.tsx` (the tab number
  and round of an order that is one).

**Tests and docs**: `e2e/table-tab.spec.ts`, the Vitest files named below, and this document.

## Residual gaps

Everything in §13 of the design still stands. These are the gaps a reader of the shipped code should know about,
starting with the two this build discovered.

- **Splitting by item and by seat cannot be driven from the diner's phone.** `CreateSplitRequest.assignments` names
  each unit by `roundPublicId` and `orderItemId`, and `TabRound.lines` is `PublicOrderItem`, which carries no line
  id: the diner's copy of a round has no way to say which units belong to which share. The split sheet therefore
  offers all four options and leaves these two unselectable, with the sentence "Ask a staff member to split the
  bill this way." Closing this needs one contract change — a line id on the public round line — and the API half to
  serve it; the web half is then the assignment chips the design describes. **Whole bill and even split by N are
  complete.**
- **Refunding a paid share has no console screen**, so the operation is not in the proxy allowlist (W5). Staff
  refund a share's money through PayMongo until the screen exists.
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
6. **A refund of a share.** Refund a paid share in the PayMongo dashboard (there is no console screen yet, W5) and
   confirm the reconciliation pass reports it rather than silently disagreeing with the receipt.
7. **A mode switch with a live tab.** With one tab open, try to change the ordering mode in Settings. The console
   must say "A table still has an open tab. Close every tab, then change the ordering mode." and change nothing.

## Testing

Run in this pass, on the web half only:

- `pnpm typecheck` and `pnpm lint` in `apps/customer-web` and `apps/staff-web`: clean.
- Vitest, the touched files only: `apps/customer-web` `src/features/tab` (3 files, 15 tests) and `apps/staff-web`
  `src/features/tabs`, `src/lib/staff-access.test.ts`, `src/lib/backend-proxy.test.ts`, `src/features/settings`,
  `src/features/kitchen/kitchen-view.test.ts`, `src/features/kitchen/useCompletionGracePeriod.test.ts`,
  `src/features/orders/OrderDetailsDialog.test.tsx`, `src/features/shared/admin-schemas.test.ts`: all pass.

Not run in this pass, and still owed before the branch merges: the full Vitest suites of both apps, the API's JUnit
and Testcontainers suites, and Playwright. `e2e/table-tab.spec.ts` covers a tab with two rounds, both rounds on the
kitchen board, the console's list and detail, an even split of two closing the tab on the second payment, a refused
third payment and a refused plan on a closed tab, a Senior share priced on its own consumption, a wrong tab token
reading nothing, and a restaurant switched back to `PAY_PER_ORDER` paying one order with no tabs at all. It runs in
Chromium only: what is under test is the tab's arithmetic, not how a second engine lays it out.
