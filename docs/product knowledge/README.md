# QuickDish Product Knowledge

This folder explains what QuickDish is, who uses it, what it does, and the rules it follows. It is written for people who need to talk about, support, sell, test or plan the product. It is not an engineering guide. Where a deeper source exists, each page links to it.

## One-paragraph summary

QuickDish is a multi-tenant restaurant ordering service for the Philippines. A diner scans a QR code on a table or chair, orders from the menu on their own phone with no app and no account, and pays with GCash, Maya, a card or QR Ph through the restaurant's own PayMongo account. The paid order appears on a live kitchen board. QuickDish never holds the diner's money.

## Pages

| Page | Read it to learn |
|---|---|
| [01 Product overview](01-product-overview.md) | Purpose, target customers, principles, scope of V1 |
| [02 Diner experience](02-diner-experience.md) | The phone journey from scan to order status |
| [03 Staff console](03-staff-console.md) | Every console screen, the two roles, settings, staff management |
| [04 Orders, payments and refunds](04-orders-payments-refunds.md) | Order and payment states, webhook confirmation, cancel and refund |
| [05 Discounts and promotions](05-discounts-and-promotions.md) | Merchant promotions, Senior Citizen and PWD benefit, how the two interact |
| [06 Platform and operations](06-platform-and-operations.md) | Multi-tenancy, security, rate limits, deployment shape |
| [07 Rules, limits and glossary](07-rules-limits-glossary.md) | Hard rules, known limits, open items, terms |
| [08 FAQ](08-faq.md) | Short answers to common questions |

## Source of truth

Product knowledge summarizes the following sources. If a page here disagrees with them, the source wins and this page needs an update.

| Topic | Source |
|---|---|
| Product definition | `PRODUCT.md`, `README.md` |
| Original design | `docs/superpowers/specs/2026-11-22-quickdish-design.md` |
| Feature designs | `docs/superpowers/specs/` and `docs/superpowers/plans/` |
| Refunds | `docs/order-refunds-summary.md`, `docs/order-refunds-design.md` |
| Staff management | `docs/staff-management-summary.md` |
| Restaurant settings | `docs/restaurant-settings-design.md` |
| Philippine discount rules | `docs/discounts-conpliance.md`, `docs/runbooks/statutory-discounts.md` |
| Data privacy | `docs/runbooks/data-privacy-program.md`, `docs/runbooks/data-breach-response.md` |
| Promotions | `docs/runbooks/merchant-promotions.md` |
| Operations | `docs/runbooks/` |
| API contract | `contracts/openapi/quickdish.yaml` |

## Status of this knowledge

Written from the repository as it stands on its latest migration, `V27__order_refunds.sql`. Features marked "requires sign-off" in the sources (statutory discounts) are implemented but need accounting and legal approval before production launch.
