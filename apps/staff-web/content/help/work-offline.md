---
title: Keep trading while the terminal is offline
category: Counter
roles: [ADMIN, MANAGER, CASHIER]
route: /order-entry
summary: Know what a till can and cannot do with no network, and what happens to the work it queued.
keywords: [offline, no network, sync, unsynced, offline mode, queued, conflict, down]
synonyms: [internet is down, no connection, working offline, network down, lost connection, sync now, unsynced acts, wifi down, offline mode]
related: [take-a-cash-payment, hold-and-recall-an-order, take-an-order]
---

## What you'll need

- A shift open on this terminal and a stored menu loaded while the network was up. Without both, the till cannot queue anything.
- To know that online payments are not available until the network is back.

## Steps

1. Watch for the **Offline mode** strip across the console. It lists what you can still do and what has to wait.
2. Take cash for an order already on this terminal, or for a share of a tab, the usual way. The dialog's button reads **Record cash offline**.
3. Hold a cart with **Hold order** to park a sale you cannot price yet.
4. Record money moved into or out of the drawer as usual.
5. When the network returns, the strip reads **Back online** with how many acts are still waiting.
6. Select **Sync now**, or leave it: the console replays the queue itself.
7. Check the unsynced count has reached "Everything taken offline has synced."

## Good to know

- Card, GCash, Maya and QR Ph payments are refused while offline. Only the provider can say a payment arrived, and the provider cannot be reached without a network.
- A new sale cannot be priced offline. The server prices every sale against the live catalog, so the screen says to hold the cart and place it once the network is back.
- A split bill's share cannot be settled offline either. The server is still dividing that bill, so there is no stored figure to take money against.
- Cash you record offline says so: "Cash recorded on this terminal. It syncs when the network returns, and the receipt is issued then." The receipt is not issued until it syncs.
- A queued act is replayed exactly once, however many times the batch is resent.
- The server re-prices each act when it syncs and refuses any it will not apply. A refused act took no money and wrote nothing, so there is nothing to void. A manager reads them on the **Offline queue** page and rings the sale up again if it is still owed.
- The drawer cannot be counted and closed, and the day cannot be closed with a Z-read, while anything taken offline is unsynced. Sync the terminal first.
- The stored menu's version is shown on the strip. A terminal that has never loaded one says "This terminal has no stored menu yet."
