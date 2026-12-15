# 07 Rules, limits and glossary

## Hard rules

1. Payment is confirmed only by a signature-verified provider webhook.
2. Unpaid orders never reach the kitchen.
3. Every payment creates one independent order. There is no running tab.
4. The server prices every order. A client can never name an amount.
5. A merchant promotion and the statutory benefit never stack. The lower payable wins and a tie goes to the statutory benefit.
6. No restaurant can read or change another restaurant's data.
7. QuickDish never holds diner funds.
8. A promotion limit or budget is never sold past its cap.
9. Statutory claims need `ADMIN` verification before payment.
10. The last active `ADMIN` can never be demoted or deactivated, and nobody can remove their own access.
11. Settings, financial screens, refunds and cancellations are `ADMIN` only.
12. Opening hours inform. Only the pause switch stops ordering.
13. Nothing about the product, customers or usage may be fabricated in material that describes it.

## Known limits (V1)

| Area | Limit |
|---|---|
| Branches | One per restaurant |
| Channel | Dine-in QR only |
| Language and currency | English, PHP |
| Customers | Anonymous, so no per-customer limits, first-order, loyalty or birthday rules |
| Receipts | No BIR receipts |
| Roles | `ADMIN`, `KITCHEN` |
| Overnight windows | Opening hours and recurring promo windows cannot cross midnight |
| Hour-based closing | Not available; hours are informational |
| Chairs | 1 to 20 per table |
| Replicas | One API, one staff-web |
| Staff sessions | No cap per staff user (monitored) |
| Refund modes | Amount or lines on one order, not both |
| Sub-peso residue on cancel | Reported to staff, settled with the diner |
| Provider expiry | PayMongo sends no expiry event; a sweep handles it |

## Open items and follow-ons

| Item | State |
|---|---|
| Statutory benefit for claimants whose eligible lines are all deal-priced | No benefit in release 1; pending legal escalation |
| Longer or decoupled claim review hold (30 minutes today) | Named follow-on |
| Accounting and legal sign-off on statutory discount formula, rounding, accepted IDs, receipt wording, retention | Required before production launch |
| VAT and TIN settings per restaurant | Separate roadmap item |
| Paused-state banner in the staff top bar | Settings page only today |
| Internal transaction ledger for commissions, provider fees, settlements | Required before any financial reporting is built |
| Final logo, palette, typography | Not approved |

## Glossary

| Term | Meaning |
|---|---|
| Tenant | One restaurant on QuickDish |
| Scene token | The opaque value in a QR URL that resolves to a table or chair |
| Chair | A seat with its own QR identity, belonging to a table |
| Hosted Checkout | PayMongo's payment page the diner is redirected to |
| QR Ph | The Philippine national QR payment standard |
| Webhook inbox | Table of provider events stored before processing |
| Reconciliation | Job that checks payments and refunds against the provider |
| Quote | A priced preview of a cart that creates nothing |
| Revision | An immutable published version of a promotion |
| Reservation (hold) | A temporary claim on promotion capacity during checkout |
| Superseded | A promotion outbid by the statutory benefit, with capacity released |
| Calculation snapshot | The frozen record of what an order was charged and why |
| Senior / PWD | Senior Citizen and Person with Disability statutory benefit |
| VAT-exempt | The portion of an eligible purchase relieved of 12% VAT |
| Centavo | One hundredth of a peso; all money is stored in whole centavos |
| Pause | Switch that stops new orders while keeping the menu browsable |
