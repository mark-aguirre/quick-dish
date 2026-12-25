---
title: Work the Needs attention queue
category: Payments
roles: [ADMIN, MANAGER, CASHIER]
route: /payments
summary: Clear payments that are stuck pending, failed or expired by taking cash, cancelling the unpaid order or recreating it.
keywords: [needs attention, stuck payment, pending, failed, expired, recreate order, unpaid, mark paid]
synonyms: [stuck payment, payment did not go through, payment failed, payment pending, clear a payment, unresolved payment, mark as paid, payment stuck, fix a payment]
related: [take-a-cash-payment, refund-or-cancel-an-order, take-an-order]
---

## What you'll need

- An open shift on the drawer you are standing at, if you are going to take cash.
- To know whether the customer is still at the counter.

## Steps

1. Open **Payments** in the sidebar.
2. Select the **Needs attention** filter above the list. The count beside it is how many payments are waiting.
3. Select a payment to open its details and read the **Needs attention** panel.
4. Read why it is there: "Reserved, but the provider never answered", "Still waiting for the customer", "The attempt failed and nothing has been paid", or "The attempt closed unpaid and nothing has been paid".
5. Choose one of the three acts. **Take cash** collects the money at the counter, **Cancel unpaid order** stops the order and releases the stock, and **Recreate order** parks the order's lines as a held cart to be keyed again.
6. For **Take cash**, enter the **Cash received**, check **Change to give**, then select the confirm button, which names the amount.
7. For **Recreate order**, select **Open Held orders** and place the sale from the counter screen.

## Good to know

- There is no mark-paid action, on purpose. Whether a card or e-wallet payment arrived is the provider's answer, carried by its webhook; a figure this screen invented would sit in your reports and on a receipt with nothing to reconcile it against. Do not look for one.
- Which of the three acts is available is the server's decision. An act that is out of reach is listed with the reason underneath, so you do not have to press it to find out.
- A share of a tab is voided from its tab and re-keyed as a round on that tab, not from here.
- "Last provider failure" and "Last check" are the codes the provider and the reconciliation job last returned. Quote them if you contact support.
- If the screen says something has been paid since it was drawn, refresh before doing anything else.
- **Needs attention** is this screen's own view of the queue. The All, Successful, Pending and Failed filters are the provider's statuses.
