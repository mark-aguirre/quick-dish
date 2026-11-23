# QuickDish — QR Table Ordering SaaS (V1 Design)

Date: 2026-11-22
Status: Approved 2026-11-23

## Intent and why

QuickDish is a multi-tenant SaaS that lets a restaurant put a QR code on
each table so diners can order and pay from their own phone, with no app
to install. Each paid order lands on a live kitchen board, and staff work
it from Accept to Ready. The product is sold to restaurants in the
Philippines as a subscription.

The value for a restaurant: fewer waitstaff trips, faster table turnover,
no POS hardware, and money collected up front before the kitchen starts
cooking. The value for the diner: scan, order, pay, done — on their own
phone, in their own time.

The source idea (`idea.md`) described this for the Chinese market using a
WeChat Mini Program and WeChat Pay. That does not fit the Philippines:
diners here do not use WeChat, and WeChat Pay is not usable locally. V1
keeps the whole scan → order → pay → kitchen concept but swaps the two
China-specific pieces for Philippine equivalents: a mobile **web app**
(PWA) instead of a Mini Program, and local payment rails (GCash, Maya,
cards, QR Ph) through a Philippine gateway instead of WeChat Pay.

## Goals (V1)

- A diner scans a per-table QR, lands on the restaurant's menu in their
  phone browser (no install), and the system knows which table and
  restaurant they are at.
- Diner browses menu by category, views item photo/description/price,
  picks any required/optional modifiers (priced choice groups), adjusts
  quantities, adds notes, and places an order.
- Diner pays online **before** the order reaches the kitchen (GCash, Maya,
  card, QR Ph via the gateway). Order is created on payment success.
- Kitchen sees new paid orders appear live and moves each through
  Accept → Preparing → Ready → Completed.
- Restaurant admin can: log in, manage categories and products (including
  availability and photos), manage tables, generate per-table QR codes,
  view orders, and view payment status.
- The platform is multi-tenant: many restaurants, isolated from each
  other, from day one.

## Decisions confirmed by the product owner

- **One order per payment, no table tab.** Each payment produces its own
  independent paid order. Several diners at one table can each scan and
  order from their own phone; a later round is simply another independent
  paid order against the same table. There is no running bill / table
  session in V1.
- **All-in prices, no tax breakdown, no receipting.** Menu prices are
  final, VAT-inclusive as displayed; there is no separate service-charge
  line and no VAT breakdown. QuickDish issues no BIR official receipt in
  V1 — each restaurant continues to meet BIR obligations through its
  existing POS/manual receipt. The amount charged equals the displayed
  line totals.
- **Lightweight modifiers are in scope.** A product may have optional
  choice groups (e.g. "Size", "Add-ons") whose options can carry a price
  delta. The order total includes selected modifier prices. (Kept
  deliberately simple: no complex conditional rules in V1.)

## Non-goals (V1)

- Running table tabs / multi-order table sessions (one order per payment).
- VAT/service-charge breakdown lines and QuickDish-issued BIR receipts.
- Coupons, loyalty points, memberships.
- Reservations, delivery, table-less takeout flows.
- Reviews/ratings.
- Diner accounts/login (diners stay anonymous; identity is the table
  token only).
- Platform-collected payments / commission payouts (see Approaches —
  Option A chosen: money goes straight to each restaurant).
- Native mobile apps (iOS/Android) for diners or staff.
- Inventory/stock tracking, kitchen printer integration, accounting
  exports.
- Self-service restaurant sign-up and SaaS subscription billing
  automation (restaurants are onboarded manually for V1; see Constraints).

## Anti-goals (what would make this a failure even if it "works")

- The platform ever holding or routing a diner's money. V1 must keep
  QuickDish out of money-transmitter / BSP-regulated territory. Funds go
  directly to the restaurant's own gateway account.
- One restaurant being able to see or touch another restaurant's menu,
  orders, tables, or payment data.
- A guessable table QR that lets someone enumerate or spoof tables or
  restaurants.
- An order reaching the kitchen without confirmed payment.

## Constraints

- **Payments go directly to each restaurant.** Each tenant connects its
  own payment gateway account; QuickDish never holds funds. (Option A.)
- **Philippine payment rails.** GCash and Maya wallets, cards, and QR Ph,
  reached through **PayMongo** (chosen gateway: PH-first, one API for all
  these methods, server-side payment intent flow).
- **Diner surface is anonymous and public.** No login; the only
  credential a diner presents is the opaque table token in the URL.
- **Payment confirmation is authoritative via webhook.** The order's paid
  state is driven by the gateway's server-to-server webhook, not by the
  browser redirect alone (the browser can be closed or lie).
- **HTTPS everywhere.** The gateway requires an HTTPS notification URL;
  the diner PWA and staff console are served over TLS.
- **Manual tenant onboarding for V1.** A QuickDish operator creates the
  restaurant tenant and its first admin user, and records the
  restaurant's PayMongo credentials. No public self-serve signup yet.
- **Reference-guided rebuild.** The sibling repository
  `C:\code_area\Playground\longting-restaurant-order-mini-app` is a
  product and interaction reference, not QuickDish's technical
  foundation. QuickDish will not depend on WeChat APIs, APIFM, or the
  repository's generated `miniprogram_npm` files.
- **Open-source compliance.** The reference repository contains a Mulan
  PSL v2 root license, while its `package.json` declares ISC. If any
  source is copied rather than independently reimplemented, QuickDish
  must preserve the applicable copyright/patent/trademark/disclaimer
  notices, include the Mulan PSL v2 license, and record the copied files
  in third-party notices. No original branding or trademarks may be
  reused.

## Approaches considered

### Money-handling model (business-level, decided by the product owner)

- **Option A (CHOSEN): each restaurant uses its own payment account.**
  Funds flow straight to the restaurant via its own PayMongo merchant
  account; QuickDish charges a subscription out of band. Simplest build,
  and keeps QuickDish clear of BSP money-transmitter regulation.
- **Option B (rejected): platform collects, then pays out.** Enables
  per-order commission but makes QuickDish a money handler: settlement
  ledgers, payouts, disputes, and real regulatory exposure. Too big and
  too risky for V1.

### Build topology (decided by the product owner)

- **Approach 1 (CHOSEN): monorepo, two front ends + one API.**
  - Customer PWA (Next.js), anonymous.
  - Staff console (Next.js), login required, containing both admin and a
    focused kitchen view.
  - One Spring Boot API, PostgreSQL shared-schema multi-tenancy, SSE for
    the live kitchen board, PayMongo credentials per tenant.
  - Fewest moving parts, one deploy pipeline, and still a clean split
    between the public diner surface and the authenticated staff surface.
- **Approach 2 (rejected): three separate front-end apps** (customer,
  kitchen, admin). Faithful to `idea.md`'s split and independently
  deployable, but 3× the frontend scaffolding for an MVP where the same
  staff use kitchen and admin. The staff console can be split later if
  needed.
- **Approach 3 (rejected): BaaS shortcut (Supabase/Firebase).** Fast CRUD
  and realtime out of the box, but fights the team's Spring Boot strength,
  weakens control over per-tenant PayMongo flow and future SaaS billing,
  and gets awkward as tenancy grows.

### Existing open-source Mini Program (decided by the product owner)

The repository `C:\code_area\Playground\longting-restaurant-order-mini-app`
was evaluated after the initial design. It is a native WeChat Mini Program
last updated in May 2023. Its first-party source contains roughly 9,242
lines, 380 direct `wx.*` platform references, and 113 calls into
`apifm-wxapi`. It does not include its backend, restaurant administration,
or a kitchen board, and its payment flow uses WeChat Pay. It therefore
cannot directly serve the Philippine browser/PWA market.

- **Reference-guided rebuild (CHOSEN).** Preserve the QuickDish topology
  above and independently implement production TypeScript/React screens.
  Use the Mini Program to inform category navigation, menu/product cards,
  quick-add behavior, modifier selection, cart quantity controls, QR table
  entry, order summaries, and order-status presentation.
- **Enhance the native Mini Program (rejected).** Replacing its backend and
  payment code would still leave diners dependent on WeChat and would not
  produce the required web PWA.
- **Migrate to Taro/uni-app (rejected for V1).** A cross-platform rewrite
  could target both WeChat and web, but still requires substantial
  rewriting and introduces a framework that QuickDish does not need unless
  China becomes a target market.

The implementation should prefer independent reimplementation from
observed behavior. It may copy a small, clearly useful source fragment only
when doing so saves meaningful effort and the licensing obligations are
recorded. Product photos, restaurant branding, embedded identifiers/keys,
APIFM integration code, and vendored/generated dependencies are not reused.

## The how, as decided

- **Stack.** Backend: Spring Boot + PostgreSQL. Front ends: Next.js /
  React (customer PWA and staff console). Payment gateway: PayMongo.
- **Multi-tenancy.** Shared schema; every tenant-owned row carries a
  `restaurant_id` (the tenant key). Every query is scoped by tenant. The
  tenant is derived from the authenticated staff user (staff side) or
  from the resolved table token (diner side) — never from a
  client-supplied id.
- **Table QR / token.** Production QR encodes an **opaque token**
  (`?scene=H7K92P`-style), not a readable table number. The backend
  resolves token → restaurant + table. Tokens are random and
  non-enumerable. Admin generates and can regenerate a table's QR.
- **Diner flow.** Scan → PWA loads menu for the resolved restaurant/table
  → browse by category → item detail (photo, description, price,
  quantity, notes) → cart → checkout → PayMongo payment → on confirmed
  payment, the order is created/finalized and pushed to the kitchen →
  diner sees order status.
- **Payment flow.** Backend creates the PayMongo payment intent/source
  using **that restaurant's** stored credentials, server-side. Diner
  completes payment (GCash/Maya/card/QR Ph). PayMongo calls the backend
  **webhook**; the webhook (verified by signature) marks payment `paid`
  and releases the order to the kitchen. The browser redirect is treated
  as a UX hint only, reconciled against webhook truth.
- **Per-tenant PayMongo accounts and webhook routing (my call).** Each
  restaurant has its own PayMongo merchant account, with its own secret
  key and its own webhook signing secret, both stored per tenant
  (encrypted at rest). QuickDish exposes a single webhook endpoint; each
  incoming event is mapped back to its tenant through the payment record
  QuickDish created for it (provider transaction id → `payments` →
  `restaurant_id`) and its signature is verified using **that tenant's**
  signing secret. This keeps Option A intact: money settles directly to
  each restaurant's own account.
- **Modifiers.** A product owns zero or more modifier groups; each group
  has options with an optional price delta (centavos). Group selection
  may be required or optional. A placed `order_item` records the chosen
  options and their prices so the historical total is preserved even if
  the menu changes later.
- **Kitchen board.** Live view of paid orders for the tenant; new orders
  arrive via **SSE**. Staff move an order Accept → Preparing → Ready →
  Completed. Each transition is persisted and timestamped.
- **Admin.** Login; CRUD for categories and products (name, description,
  price, photo, availability); table management; QR generation/regenerate;
  orders list with status and payment status.
- **Auth.** Staff authenticate with email + password; backend issues a
  JWT carrying the user's restaurant (tenant) and role. Diners are
  anonymous. (Keycloak is intentionally not used for V1.)
- **Roles.** At least `ADMIN` (full restaurant management) and `KITCHEN`
  (order board + status transitions). A single user may hold both for a
  small restaurant.
- **Data model (from `idea.md`, carried forward).** `restaurants`,
  `tables`, `categories`, `products`, `orders`, `order_items`,
  `payments`, plus a staff `users` table for auth, and modifier tables
  (`modifier_groups`, `modifier_options`) linked to `products` with the
  chosen options captured on `order_items`. `tables.qr_token` is the
  opaque token. `payments` records provider (`paymongo`), provider
  transaction id, amount, and status. Money amounts are stored in the
  smallest unit (centavos) to avoid float issues; currency is PHP.
- **Photos.** Product images are uploaded by admin and stored via object
  storage (e.g. S3-compatible) with URLs referenced from `products`.

## What's left to the builder

- Concrete PostgreSQL schema: exact columns, types, keys, indexes, and
  foreign keys for every table above, and how `restaurant_id` scoping is
  enforced (column + query filter, or Postgres row-level security).
- Exact REST API surface: resource paths, request/response shapes, status
  codes, and error format; the SSE endpoint contract for the kitchen.
- The PayMongo integration specifics against their current API: which
  objects (payment intents, sources, links) are used for each method
  (GCash/Maya/card/QR Ph), webhook event handling, signature
  verification, and idempotency/retry handling.
- JWT details: library, token lifetime, refresh strategy, and password
  hashing choice.
- Front-end structure: routing, state management, component library, PWA
  manifest/offline behavior, and how the staff console separates the
  admin and kitchen views by role. The customer UX should use the selected
  Mini Program interactions as reference while following web accessibility,
  responsive-design, and touch-target conventions rather than reproducing
  WXML layouts literally.
- Order lifecycle edge cases: payment started but never completed,
  partial/failed payment, webhook arriving before/after the browser
  returns, duplicate webhooks, and order cancellation/refund (if any in
  V1).
- QR token generation scheme (length, charset, collision handling) and
  the printable QR asset format admin downloads.
- Deployment/hosting shape (containers, environments, where the Postgres
  and object storage live) and how per-tenant PayMongo credentials are
  stored and encrypted at rest.
- Testing strategy across the scan → order → pay → kitchen loop,
  including how PayMongo is exercised in test mode.

## Remaining assumptions (builder may proceed on these)

- Currency/locale: **PHP only, English UI**.
- Refunds/cancellations: **out of scope** for V1 — payment is final once
  paid. Any refund is handled by the restaurant directly in PayMongo,
  outside QuickDish.
- One branch per restaurant for V1 (the `idea.md` "branch" concept is
  deferred); multi-branch is a later feature.
