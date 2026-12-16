# Dine-in service charge

Roadmap item 9 of the feature-gap review (`.agents/tasks/quickdish-feature-gap-review.md`, gap #3), service-charge
half only. Branch `feat/service-charge`. It follows the conventions of `docs/receipts-design.md`,
`docs/order-refunds-design.md`, `docs/stock-summary.md` and
`docs/superpowers/specs/2026-12-05-discount-compliance-selection-design.md`: the contract first, one additive Flyway
step with a populated-database test, tenant scoping on every query, handwritten Zod schemas annotated against the
generated contract types, and a decision log that names the rejected alternative. The table tab and split bill (gap
#4) is a separate later run and nothing here builds toward it. Optional tip is out of scope. The user asked for fast
development with light testing and for every design decision to be made here rather than waited on.

## What it does

A restaurant setting (`ADMIN`, in the existing Settings page) holds one rate in basis points: `0` is off, which is
where every restaurant starts and what every restaurant that existed before this read. An administrator may set 0 to
20 percent with up to two decimal places. Every order snapshots the rate in force when it was created, so changing
the setting never moves a stored order. The charge is computed on what the diner owes for food and drink after
promotions and after a Senior Citizen or PWD discount, rounded half up in whole centavos, and added on top:
`amountDue = payable + serviceCharge`. The quote, the checkout summary, the PayMongo total, the order status page,
the receipt, the staff order detail, the refunds and the sales report all carry it.

## The Philippine treatment, and where it is enforced

| Question | Answer | Where |
|---|---|---|
| Is it taxable? | Yes. For a VAT-registered restaurant a service charge is part of gross receipts, so the amount is VAT-inclusive exactly as menu prices are and the receipt reports it under VATable sales and its VAT. A non-VAT restaurant reports it under non-VAT sales. | `ReceiptAmounts.of`, `creditNoteFromLines`, `creditNoteFromMix` |
| Before or after promotions? | After. The base is the post-promotion amount, so a deal that takes PHP 300 off a PHP 1,000 order also takes PHP 30 off a 10 percent charge. | `ServiceCharge.on(payable, rate)`, called with the calculation's payable |
| Before or after a statutory discount? | After. A Senior or PWD order pays the charge on the discounted amount. | the same call: the payable is already net of the VAT exemption and the 20 percent |
| Does the statutory discount apply **to** the charge? | No. The discount engine's rules decide this and they already give the right answer with no change: `StatutoryDiscountCalculator` works from `StatutoryCalculationInput.Line` rows, which are catalog lines only, and the service charge is not one of them. It is therefore outside `eligibleGross`, outside `eligibleBase` and outside the 20 percent, and the claim never strips its VAT either. Verified against the engine and asserted in `ServiceChargeTest.aSeniorOrPwdDiscountReducesTheServiceChargeButIsNeverAppliedToIt` and `ReceiptAmountsTest.aClaimNeverExemptsTheServiceChargeSoItsVatStays`. | `StatutoryDiscountCalculator`, unchanged |
| Rounding | One half-up allocation in `long` centavos through `RefundCalculator.allocate`, which is the helper the refund arithmetic already uses. No `BigDecimal` and no floating point anywhere on this path. | `ServiceCharge` |

## Decision log

| # | Decision | Reason | Rejected alternative |
|---|---|---|---|
| D1 | **The service charge sits outside the discount engine's snapshot, as an additive layer on the order.** `calculation_snapshots` gains no column; `orders` gains the rate and the amount. | The engine's identities (`payable = gross - merchantDiscount - vatExempt - statutoryDiscount`, the refund telescoping, `RefundCalculator`'s charged-reproduction self-check) are the correctness argument of the whole money path, and they are stated in four places: the record, the database check, the refund calculator and the receipt. A fifth term inside them would have to be threaded through `BestEligibleDiscountSelector`, every candidate evaluation and every historical snapshot, for a number that is not a discount and is not part of the goods sold. Keeping it outside means the engine is **unchanged** and cannot regress. | A `service_charge_centavos` column on `calculation_snapshots`: one amount per order instead of two places that must agree, and a rewrite of the engine's identities, its selector and its refund self-check — the exact code this item must not break. |
| D2 | **The rate is snapshotted on the order; the amount is derived and also stored.** | The rate is the promise made to the diner and must be immutable, which `updatable = false` and a non-updatable JPA column give. The amount is stored because the receipt, the sales report and the payable-order read all need it in SQL; recomputing it in three SQL dialects would be three chances to disagree. It has exactly one writer, `StatutoryDiscountService.pointOrderAt`, which is already the one writer of `total_centavos` and is already guarded by `frozen_calculation_snapshot_id is null`, so once payment starts neither amount can move. Every Java reader recomputes it with the same pure function from the same two inputs, so the row and the response agree by construction. | Storing only the rate: no derived value to keep honest, and `ReceiptQuery`, `ReportQuery` and `PayableOrderService` would each need the rounding in SQL. Storing only the amount: a replay or a claim decision could not recompute it, and the diner's rate would be unknowable afterwards. |
| D3 | **Basis points, not a decimal percentage.** 0 to 2000, integer. | "Up to two decimal places" is exactly two decimal digits, which is an integer in basis points and a float in percent. The contract, the database, the Java and the TypeScript all stay integer, which is the project's one money rule. `ReportCsv.percent(int basisPoints)` already existed for this shape. | A `numeric(5,2)` percentage column: readable in psql, and a `double` in the generated TypeScript client the moment it crosses the contract. |
| D4 | **Every order is charged; there is no dine-in flag.** | QuickDish is QR table ordering: an order exists only against a table and a chair (`Order.pending` requires both), so every order it can price *is* a dine-in order and there is no channel to discriminate on. A restaurant that does not want the charge sets the rate to zero. | A `channel` column or an `ORDERING_MODE` setting: a second switch that can disagree with the first, for a takeaway flow this product does not have. It is a clean follow-up if one is added. |
| D5 | **The rate is read from the restaurant row `lockForOrder` already share-locks.** | Checkout already takes that row in shared mode to re-read the name and the pause switch, and `RestaurantIdentity` already carries both; one more field costs nothing and closes the race where a rate changed mid-checkout could be read after the order was priced. | A separate `serviceChargeRateBasisPoints(tenant)` read inside checkout: one extra query and a window between the lock and the read. (That method exists, but only for the quote, which holds no lock and prices nothing.) |
| D6 | **The diner-facing total is the amount due, service charge included.** `payableCentavos` keeps its meaning (food and drink) and `amountDueCentavos` is added beside it; `PublicOrder.totalCentavos`, `StaffOrderDetail.totalCentavos`, `StaffOrderSummary.totalCentavos` and `CheckoutStart.amountCentavos` are all the amount due. | "Total" has to mean what you pay, on every screen and in the payment provider's charge. An order with no service charge reads exactly as it did, because the charge is zero. Keeping `payableCentavos` unchanged is what lets the discount breakdown, the claim screens and the statutory comparison stay as they are. | Leaving `totalCentavos` as the food payable and adding the charge only as a separate field: no contract field changes meaning, and every surface would add the two itself — five places to forget, and a staff list total that disagrees with the detail. |
| D7 | **A service charge sends the provider one aggregate line, as a discount already does.** | `PayableOrderService` already switches to a single `QuickDish order NNNN` line as soon as the charged amount differs from the catalog gross, because a line list that does not add up is worse than no line list. A service charge is a real part of the bill that is not one of the dishes, so it is the same case. | A synthetic "Service charge" line in the provider's line list: itemisation preserved, and a new kind of line in a payload whose only invariant is that the lines sum to the amount. |
| D8 | **A refund returns the service charge in the same proportion as the amount it was charged on, allocated from what is left of it.** Full: all of it. By amount: the staff-named amount is the total the diner gets back, split pro rata between the remaining food and drink and the remaining charge. By line: the charge follows the share of the remaining food-and-drink payable the lines took. | This is the rule `RefundCalculator.amountRemainder` already applies to the merchant discount, the exempted VAT and the statutory discount, so there is one proration rule on this path and not two. Taking it from the *remainder* rather than recomputing it makes successive refunds telescope: they can never add up to more than was charged, and the refund that takes the last of the base returns exactly the last of the charge. A refund therefore never exceeds what was paid, which the per-order `refundable` gate also enforces. Only the food-and-drink part enters the statutory calculator, so its self-check is untouched. | Recomputing the charge on the refunded amount: drifts by a centavo per refund and can return more than was charged. Refunding the charge only on the last refund, or never: both make a partial refund state a number the diner cannot check against the receipt. Treating the staff-named amount as the food part and adding the charge on top: arithmetically fine, and it makes the number a staff member types not the number the diner gets back. |
| D9 | **A refund's line amounts carry the food and drink only; the charge is stated on the refund.** | A line amount answers "what did this dish give back", and the service charge belongs to no one dish. The receipt's credit note already allocates the food gross across the lines and reports the charge separately, so the two agree. No stored constraint required the line amounts to sum to the refund amount. | Spreading the charge across the lines too: the sums match trivially, and every line amount stops being the dish's own money. |
| D10 | **The receipt reports the charge inside the sale classes and states it again as its own line.** `receipts_amounts_reconcile` is left exactly as it was. | BIR wants a service charge in gross receipts, not beside them, so it joins the VATable amount **before** the one rounding — which is what keeps `vatableSales + vatAmount = vatableGross` exact to the centavo with no residue. The separate `service_charge_centavos` column is for the printed line only, so the identity the database already enforces still holds with no change, and a receipt issued yesterday still passes it. | A term for the charge in the reconcile constraint: explicit, and it changes a check every historical receipt row is already measured against. Reporting the charge outside the classes: simpler arithmetic, and a receipt whose VATable sales understate the restaurant's gross receipts. |
| D11 | **Net sales include the service charge; the sales breakdown does not.** | Net sales must reconcile with what PayMongo collected, and the provider was charged the amount due. A breakdown by item, category or hour attributes money to things the charge does not belong to, so adding it there would distort every item's share of net for a number no item earned. The breakdown's own "share of net" is a share of the breakdown's own total, so it stays internally consistent. | Prorating the charge across breakdown rows: the two totals then match, and an item's net stops being that item's net. Leaving it out of net sales: the report would not reconcile with the payments report, which is the one thing a sales report is for. |
| D12 | **The migration replaces `order_refunds_components_reconcile` rather than adding a second check beside it.** | One statement of the identity, not two that can drift. Every existing row holds zero in the new column, so the replacement accepts exactly the rows the old check did and is safe on populated data; it is added `NOT VALID` and validated separately like every other check in this step. | A second check for the new term: no `DROP CONSTRAINT` on a live table, and two partial statements of one identity. |
| D13 | **Zero is the default everywhere, and `orders_service_charge_needs_a_rate` is the only cross-column rule.** | Zero means "this restaurant charges none", which is how every restaurant behaved before the column existed, so a populated database reads as it did yesterday. The converse rule — a live rate implies a non-zero amount — is deliberately *not* stated: a fully discounted order under a 10 percent rate is a legitimate zero. | A nullable rate with null as off: two values meaning the same thing and a `coalesce` at every read. Requiring a non-zero amount under a non-zero rate: it would refuse the zero-pay order a promotion covered completely. |
| D14 | **The staff form takes a percentage and converts it; the wire takes basis points.** | A restaurant states "10%", not "1000 basis points". The conversion is textual (`serviceChargeBasisPoints`), so `12.5` becomes exactly 1250 and never 1249.9999, and the browser explains a bad rate before the request is sent. | A basis-points input: no conversion, and an administrator asked to do arithmetic to switch on a charge their menu already names. |

## Shape of the change

- **Contract** (`contracts/openapi/quickdish.yaml`, first): `ServiceChargeRateBasisPoints`;
  `serviceChargeRateBasisPoints` on `RestaurantSettingsRequest` (optional, absent is off) and `RestaurantSettings`;
  `serviceChargeRateBasisPoints`, `serviceChargeCentavos` and `amountDueCentavos` on `CheckoutCalculation`,
  `PublicOrderCalculation` and `PromotionQuote`; `serviceChargeCentavos` on `PublicOrder`, `StaffOrderDetail`,
  `ReceiptAmounts`, `ReceiptCreditNote`, `OrderRefund` and `SalesTotals`; `SalesReport.serviceChargeSupported`
  flipped from `false` to `true`. The client was regenerated and `pnpm check:api` is consistent.
- **Migration** `V32__service_charge.sql`: five `NOT NULL DEFAULT 0` columns (one on `restaurants`, two on `orders`,
  one on `receipts`, one on `order_refunds`), six checks added `NOT VALID` then validated, and one replaced
  reconcile check. No `INSERT`, `UPDATE`, `DELETE`, column drop or type change.
- **API**: `ServiceCharge` (discount) is the whole of the arithmetic — the base, the rounding and the refund share.
  `StatutoryDiscountService.pointOrderAt` is the one writer of the stored amount. `CheckoutService` snapshots the
  rate; `PayableOrderService` and `PaymentCheckoutService` charge the amount due; `RefundService` splits a refund
  into its food and charge parts; `ReceiptAmounts` classifies it; `ReportQuery` sums it.
  `StatutoryDiscountCalculator`, `BestEligibleDiscountSelector` and `RefundCalculator` are unchanged. Tenant
  scoping and the module boundaries are unchanged.
- **Web**: a `ServiceChargeCard` in the staff Settings page, a service-charge row in the customer payment summary,
  the calculation breakdown, the order status page and both receipt views, a service-charge figure on the staff
  order detail, and a service-charge card and column in the sales report. `serviceChargeLabel` in `@quickdish/ui`
  is the one place the line is named. Every new field is in the handwritten Zod schemas.

## Residual gaps

- **Ten staff-web test failures predate this work and are untouched here.** `backend-proxy.test.ts` asserts
  `STAFF_OPERATIONS` has 73 entries and it has 74, and nine `PromotionWorkspace.test.tsx` cases fail. Both fail
  identically on `main` at `4903d9b` with none of this branch's code, so they belong to an earlier change and
  fixing them inside this item would hide whose they are.
- **No Playwright run and no full `mvnw verify`**, so the browser journey and the integration tests outside the
  classes named below are unverified. `e2e/reports.spec.ts` was corrected for the flipped flag but not executed.
- **The charge is absent from the sales breakdown by item, category or hour** (D11), so the breakdown's net and
  the summary's net differ by exactly the service charge on a restaurant that charges one. That is deliberate and
  documented, not an oversight, but anyone reconciling the two screens needs to know it.
- **No per-order override and no exemption.** A restaurant cannot waive the charge for one table or one diner, and
  staff cannot remove it after the order exists; the only lever is the rate, and only for orders placed afterwards.
- **No report of the charge against what staff were paid.** This item states what was collected; distribution is a
  payroll question the product does not model.

## Testing

Light but money-aware, as asked. What was run, and what it said:

| Command | Result |
|---|---|
| `./mvnw -o test-compile` | BUILD SUCCESS |
| `./mvnw -o test -Dtest=ServiceChargeTest,ServiceChargeReconciliationTest,ReceiptAmountsTest,SalesTotalsTest,ReportCsvTest,OrderStatusTest,OrderPricingTest,RefundCalculatorTest,RefundPolicyTest,RefundGateSplitTest,RefundRequestValidationTest,AllocateTest,StatutoryDiscountCalculatorTest,BestEligibleDiscountSelectorTest,RestaurantSettingsValidationTest,TaxSettingsValidationTest,ModuleBoundaryTest,OpenApiContractTest,ReceiptNoticeTest,PromotionEngineTest` | 347 tests, 0 failures |
| `./mvnw -o test -Dtest=MigrationOnPopulatedDataIT,RestaurantSettingsIT,CheckoutIT,ReceiptIssueIT,OrderRefundIT,ReportQueryIT,PromotionCheckoutIT,PublicPromotionIT,StaffOrderQueryIT,RefundCalculationPersistenceIT,TenantIsolationIT,VerifiedDiscountPaymentIT` | 261 tests, 1 failure, fixed and re-run green (`ReportQueryIT` still asserted `serviceChargeSupported` was false) |
| `pnpm --filter customer-web vitest run` | 531 tests, 0 failures |
| `pnpm --filter staff-web vitest run` | 933 tests, 10 failures, all pre-existing on `main` (see residual gaps) |
| `pnpm --filter @quickdish/ui vitest run` | 80 tests, 0 failures |
| `pnpm lint`, `pnpm typecheck`, `pnpm check:api` | clean |

New calculation tests: `ServiceChargeTest` (plain order, with promotion, with Senior/PWD, VAT-registered and
non-VAT, rounding edges, partial-line proration and telescoping, full refund, range refusals) and
`ServiceChargeReconciliationTest` (a receipt and a sales row stating the same money for one service-charge
order, and the same after a partial refund). `ReceiptAmountsTest` gained four service-charge cases.
`MigrationOnPopulatedDataIT` gained four V31-to-V32 cases. On the web: `service-charge.test.ts` in
`@quickdish/ui` covers the rate as a percentage, `settings-view.test.ts` covers the percent-to-basis-points
conversion and its refusals, and `PaymentSummary.test.tsx` asserts the diner sees the named line and the total
that includes it before paying.

Not run, deliberately: no full `mvnw verify` and no Playwright run. `e2e/reports.spec.ts` was updated for the
flipped `serviceChargeSupported` flag but has not been executed.

**Manual checks worth doing before this is trusted with real money.** Set the rate to 10 percent in Settings and
confirm an existing restaurant reads blank until you do. Place a dine-in order and check that the quote, the
checkout summary and the PayMongo hosted page all show the same total. Place one with a promo code and one with a
Senior ID and confirm the charge follows the discounted amount down. Open the receipt and check the VAT block adds
up and prints the service-charge line. Refund one line and confirm the credit note and the order's refunded figure
both move by the food plus its share of the charge, then refund the rest and confirm the charge is returned in full
and nothing is left refundable. Export the sales CSV and check the service-charge column against the receipts for
the same day. Finally, set the rate back to zero and confirm the orders placed under 10 percent still read 10
percent.
