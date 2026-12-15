# 02 Diner experience

The diner uses the customer web app (`apps/customer-web`), a phone-first progressive web app. There is no sign-in and no stored personal profile.

## Journey

```text
scan QR  ->  menu  ->  cart  ->  review and pay  ->  PayMongo  ->  order status
```

| Step | Screen | What the diner sees and does |
|---|---|---|
| 1. Scan | `/t/{scene}` | The QR carries a 32-character opaque token. It resolves to one table, or to one chair at that table. The diner never types a table number, and no readable identifier appears in the URL. |
| 2. Browse | Menu | Category rail, dishes with photos, descriptions and VAT-inclusive peso prices, search. Sold-out dishes are hidden. Highlight sections show **Most ordered** and **Chef recommends**. Live automatic deals appear with badges on the items they cover. |
| 3. Customize | Item sheet | Quantity stepper, lightweight priced modifiers, per-item notes. |
| 4. Cart | Order dock | The running total is always visible. The cart lives in `sessionStorage`, never `localStorage`. |
| 5. Review and pay | `/t/{scene}/checkout` | Restaurant, table and chair near the title. Order summary with product images, discount rows, payment summary, savings, and a pinned total and pay button. Promo code and Senior/PWD details are collapsed until the diner opens them. Quantities cannot be edited here; the diner returns to the menu to change the order. |
| 6. Pay | PayMongo Hosted Checkout | GCash, Maya, cards, QR Ph. Only methods the restaurant enabled are offered. |
| 7. Return | `/order/{orderId}/return` | A convenience page only. Payment is not confirmed here. |
| 8. Follow | `/order/{orderId}` | A status timeline. Shows discounts applied, refunds, cancellations and, when needed, a claim link. |

## Multiple diners at one table

Several diners can order from the same table independently. Each payment makes its own order. Chair QR codes let each person order from their own seat, and the kitchen and order history show the table and chair.

## Prices and trust

- Prices, availability and modifier options are read again on the server at checkout. A stale or tampered cart cannot set its own total.
- The browser total is advisory until checkout confirms it. If the total changed, the diner must confirm the new amount.
- A price preview (`quote`) shows discounts without creating an order, payment or reservation.
- The order exists before the diner leaves for the payment page, so nothing depends on the browser coming back.

## Order status access

The public order id alone does not open an order. Reading it also needs a 256-bit order access token held server-side, never placed in a URL.

## Paused or closed restaurant

| Situation | What the diner experiences |
|---|---|
| Restaurant paused ordering | The menu stays browsable. Checkout, quote and starting a new payment are refused with a clear message. A diner already on PayMongo keeps their session and can finish paying. |
| Opening hours | Hours are shown for information. They do not close ordering by themselves. |
| Table or chair disabled | The menu answers as locked for that QR. |
| Revoked or regenerated QR | The old code no longer resolves. |

## Senior Citizen and PWD benefit

A diner at a chair can submit a Senior Citizen or PWD claim during checkout (name and ID reference only, no ID photo). An administrator verifies or rejects the claim before payment starts. The diner then explicitly continues to payment. See [05 Discounts and promotions](05-discounts-and-promotions.md).

## Fully discounted orders

If a promotion covers the whole order, the order is released to the kitchen with no payment and no call to the provider.

## Privacy

No diner account, login or profile. Full statutory evidence is never kept in browser storage.
