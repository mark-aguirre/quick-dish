# 04 Orders, payments and refunds

## Order states

| State | Meaning | On kitchen board |
|---|---|---|
| `AWAITING_PAYMENT` | Created at checkout so payment can refer to it | No |
| `PAYMENT_FAILED` | Payment failed, or the checkout hold lapsed and the session was closed | No |
| `NEW` | Paid and waiting for the kitchen | Yes |
| `PREPARING` | Kitchen started it | Yes |
| `COMPLETED` | Kitchen finished it | No |
| `CANCELLED` | An administrator decided it will not be served | No |
| `ACCEPTED`, `READY` | Historical states, still readable; orders in them may go straight to `COMPLETED` | Yes (shown as Preparing) |

```text
checkout -> AWAITING_PAYMENT --verified webhook--> NEW -> PREPARING -> COMPLETED
                  |
                  +--failed or expired--> PAYMENT_FAILED
Any paid, not-yet-complete order --admin cancel--> CANCELLED
```

`CANCELLED` answers whether the kitchen will make the order. It says nothing about money. Refunds answer that.

## Payment states

| State | Meaning |
|---|---|
| `CREATING` | Reserved; the provider has not yet returned a checkout session |
| `PENDING` | Hosted checkout exists; diner has not paid, or payment is unconfirmed |
| `PAID` | Confirmed by a verified provider webhook |
| `FAILED` | Provider reported failure |
| `EXPIRED` | Checkout expired unpaid |

No payment state releases an order to the kitchen by itself. Only a verified webhook does.

## How a payment is confirmed

```text
diner pays -> PayMongo -> POST /api/webhooks/paymongo/{test|live}
   verify signature -> store event in inbox -> worker matches payment
   payment = PAID -> order = NEW -> push to the restaurant's kitchen stream
```

- The browser returning to `/order/{orderId}/return` is a convenience, never proof. A diner who closes the tab, loses signal or pays on another device still gets a confirmed order.
- A reconciliation job sweeps payments the provider never reported on. The inbox lets a webhook backlog be replayed after an outage.
- Paused ordering never blocks a webhook. Money that was authorized is always recorded and the order reaches the kitchen.

## Who gets the money

Each restaurant has its own PayMongo account. Its secret key is stored encrypted (AES-GCM, versioned master key, so rotation does not require re-entry). Keys are selected by environment, so a restaurant can run on `sk_test_` keys before going live. QuickDish never holds diner funds.

## Methods

GCash, Maya, cards and QR Ph. The operator provisions what the PayMongo account supports. The restaurant then chooses a subset in Settings. If the intersection would be empty, the account's own set is used and a warning is logged, so checkout keeps working.

## Checkout holds

A promoted order holds its promotion capacity for 30 minutes. If payment does not arrive, an expiry sweep asks the provider to close the session and, once confirmed, releases the order and capacity. A pending Senior/PWD claim on that order is cancelled, so the diner starts again.

## Cancel and refund (`ADMIN` only)

Two operations exist under `/api/staff/v1/orders/{orderId}`: `cancel` and `refunds`.

| Action | Effect |
|---|---|
| Cancel | Stops the kitchen, returns promotion capacity, and refunds the whole remaining amount |
| Full refund | Refunds everything still refundable |
| Amount refund | Refunds a stated amount |
| Line refund | Refunds whole units of named lines and takes them off the ticket so the cook stops making them |

Rules and behavior:

- An order uses either amount refunds or line refunds, never both. A full refund is allowed after either.
- Refund amounts are priced as the difference between two exact calculation snapshots, so refunds plus the remaining payable always equal what the diner was charged. Receipts can state the VAT and statutory discount that went back, not just a total.
- A refund reproduces the original statutory-or-merchant choice. It never re-decides what the diner was charged.
- Cancel has two legs. The fulfilment leg (kitchen stops, capacity returns) is unconditional once the order's own gates pass. If the money leg is impossible, the order is still cancelled and the remaining amount stays owed and visible.
- A refund of nothing (for example a free reward line) is still recorded as a settled void with an actor and reason, and the provider is not called.
- A cancel can leave 1 to 99 centavos the provider will not move. The order says so and the restaurant settles it with the diner. It is never rounded up.
- Promotion capacity returns only when the order has nothing left to refund. A partial refund gives none back.
- The provider is never called inside a database transaction. A refund whose answer was lost stays `REQUESTED` until reconciliation reads the provider's own listing.
- Some payment rails make the diner collect the money themselves. The diner's status page then shows a claim link.

Refund states: `REQUESTED`, `PENDING`, `SUCCEEDED`, `FAILED` (forward only; the last two are final). A failed refund leaves the money chain but keeps its units off the ticket.

Every cancel and refund records who did it and why.

## Order numbers and history

History is scoped to the signed-in restaurant and shows items, totals, discounts, payment state, and table and chair.
