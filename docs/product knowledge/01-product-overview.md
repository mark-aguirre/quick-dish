# 01 Product overview

## What QuickDish is

A multi-tenant restaurant ordering SaaS for the Philippines. It removes the waiter trips needed to take an order and to collect payment. The diner orders and pays at the table on their own phone. The restaurant receives only paid orders on a live kitchen board.

## The problem it solves

| Without QuickDish | With QuickDish |
|---|---|
| A waiter takes the order, carries it to the kitchen, then returns later to settle the bill | The diner orders and pays immediately; the paid order reaches the kitchen without transcription |
| Several diners at one table need separate bills | Each diner orders and pays independently, from their own chair |
| Restaurants must handle cash and card terminals for each table | Payment happens through PayMongo Hosted Checkout, directly into the restaurant's own account |

## Who uses it

| User | Where | What they do |
|---|---|---|
| Diner | Customer web app on a phone, no install, no account | Scans a QR code, browses, customizes, pays, follows the order |
| Restaurant administrator (`ADMIN`) | Staff console | Manages menu, tables and QR codes, promotions, discount claims, settings, staff, payments, refunds and cancellations |
| Kitchen staff (`KITCHEN`) | Staff console | Works the live order board |
| Operator (QuickDish team) | Internal API, never public | Provisions restaurants and stores payment credentials |

## Target market

Small and medium restaurants in the Philippines. Currency is PHP and the interface is English in V1. All times use the `Asia/Manila` zone.

## Positioning

QuickDish combines four things in one product:

1. Table-specific and chair-specific QR entry.
2. No-install mobile ordering.
3. Direct-to-restaurant Philippine payment methods (GCash, Maya, cards, QR Ph).
4. A live, two-tap kitchen workflow.

Each restaurant is paid straight into its own PayMongo account. QuickDish does not hold, pool or settle diner funds.

## Success looks like

- A diner completes scan, menu, cart, payment and status quickly.
- A paid order reaches the correct restaurant and kitchen with no tenant leakage and no manual re-entry.

## Product principles

- The diner understands what to do within seconds of scanning.
- The table and total are visible at every consequential step.
- Payment truth comes from the backend, never from the browser.
- Customer actions are optimized for touch, speed and low effort, often one-handed under mixed indoor light.
- Restaurant data and payment credentials are isolated per tenant.

## Accessibility

Both web apps target WCAG 2.2 AA: keyboard access, visible focus, adequate contrast, and touch targets of at least 44 px.

## What is in V1

- Menu with categories, photos, descriptions, VAT-inclusive prices, availability, priced modifiers, notes.
- Menu highlights: **Most ordered** and **Chef recommends**.
- Table and chair QR codes with opaque tokens.
- Online payment through PayMongo Hosted Checkout.
- Live kitchen board.
- Merchant promotions.
- Senior Citizen and PWD statutory discount with admin verification.
- Order cancellation and refunds (full, by amount, or by line units).
- Restaurant settings, including a pause-ordering switch.
- Self-service signup, staff invitations, password reset.

## What is not in V1

| Not included | Notes |
|---|---|
| Multiple branches per restaurant | One branch per restaurant |
| Diner accounts, loyalty, per-customer limits | Ordering is anonymous |
| Running table tab | Every payment creates one independent order |
| BIR receipts | Menu prices are shown as final VAT-inclusive prices; QuickDish issues no BIR receipt |
| Takeout, delivery, web ordering | The only channel is dine-in QR |
| Languages other than English, currencies other than PHP | |
| Waiter or runner workflow, delivery-to-table confirmation | "Completed" means the kitchen finished the order |
| Roles beyond `ADMIN` and `KITCHEN` | |
| Dependence on WeChat or APIFM | The Longting WeChat Mini Program was only a behavior reference |

## Brand

The name is QuickDish. No final logo, palette, typography or other visual identity has been approved. No testimonials, usage metrics or commercial claims exist yet and none should be invented.
