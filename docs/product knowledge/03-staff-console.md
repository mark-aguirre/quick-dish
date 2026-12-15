# 03 Staff console

The staff console (`apps/staff-web`) is where a restaurant runs QuickDish. Staff sign in with a restaurant code, email and password.

## Roles

| Role | Can do |
|---|---|
| `ADMIN` | Everything: menu, categories, tables and QR codes, promotions, discount claims, settings, staff, payments, orders, refunds and cancellations, kitchen board |
| `KITCHEN` | Work the kitchen board. No access to financial or administrative screens, including settings (they receive 403) |

No `MANAGER` or `CASHIER` role exists. With no cash drawer, counter payment or staff-entered order, such a role would hold the same permissions as `KITCHEN`.

## Screens

| Screen | Route | Who | Purpose |
|---|---|---|---|
| Home | `/` | All | Landing view |
| Kitchen | `/kitchen` | `ADMIN`, `KITCHEN` | Live board of paid orders |
| Orders | `/orders` | `ADMIN` | Order history with items, totals, payment state; cancel and refund actions |
| Menu | `/menu` | `ADMIN` | Products, prices, photos, modifiers, availability, tax treatment, Senior/PWD eligibility, chef recommendation |
| Categories | `/categories` | `ADMIN` | Menu categories |
| Tables | `/tables` | `ADMIN` | Tables, chairs, QR codes |
| Promotions | `/promotions` | `ADMIN` | Merchant campaigns and results |
| Discount claims | `/discounts` | `ADMIN` | Verify or reject Senior/PWD claims |
| Payments | `/payments` | `ADMIN` | Checkout sessions, settlement, refunded and collected amounts |
| Staff | `/staff` | `ADMIN` | Team list, invitations, roles |
| Settings | `/settings` | `ADMIN` | Profile, hours, payment methods, pause ordering |
| Sign-in, signup, forgot and reset password, invite | `/login`, `/signup`, `/forgot-password`, `/reset-password`, `/invite` | Anyone | Account entry |

## Menu management

- Categories, then products, photos (uploaded to object storage), prices and modifiers.
- One-tap availability toggle.
- Each product carries a tax treatment (`VATABLE`, `VAT_EXEMPT`, `ZERO_RATED`) and a flag for Senior/PWD eligibility.
- **Chef recommends**: staff mark available products as today's recommendation. The mark expires at midnight Asia/Manila and must be set again each day.
- **Most ordered**: automatic. The five most-ordered available products by quantity from successfully placed orders. Order counts are never shown publicly.

## Tables and QR codes

- A table has 1 to 20 chairs. Chair labels are 1 to 40 characters and unique within a table. Table labels are unique within a restaurant.
- Each chair has its own QR identity. Tokens are 192-bit random values, hash-indexed and sealed with AES-GCM.
- Staff download SVG QR codes per table or chair, copy ordering links, and regenerate a token when a code leaks or a printed card is lost.
- Orders placed before chairs existed are labelled as legacy table orders. No chair is invented for them.

## Kitchen board

```text
NEW  --Start order-->  PREPARING  --Complete order-->  COMPLETED
```

- The board has two lanes: **New orders** and **Preparing**.
- Each ticket shows one primary action.
- Completing a ticket hides it and offers a six-second **Undo**. The request is sent after that grace period.
- Updates arrive live over server-sent events. Several boards stay in step. A completion from another screen settles a local pending action.
- Unpaid orders never appear.
- Cancelled tickets drop off live, and cancelled units are struck out.
- Older orders may still carry `ACCEPTED` or `READY`. The board treats them as Preparing and lets staff complete them.
- The kitchen does not track delivery to the table.

## Restaurant settings (`ADMIN`)

| Setting | Behavior |
|---|---|
| Profile | Display name and logo. The logo uses the same upload path and validation as dish photos. |
| Opening hours | Up to two windows a day, in Manila clock time. Informational only: shown to diners and staff, never closes ordering. A window cannot cross midnight, so split an overnight service into two rows; `24:00` is accepted as end of day. |
| Payment methods | The restaurant chooses a subset of the methods its PayMongo setup supports. It cannot enable a method the account lacks. |
| Accepting orders | **Pause** and **Resume** are separate one-tap actions, so an old settings form cannot silently reopen a paused restaurant. |

Pausing stops new checkouts, quotes and new payment sessions. It never blocks the menu, an order already being paid, or the arrival of a payment confirmation. The refusal is HTTP 423 with a stable problem code.

## Staff management (`ADMIN`)

- Invite a colleague by email and role. Resend or withdraw an invitation. Change a role. Deactivate or reactivate.
- Account status is `INVITED`, `ACTIVE` or `DEACTIVATED`.
- The invited person sets their own password from a single-use link. No administrator types another person's password.
- Deactivation, role change and a completed password reset take effect on the member's next request, not when the 15-minute access token expires.
- Guards: nobody can demote or deactivate themselves, and the last active `ADMIN` cannot be demoted or deactivated.
- Invitation and reset links are single use, short-lived, and stored only as digests.
- Password reset is self-service from the sign-in page. The answer is the same whether or not the account exists. Completing a reset ends every other session of that account.
- Accepting an invite or reset does not sign the person in. They are sent to `/login` with the restaurant code prefilled.

## Self-service signup

`/signup` creates a restaurant and its first `ADMIN`. It is idempotent per `Idempotency-Key` and limited to five attempts per client address per hour.

## Payments screen

Shows checkout sessions and settlement state with provider identifiers masked. It also shows what was refunded and what was actually collected.
