# QuickDish V1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a production-ready Philippine restaurant SaaS where diners scan a table QR code, browse and customize a menu, pay through the restaurant's PayMongo account, and send the confirmed paid order to a live kitchen board.

**Architecture:** Use one monorepo containing a Spring Boot modular monolith, a Next.js customer PWA, and a Next.js staff console. PostgreSQL stores all tenant-owned data in a shared schema with explicit `restaurant_id` scoping; Next.js route handlers act as browser-facing BFFs; PayMongo Hosted Checkout handles GCash, Maya, cards, and QR Ph without exposing merchant secrets or card data.

**Tech Stack:** Java 21, Spring Boot 4.2.0, Maven, PostgreSQL 17, Flyway, Spring Security, Spring Data JPA, Springdoc 3.2.1, Testcontainers, WireMock, Node.js 24, pnpm 12.21.0, Next.js 16.4.6, React 19.3.1, TypeScript 7.0.2, Tailwind CSS 4.3.5, TanStack Query 5.108.3, Zod 4.6.7, Vitest 5.1.1, Testing Library 16.3.3, Playwright 1.65.1, MinIO-compatible object storage, Docker Compose, Caddy.

**Spec:** `docs/superpowers/specs/2026-11-22-quickdish-design.md`

**Visual reference:** `mockups/quickdish-ui.png` and `.impeccable/surfaces/mockups-quickdish-diner-menu-v1-html.md`

## Global Constraints

- Customer ordering is a mobile-first web PWA; diners install nothing and do not log in.
- The QR contains one opaque, non-enumerable scene token; never expose a restaurant or table ID in the QR URL.
- Use PHP only in V1 and store every monetary amount as integer centavos (`long`/`bigint`), never floating point.
- Store timestamps as UTC instants and display restaurant-facing dates/times in `Asia/Manila` for V1.
- Display final VAT-inclusive prices; do not add a service-charge line, calculate a separate VAT line, or issue a QuickDish BIR receipt.
- Every payment creates one independent order; multiple diners at the same table may order independently; no table tab/session exists in V1.
- Each restaurant uses its own PayMongo account. QuickDish never holds, splits, transfers, or pays out diner funds.
- Use PayMongo Hosted Checkout with `card`, `gcash`, `paymaya`, and `qrph`; only enable methods active on that restaurant's account.
- Keep PayMongo secret keys and webhook secrets server-side, encrypted at rest; never return or log them.
- A browser success redirect never marks an order paid. Only a verified `checkout_session.payment.paid` webhook may release an order to the kitchen.
- Every tenant-owned query derives `restaurant_id` from the staff JWT or resolved scene token, never from request data.
- Staff roles are `ADMIN` and `KITCHEN`; restaurant data must remain isolated across users, APIs, SSE streams, and object-storage keys.
- V1 is English, one branch per restaurant, and has no refunds, cancellations, coupons, loyalty, reservations, delivery, reviews, memberships, or automated SaaS subscription billing.
- Customer and staff surfaces must meet WCAG 2.2 AA, preserve 44×44 CSS-pixel primary touch targets, and use the approved menu visual direction.
- Use the Longting Mini Program only as a behavior reference. Do not copy its APIFM integration, WeChat APIs, generated packages, credentials, branding, or images. If source is copied, add Mulan PSL v2 and the retained notices to `THIRD_PARTY_NOTICES.md`.
- Do not persist access or refresh tokens in `localStorage`; browser tokens belong in `HttpOnly`, `Secure`, `SameSite` cookies managed by the BFF.
- All POST/PUT/PATCH operations that create external payment state must be idempotent.

## Review Focus

- **Invalid, expired, or brute-forced scene token:** return the same non-disclosing 404 response and enforce public rate limits; pin this in Task 6.
- **Stale/tampered prices, unavailable products, or invalid modifier combinations:** ignore client prices, reprice from the tenant catalog, and reject unavailable/foreign choices; pin this in Task 7.
- **Duplicate, replayed, wrong-environment, or out-of-order PayMongo webhooks:** verify raw-body signature and timestamp, persist one inbox event, and transition payment/order exactly once; pin this in Task 9.
- **Two kitchen users transition the same order concurrently:** one legal transition succeeds and the stale request receives 409 without skipping a state; pin this in Task 10.
- **Browser returns before the webhook or payment is abandoned:** show Pending/Failed without exposing the order to the kitchen; pin this in Tasks 9 and 13.

---

## Planned Repository Structure

```text
QuickDish/
├── apps/
│   ├── customer-web/               # Anonymous menu, cart, checkout, order status PWA
│   └── staff-web/                  # Authenticated admin and kitchen console
├── packages/
│   ├── api-client/                 # OpenAPI-generated TypeScript types + fetch wrapper
│   └── ui/                         # Brand tokens and shared accessible primitives
├── services/
│   └── api/                        # Spring Boot modular monolith
│       └── src/main/java/ph/quickdish/api/
│           ├── common/             # errors, security, tenant context, encryption, clocks
│           ├── tenant/             # restaurant provisioning and PayMongo credentials
│           ├── identity/           # staff login, JWT, refresh-token rotation
│           ├── catalog/            # categories, products, modifiers, product images
│           ├── diningtable/        # table records, opaque scene tokens, QR assets
│           ├── ordering/           # pricing, pending orders, item snapshots, status history
│           ├── payment/            # gateway interface, PayMongo, webhook inbox/worker
│           └── kitchen/            # legal transitions and tenant-scoped SSE
├── contracts/openapi/quickdish.yaml
├── infra/caddy/Caddyfile
├── docs/runbooks/
├── compose.yaml
├── package.json
└── pnpm-workspace.yaml
```

The backend is a modular monolith, not a collection of microservices. Package boundaries are enforced by ArchUnit; each package exposes application services and DTOs rather than JPA entities. During execution, each Commit step stages only the files listed in that task's **Files** block before running the stated commit command.

---

### Task 1: Monorepo, Local Infrastructure, and CI Baseline

**Files:**
- Create: `.gitignore`, `.editorconfig`, `.env.example`, `package.json`, `pnpm-workspace.yaml`, `compose.yaml`
- Create: `apps/customer-web/package.json`, `apps/staff-web/package.json`, `packages/api-client/package.json`, `packages/ui/package.json`
- Create: `services/api/pom.xml`, `services/api/mvnw`, `services/api/mvnw.cmd`, `services/api/.mvn/wrapper/*`
- Create: `services/api/src/main/java/ph/quickdish/api/QuickDishApplication.java`
- Create: `services/api/src/main/resources/application.yml`, `application-local.yml`, `application-test.yml`
- Create: `scripts/verify-workspace.mjs`, `.github/workflows/ci.yml`
- Test: `services/api/src/test/java/ph/quickdish/api/QuickDishApplicationTest.java`

**Interfaces:**
- Produces: workspace commands `pnpm lint`, `pnpm test`, `pnpm build`, `pnpm e2e`; API health endpoint `/actuator/health`; local services `postgres:5432` and `minio:9000`.

- [ ] **Step 1: Write the workspace and API smoke tests**
  - `verify-workspace.mjs` asserts both Next apps and both packages appear in `pnpm-workspace.yaml`.
  - `QuickDishApplicationTest.contextLoads()` starts with Testcontainers PostgreSQL and verifies Flyway can connect.
- [ ] **Step 2: Run the smoke tests and confirm they fail because the workspace/API do not exist**
  - Run: `node scripts/verify-workspace.mjs && cd services/api && ./mvnw test -Dtest=QuickDishApplicationTest`
- [ ] **Step 3: Initialize Git when absent, then scaffold the root workspace, two Next.js apps, two packages, and Spring Boot service**
  - Use the versions in the plan header; enable strict TypeScript, App Router, ESLint, Tailwind, Maven Enforcer, Java 21, and reproducible dependency locks. Ignore `.superpowers/`, `.impeccable/review/`, build outputs, local secrets, and data volumes while keeping specs, plans, `PRODUCT.md`, and surface briefs tracked.
- [ ] **Step 4: Add local PostgreSQL and MinIO services with health checks and named volumes**
  - `.env.example` contains names only and safe local placeholders; no live credentials.
- [ ] **Step 5: Add CI jobs for backend tests, frontend lint/typecheck/unit tests, production builds, and Playwright artifact upload**
- [ ] **Step 6: Run the smoke tests and root build**
  - Run: `docker compose up -d postgres minio && node scripts/verify-workspace.mjs && cd services/api && ./mvnw test && cd ../.. && pnpm lint && pnpm test && pnpm build`
  - Expected: all commands exit 0.
- [ ] **Step 7: Commit**
  - `git commit -m "chore: scaffold QuickDish monorepo"`

### Task 2: Database Schema and Enforced Tenant Boundary

**Files:**
- Create: `services/api/src/main/resources/db/migration/V1__tenant_identity.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/common/tenant/TenantId.java`
- Create: `services/api/src/main/java/ph/quickdish/api/common/tenant/TenantContext.java`
- Create: `services/api/src/main/java/ph/quickdish/api/common/tenant/TenantScoped.java`
- Create: `services/api/src/main/java/ph/quickdish/api/tenant/Restaurant.java`
- Create: `services/api/src/main/java/ph/quickdish/api/identity/StaffUser.java`
- Create: `services/api/src/test/java/ph/quickdish/api/common/tenant/TenantIsolationIT.java`
- Create: `services/api/src/test/java/ph/quickdish/api/architecture/ModuleBoundaryTest.java`

**Interfaces:**
- Produces: `record TenantId(UUID value)`, `TenantContext.requireTenantId()`, `TenantContext.runAs(TenantId, Supplier<T>)`, tenant-scoped repository convention `...ByIdAndRestaurantId(...)`.

- [ ] **Step 1: Write failing tenant-isolation and architecture tests**
  - Assert a repository call under tenant A cannot load tenant B's row.
  - Assert packages outside a feature cannot access another feature's JPA entity/repository package.
- [ ] **Step 2: Run the tests and verify missing schema/types cause failure**
  - Run: `cd services/api && ./mvnw test -Dtest=TenantIsolationIT,ModuleBoundaryTest`
- [ ] **Step 3: Add `restaurants`, `staff_users`, and `staff_refresh_tokens` tables**
  - Every tenant-owned unique key includes `restaurant_id`; UUID primary keys; UTC timestamps; globally unique normalized restaurant slug; case-insensitive unique staff email per tenant.
- [ ] **Step 4: Implement tenant context and scoped repositories**
  - Reject an absent tenant context rather than falling back to an unscoped query.
- [ ] **Step 5: Add structured RFC 9457 error handling**
  - Create `common/web/ApiProblemHandler.java`; include `type`, `title`, `status`, `detail`, `instance`, and request ID; never include stack traces or tenant IDs.
- [ ] **Step 6: Run tests**
  - Run: `cd services/api && ./mvnw test`
  - Expected: tenant-isolation and module-boundary tests pass.
- [ ] **Step 7: Commit**
  - `git commit -m "feat(api): establish tenant-isolated data foundation"`

### Task 3: Operator Provisioning and Encrypted Restaurant Credentials

**Files:**
- Create: `services/api/src/main/resources/db/migration/V2__restaurant_credentials.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/common/crypto/AesGcmCredentialCipher.java`
- Create: `services/api/src/main/java/ph/quickdish/api/tenant/RestaurantPaymentCredential.java`
- Create: `services/api/src/main/java/ph/quickdish/api/tenant/RestaurantProvisioningService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/tenant/InternalRestaurantController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/common/security/OperatorKeyFilter.java`
- Create: `scripts/provision-restaurant.ps1`
- Modify: `contracts/openapi/quickdish.yaml`
- Test: `services/api/src/test/java/ph/quickdish/api/tenant/RestaurantProvisioningIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/common/crypto/AesGcmCredentialCipherTest.java`

**Interfaces:**
- Produces: `RestaurantProvisioningService.provision(ProvisionRestaurantCommand) -> ProvisionedRestaurant`; `CredentialCipher.encrypt(String) -> EncryptedValue`; `CredentialCipher.decrypt(EncryptedValue) -> String`.
- Produces endpoints: `POST /api/internal/v1/restaurants` and `PUT /api/internal/v1/restaurants/{id}/paymongo-credentials`.

- [ ] **Step 1: Write failing encryption and provisioning tests**
  - Assert ciphertext differs for repeated encryption of the same key, decrypts correctly, and fails after tampering.
  - Assert provisioning creates one restaurant and first `ADMIN`, hashes the password, and never returns credentials.
- [ ] **Step 2: Verify tests fail**
  - Run: `cd services/api && ./mvnw test -Dtest=AesGcmCredentialCipherTest,RestaurantProvisioningIT`
- [ ] **Step 3: Add credential schema and AES-256-GCM implementation**
  - Store ciphertext, nonce, key version, environment (`TEST`/`LIVE`), enabled methods (`card`, `gcash`, `paymaya`, `qrph`), webhook endpoint ID, and webhook secret ciphertext. Read the master key from `QUICKDISH_CREDENTIAL_MASTER_KEY`.
- [ ] **Step 4: Implement constant-time operator-key authentication**
  - Internal endpoints require `X-Operator-Key`; disable them when `QUICKDISH_OPERATOR_KEY` is absent.
- [ ] **Step 5: Implement idempotent tenant provisioning and the interactive PowerShell helper**
  - The helper prompts without echoing secrets and sends them only over HTTPS.
- [ ] **Step 6: Run focused and full API tests**
  - Run: `cd services/api && ./mvnw test`
- [ ] **Step 7: Commit**
  - `git commit -m "feat(api): provision restaurants and encrypt payment credentials"`

### Task 4: Staff Authentication, Refresh Rotation, and Role Enforcement

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/identity/StaffRole.java`
- Create: `services/api/src/main/java/ph/quickdish/api/identity/CurrentStaff.java`
- Create: `services/api/src/main/java/ph/quickdish/api/identity/StaffAuthService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/identity/StaffAuthController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/common/security/JwtService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/common/security/SecurityConfiguration.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Test: `services/api/src/test/java/ph/quickdish/api/identity/StaffAuthIT.java`

**Interfaces:**
- Produces: `POST /api/staff/v1/auth/login`, `/refresh`, `/logout`; login body `{restaurantSlug, email, password}`; `record CurrentStaff(UUID userId, TenantId restaurantId, Set<StaffRole> roles)`.
- Produces response `StaffSession(accessToken, refreshToken, expiresInSeconds, StaffProfile)` for server-to-server BFF consumption only.

- [ ] **Step 1: Write failing authentication tests**
  - Assert Argon2id password verification, tenant/roles in access-token claims, 15-minute access expiry, 30-day refresh expiry, refresh rotation, replay revocation, disabled-user rejection, `ADMIN`/`KITCHEN` endpoint authorization, and 429 after five failed logins for the same IP/restaurant/email in 15 minutes.
- [ ] **Step 2: Run and verify failure**
  - Run: `cd services/api && ./mvnw test -Dtest=StaffAuthIT`
- [ ] **Step 3: Implement staff authentication, signed JWT access tokens, and bounded login throttling**
  - Hash refresh tokens in PostgreSQL; rotate on every refresh; revoke the token family when an already-used refresh token is presented. Key the in-memory V1 throttle by trusted client IP plus normalized restaurant slug/email and reset it after a successful login.
- [ ] **Step 4: Configure stateless API security and tenant context extraction**
  - Derive tenant only from validated JWT claims; redact token values from logs.
- [ ] **Step 5: Run tests**
  - Run: `cd services/api && ./mvnw test`
- [ ] **Step 6: Commit**
  - `git commit -m "feat(api): add tenant-aware staff authentication"`

### Task 5: Catalog, Modifiers, and Product Image Storage

**Files:**
- Create: `services/api/src/main/resources/db/migration/V3__catalog.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/Category.java`
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/Product.java`
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/ModifierGroup.java`
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/ModifierOption.java`
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/StaffCatalogController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/ProductImageService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/ProductImageController.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Test: `services/api/src/test/java/ph/quickdish/api/catalog/CatalogIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/catalog/ProductImageIT.java`

**Interfaces:**
- Produces: tenant-scoped category/product CRUD; `PATCH /api/staff/v1/products/{id}/availability`; `POST /api/staff/v1/product-images` multipart.
- Produces: `CatalogService.getPublishedMenu(TenantId) -> PublishedMenu` with `menuVersion` and only available categories/products/options. Every catalog mutation increments the tenant's monotonic `menuVersion`.

- [ ] **Step 1: Write failing catalog tests**
  - Cover ordering, fixed centavo prices, required/optional single- or multi-select groups, option price deltas, tenant isolation, unavailable products, duplicate display positions, and deleting an in-use option without changing historical orders.
- [ ] **Step 2: Write failing image-boundary tests**
  - Accept JPEG/PNG/WebP up to 5 MiB after magic-byte validation; reject executable/polyglot payloads and foreign object keys.
- [ ] **Step 3: Run tests and verify failure**
  - Run: `cd services/api && ./mvnw test -Dtest=CatalogIT,ProductImageIT`
- [ ] **Step 4: Implement catalog migration, entities, immutable API DTO records, and services**
  - Product and option deletion is soft deletion once referenced by an order snapshot.
- [ ] **Step 5: Implement MinIO/S3 image upload**
  - Object key format: `restaurants/{restaurantId}/products/{uuid}.{ext}`; strip client filenames; return an application URL, not storage credentials.
- [ ] **Step 6: Run API tests**
  - Run: `cd services/api && ./mvnw test`
- [ ] **Step 7: Commit**
  - `git commit -m "feat(api): add tenant catalog and product images"`

### Task 6: Tables, Opaque Scene Tokens, QR Assets, and Public Menu

**Files:**
- Create: `services/api/src/main/resources/db/migration/V4__dining_tables.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/diningtable/DiningTable.java`
- Create: `services/api/src/main/java/ph/quickdish/api/diningtable/SceneTokenService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/diningtable/TableService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/diningtable/StaffTableController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/diningtable/PublicMenuController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/common/web/PublicRateLimitFilter.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Test: `services/api/src/test/java/ph/quickdish/api/diningtable/SceneTokenIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/diningtable/PublicMenuIT.java`

**Interfaces:**
- Produces: `SceneTokenService.issue() -> SceneToken`; `SceneTokenService.resolve(String) -> Optional<TableResolution>`; token is 192 random bits encoded Base64URL without padding.
- Produces: `GET/POST/PATCH /api/staff/v1/tables`, `POST /api/staff/v1/tables/{id}/regenerate-token`, `GET /api/staff/v1/tables/{id}/qr.svg`, `GET /api/public/v1/tables/{scene}/menu`.

- [ ] **Step 1: Write failing scene-token tests**
  - Assert 32-character non-enumerable token, SHA-256 lookup hash, encrypted recoverable token for QR re-download, collision retry, old-token invalidation on regeneration, and no restaurant/table identifier in the URL.
- [ ] **Step 2: Add Review Focus tests for invalid-token behavior**
  - Invalid, malformed, expired, and foreign tokens all return the same RFC problem 404; repeated failures trigger 429 without disclosing whether a prefix exists.
- [ ] **Step 3: Run focused tests and verify failure**
  - Run: `cd services/api && ./mvnw test -Dtest=SceneTokenIT,PublicMenuIT`
- [ ] **Step 4: Implement tables, scene resolution, QR SVG generation, and public menu projection**
  - QR target format: `${CUSTOMER_BASE_URL}/t/{scene}`; use a high error-correction level and include the table label outside the encoded payload. Return `menuVersion` and an equivalent HTTP `ETag` so the PWA can invalidate stale carts.
- [ ] **Step 5: Implement bounded public rate limiting**
  - Key by normalized client IP plus token hash; trust forwarded headers only from configured reverse-proxy CIDRs.
- [ ] **Step 6: Run all API tests**
  - Run: `cd services/api && ./mvnw test`
- [ ] **Step 7: Commit**
  - `git commit -m "feat(api): add secure table QR menu entry"`

### Task 7: Server-Side Pricing and Pending Order Creation

**Files:**
- Create: `services/api/src/main/resources/db/migration/V5__orders.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/Order.java`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/OrderItem.java`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/OrderItemModifier.java`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/OrderStatus.java`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/OrderStatusEvent.java`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/OrderPricingService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderStatusController.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Test: `services/api/src/test/java/ph/quickdish/api/ordering/OrderPricingTest.java`
- Test: `services/api/src/test/java/ph/quickdish/api/ordering/CheckoutIT.java`

**Interfaces:**
- Consumes: `SceneTokenService.resolve`, catalog repositories.
- Produces: `OrderPricingService.price(TableResolution, CheckoutItems) -> PricedOrder`; `CheckoutService.start(StartCheckoutCommand) -> PendingCheckout`.
- Produces: `GET /api/public/v1/orders/{publicId}` requiring `X-Order-Token`; return order/table/status timeline only when the token hash matches that order.

- [ ] **Step 1: Write failing pricing tests**
  - Assert `total = Σ quantity × (snapshotted unit price + selected option deltas)` in centavos; enforce quantity 1–99 and note length 0–500.
- [ ] **Step 2: Add Review Focus tampering tests**
  - Client-supplied price is absent/ignored; reject unavailable products, products/options from another tenant, missing required groups, too many selections, duplicate options, and stale deleted options.
- [ ] **Step 3: Write failing idempotency and order-number tests**
  - Repeating the same `(restaurant_id, clientRequestId)` returns the same pending order; reusing the key with different items returns 409; concurrent orders for one restaurant receive distinct `YYYYMMDD-NNNN` values.
- [ ] **Step 4: Run tests and verify failure**
  - Run: `cd services/api && ./mvnw test -Dtest=OrderPricingTest,CheckoutIT`
- [ ] **Step 5: Implement pending orders, immutable item/modifier snapshots, token-protected status lookup, and readable order numbers**
  - Initial status is `AWAITING_PAYMENT`; create a random 256-bit order-status token, store only its hash, return plaintext once to the BFF, and return the same non-disclosing 404 for a wrong order/token pair.
  - Generate a transaction-safe per-restaurant daily order number in `YYYYMMDD-NNNN` format using `restaurant_daily_order_counters`; concurrent checkouts must receive distinct numbers.
- [ ] **Step 6: Run all API tests**
  - Run: `cd services/api && ./mvnw test`
- [ ] **Step 7: Commit**
  - `git commit -m "feat(api): price and create payment-pending table orders"`

### Task 8: Payment Gateway Port and PayMongo Hosted Checkout

**Files:**
- Create: `services/api/src/main/resources/db/migration/V6__payments.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/Payment.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PaymentStatus.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PaymentEnvironment.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PaymentGateway.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PayMongoGateway.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/FakePaymentGateway.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PaymentCheckoutService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/PublicCheckoutController.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Test: `services/api/src/test/java/ph/quickdish/api/payment/PayMongoGatewayTest.java`
- Test: `services/api/src/test/java/ph/quickdish/api/payment/PaymentCheckoutIT.java`

**Interfaces:**
- Consumes: `PendingCheckout`, encrypted per-tenant PayMongo secret key.
- Produces: `PaymentGateway.createHostedCheckout(CreateHostedCheckoutCommand) -> HostedCheckoutSession(providerSessionId, checkoutUrl, expiresAt)`.
- Produces: `POST /api/public/v1/tables/{scene}/checkout` with `clientRequestId: UUID` and item `{productId, quantity, note, modifierOptionIds}`.
- PayMongo call: `POST https://api.paymongo.com/v2/checkout_sessions`; Basic auth username is the tenant secret key; send PHP centavo line items, `reference_number=orderNumber`, order/restaurant IDs in metadata, success/cancel URLs, `pass_on_fees=false`, `send_email_receipt=false`, and `payment_method_types=["card","gcash","paymaya","qrph"]` filtered by tenant configuration.
- Produces browser-facing checkout result `CheckoutStart(orderPublicId, orderAccessToken, checkoutUrl, amountCentavos, currency)`; the customer BFF stores `orderAccessToken` in an HttpOnly cookie and omits it from browser JSON.

- [ ] **Step 1: Write failing WireMock contract tests**
  - Assert tenant A's key is used only for tenant A; authorization is redacted; request amounts equal server pricing; `pass_on_fees` and `send_email_receipt` are false; success stores `cs_*` and returns `CheckoutStart` without merchant credentials or provider payloads.
- [ ] **Step 2: Write failing PayMongo request-idempotency tests**
  - Use deterministic `Idempotency-Key: quickdish:checkout:{orderId}`; transport retry returns the original session and never inserts a second payment.
- [ ] **Step 3: Run and verify failure**
  - Run: `cd services/api && ./mvnw test -Dtest=PayMongoGatewayTest,PaymentCheckoutIT`
- [ ] **Step 4: Implement the gateway using Spring `RestClient` and per-request Basic auth**
  - Set connect/read timeouts; map 4xx to safe checkout errors and 5xx/timeouts to retryable errors; never log response bodies containing payment data at INFO.
- [ ] **Step 5: Wire checkout so the pending order and payment record exist before the external call**
  - On recoverable retry, return the existing active checkout URL; never make an order kitchen-visible here.
- [ ] **Step 6: Add `FakePaymentGateway` only under `local-e2e`/test profiles**
- [ ] **Step 7: Run API tests**
  - Run: `cd services/api && ./mvnw test`
- [ ] **Step 8: Commit**
  - `git commit -m "feat(api): create tenant PayMongo hosted checkouts"`

### Task 9: Verified Webhook Inbox and Exactly-Once Payment Release

**Files:**
- Create: `services/api/src/main/resources/db/migration/V8__payment_webhook_inbox.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PayMongoSignatureVerifier.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PayMongoWebhookController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PaymentWebhookInboxService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PaymentWebhookWorker.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PaymentReconciliationJob.java`
- Test: `services/api/src/test/java/ph/quickdish/api/payment/PayMongoSignatureVerifierTest.java`
- Test: `services/api/src/test/java/ph/quickdish/api/payment/PayMongoWebhookIT.java`

**Interfaces:**
- Produces: `POST /api/webhooks/paymongo/test` and `/live`, consuming the untouched raw request bytes and `Paymongo-Signature` header.
- Produces: `PayMongoSignatureVerifier.verify(rawBody, header, webhookSecret, expectedMode, now) -> VerificationResult`.
- Produces transaction: verified `checkout_session.payment.paid` changes `payments.PENDING -> PAID` and `orders.AWAITING_PAYMENT -> NEW`, then emits one domain event.

- [ ] **Step 1: Write failing signature tests from fixed fixtures**
  - Parse `t`, `te`, `li`; compute HMAC-SHA256 over `{timestamp}.{rawBody}`; compare in constant time; reject malformed signatures and timestamps outside ±5 minutes.
- [ ] **Step 2: Add Review Focus webhook tests**
  - Duplicate event ID, replay, wrong mode, invalid signature, unknown event type, delayed duplicate, and concurrent delivery do not double-release an order; unknown valid events return 200 and are ignored.
- [ ] **Step 3: Add pending/abandonment tests**
  - Success redirect does nothing; unpaid/failed/stale payments remain invisible to kitchen queries; reconciliation records failures without converting them to paid.
- [ ] **Step 4: Run and verify failure**
  - Run: `cd services/api && ./mvnw test -Dtest=PayMongoSignatureVerifierTest,PayMongoWebhookIT`
- [ ] **Step 5: Implement tenant lookup from the untrusted session/reference solely to select the candidate secret, then verify before processing**
  - Do not mutate state or emit logs containing payload fields before verification.
- [ ] **Step 6: Persist a durable inbox row before returning 200 and process it asynchronously**
  - Unique `(restaurant_id, provider_event_id)`; worker claims rows with `FOR UPDATE SKIP LOCKED`; failed workers retry with bounded backoff and retain diagnostics without secrets.
- [ ] **Step 7: Run all API tests**
  - Run: `cd services/api && ./mvnw test`
- [ ] **Step 8: Commit**
  - `git commit -m "feat(api): verify and process PayMongo webhooks exactly once"`

### Task 10: Kitchen Workflow, Optimistic Concurrency, and Tenant SSE

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/kitchen/OrderTransitionService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/kitchen/KitchenOrderController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/kitchen/TenantOrderEventBroker.java`
- Create: `services/api/src/main/java/ph/quickdish/api/kitchen/KitchenEventController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/ordering/StaffOrderController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/payment/StaffPaymentController.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Test: `services/api/src/test/java/ph/quickdish/api/kitchen/OrderTransitionIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/kitchen/KitchenSseIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/ordering/StaffOrderQueryIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/payment/StaffPaymentQueryIT.java`

**Interfaces:**
- Produces legal state chain `NEW -> ACCEPTED -> PREPARING -> READY -> COMPLETED`.
- Produces: `GET /api/staff/v1/kitchen/orders`, `POST /api/staff/v1/kitchen/orders/{id}/transitions` body `{expectedVersion, targetStatus}`, and `GET /api/staff/v1/kitchen/events` as `text/event-stream`.
- Produces paginated tenant-scoped `GET /api/staff/v1/orders`, `GET /api/staff/v1/orders/{id}`, and `GET /api/staff/v1/payments`; filters accept only documented status/date/page parameters and responses expose masked provider identifiers, never credentials or raw webhook payloads.
- SSE event: `{eventId, type, orderId, orderNumber, tableNumber, status, version, occurredAt}`; first event after connect is `snapshot-required`.

- [ ] **Step 1: Write failing transition-matrix tests**
  - Assert only the next state is allowed, only paid orders transition, each success appends a timestamped status event, and `KITCHEN`/`ADMIN` may act.
- [ ] **Step 2: Add Review Focus concurrency test**
  - Two requests with the same `expectedVersion`: one returns 200 and one returns 409; final state advances exactly once.
- [ ] **Step 3: Write failing SSE isolation/reconnect and staff-query tests**
  - Tenant A never receives tenant B events or list rows; disconnect removes emitter; reconnect receives `snapshot-required`; heartbeat comments prevent idle proxy timeout; order/payment paging and filters remain tenant-scoped and mask provider identifiers.
- [ ] **Step 4: Run and verify failure**
  - Run: `cd services/api && ./mvnw test -Dtest=OrderTransitionIT,KitchenSseIT,StaffOrderQueryIT,StaffPaymentQueryIT`
- [ ] **Step 5: Implement optimistic locking and in-process tenant event broker**
  - V1 runs one API replica. Reconnect always refetches the board, so missed transient events cannot lose persisted orders. Document the one-replica limit for later Redis/Postgres fan-out.
- [ ] **Step 6: Run all API tests**
  - Run: `cd services/api && ./mvnw test`
- [ ] **Step 7: Commit**
  - `git commit -m "feat(api): add live tenant-isolated kitchen workflow"`

### Task 11: OpenAPI Client and Shared UI Foundation

**Files:**
- Modify: `contracts/openapi/quickdish.yaml`
- Create: `packages/api-client/src/generated/schema.d.ts`
- Create: `packages/api-client/src/client.ts`, `packages/api-client/src/index.ts`
- Create: `packages/ui/src/styles/tokens.css`
- Create: `packages/ui/src/Button.tsx`
- Create: `packages/ui/src/Field.tsx`
- Create: `packages/ui/src/StatusBadge.tsx`
- Create: `packages/ui/src/Money.tsx`
- Create: `packages/ui/src/index.ts`
- Test: `packages/api-client/src/client.test.ts`
- Test: `packages/ui/src/components.test.tsx`

**Interfaces:**
- Consumes: checked-in OpenAPI contract from Tasks 3–10.
- Produces: `createApiClient({baseUrl, getAccessToken, fetchImpl})`; shared `formatPhp(centavos) -> string`; brand variables matching the approved screenshot (`--qd-green`, `--qd-mango`, cool paper/ink/state colors).

- [ ] **Step 1: Write failing client and UI tests**
  - Assert RFC problem parsing, request ID forwarding, no token logging, `formatPhp(43500) === "₱435.00"`, keyboard focus visibility, and accessible button names.
- [ ] **Step 2: Run and verify failure**
  - Run: `pnpm --filter @quickdish/api-client test && pnpm --filter @quickdish/ui test`
- [ ] **Step 3: Generate TypeScript types with `openapi-typescript` and add a CI drift check**
  - `pnpm generate:api` must leave a clean diff after generation.
- [ ] **Step 4: Implement the fetch wrapper and minimal shared primitives**
  - Keep domain-specific menu/admin components in their apps; the shared package contains only stable tokens and primitives.
- [ ] **Step 5: Run package tests, typecheck, and accessibility checks**
  - Run: `pnpm --filter @quickdish/api-client test && pnpm --filter @quickdish/ui test && pnpm lint`
- [ ] **Step 6: Commit**
  - `git commit -m "feat(web): add typed API client and QuickDish UI foundation"`

### Task 12: Customer PWA Menu, Modifiers, and Session Cart

**Files:**
- Create: `apps/customer-web/src/app/t/[scene]/page.tsx`
- Create: `apps/customer-web/src/app/t/[scene]/loading.tsx`, `error.tsx`, `not-found.tsx`
- Create: `apps/customer-web/src/app/api/menu/[scene]/route.ts`
- Create: `apps/customer-web/src/features/menu/MenuScreen.tsx`
- Create: `apps/customer-web/src/features/menu/CategoryRail.tsx`
- Create: `apps/customer-web/src/features/menu/DishRow.tsx`
- Create: `apps/customer-web/src/features/menu/ModifierSheet.tsx`
- Create: `apps/customer-web/src/features/cart/CartProvider.tsx`
- Create: `apps/customer-web/src/features/cart/cart-reducer.ts`
- Create: `apps/customer-web/src/features/cart/CartDock.tsx`
- Create: `apps/customer-web/src/features/cart/CartSheet.tsx`
- Create: `apps/customer-web/src/lib/customer-api.ts`
- Create: `apps/customer-web/src/app/manifest.ts`, `public/icons/*`
- Test: `apps/customer-web/src/features/menu/MenuScreen.test.tsx`
- Test: `apps/customer-web/src/features/cart/cart-reducer.test.ts`

**Interfaces:**
- Consumes: public menu DTO and shared UI/API client.
- Produces: cart item `{productId, productName, unitPriceCentavos, quantity, note, selectedModifiers[]}` persisted to `sessionStorage` key `quickdish.cart.{scene}.{menuVersion}`.

- [ ] **Step 1: Write failing cart reducer tests**
  - Add/remove/set quantity, same-product modifier combinations remain separate lines, totals use centavos, quantity stays 1–99, and a menu-version change invalidates stale cart data.
- [ ] **Step 2: Write failing menu interaction tests**
  - Table/restaurant identity is visible; categories work by keyboard/touch; required modifiers block Add; unavailable items cannot be added; cart badge/total match visible lines.
- [ ] **Step 3: Run and verify failure**
  - Run: `pnpm --filter customer-web test`
- [ ] **Step 4: Implement the PWA screen from `mockups/quickdish-ui.png`**
  - Preserve the bottle-green header, table chip, search, fixed category rail, dense dish rows, mango cart dock, 44×44 controls, safe-area padding, scrollable dish list, and Familjen Grotesk through `next/font`.
- [ ] **Step 5: Implement same-origin menu BFF route**
  - Validate `scene` with Zod; proxy only the public menu operation; pass/return request IDs and safe RFC problems.
- [ ] **Step 6: Add responsive and accessibility tests at 320, 390, and 430 CSS pixels**
  - No horizontal clipping; focus order matches reading order; reduced motion is respected.
- [ ] **Step 7: Run tests and production build**
  - Run: `pnpm --filter customer-web test && pnpm --filter customer-web build`
- [ ] **Step 8: Commit**
  - `git commit -m "feat(customer): build QR menu and session cart"`

### Task 13: Customer Checkout, Hosted Payment Return, and Order Status

**Files:**
- Create: `apps/customer-web/src/app/t/[scene]/checkout/page.tsx`
- Create: `apps/customer-web/src/app/order/[orderId]/page.tsx`
- Create: `apps/customer-web/src/app/order/[orderId]/return/page.tsx`
- Create: `apps/customer-web/src/app/api/checkout/[scene]/route.ts`
- Create: `apps/customer-web/src/app/api/orders/[orderId]/route.ts`
- Create: `apps/customer-web/src/features/checkout/CheckoutSummary.tsx`
- Create: `apps/customer-web/src/features/checkout/PaymentRedirect.tsx`
- Create: `apps/customer-web/src/features/order/OrderStatus.tsx`
- Create: `apps/customer-web/src/features/order/OrderTimeline.tsx`
- Test: `apps/customer-web/src/features/checkout/CheckoutSummary.test.tsx`
- Test: `apps/customer-web/src/features/order/OrderStatus.test.tsx`

**Interfaces:**
- Consumes: checkout endpoint and public order-status endpoint with `X-Order-Token`.
- Produces: dynamically named BFF-only cookie `qd_order_{orderId}` with `HttpOnly; Secure; SameSite=Lax; Path=/; Max-Age=86400`, containing the one-time returned order token; browser receives only `{orderId, checkoutUrl}`.

- [ ] **Step 1: Write failing checkout tests**
  - Display server-repriced total, prevent duplicate taps with one `clientRequestId`, reject a changed quote visibly, preserve cart on gateway failure, and clear cart only after paid status.
- [ ] **Step 2: Add Review Focus return-before-webhook tests**
  - Return page displays `Payment pending` until the status API says `PAID/NEW`; it never says successful based only on query parameters; abandoned checkout offers Resume payment without creating another order.
- [ ] **Step 3: Run and verify failure**
  - Run: `pnpm --filter customer-web test`
- [ ] **Step 4: Implement checkout BFF and secure order-token cookie**
  - Validate that `checkoutUrl` host is exactly PayMongo's approved checkout host before redirecting.
- [ ] **Step 5: Implement status polling**
  - Poll every 5 seconds while visible, back off after 2 minutes, stop at `COMPLETED`/terminal payment failure, and refetch immediately on `visibilitychange`.
- [ ] **Step 6: Add status states**
  - `AWAITING_PAYMENT`, `PAYMENT_FAILED`, `NEW`, `ACCEPTED`, `PREPARING`, `READY`, `COMPLETED`; copy names recovery/action rather than showing internal codes.
- [ ] **Step 7: Run tests and production build**
  - Run: `pnpm --filter customer-web test && pnpm --filter customer-web build`
- [ ] **Step 8: Commit**
  - `git commit -m "feat(customer): add hosted checkout and truthful order status"`

### Task 14: Staff BFF Authentication and Console Shell

**Files:**
- Create: `apps/staff-web/src/app/login/page.tsx`
- Create: `apps/staff-web/src/app/(protected)/layout.tsx`
- Create: `apps/staff-web/src/proxy.ts`
- Create: `apps/staff-web/src/app/api/auth/login/route.ts`
- Create: `apps/staff-web/src/app/api/auth/refresh/route.ts`
- Create: `apps/staff-web/src/app/api/auth/logout/route.ts`
- Create: `apps/staff-web/src/lib/backend-proxy.ts`
- Create: `apps/staff-web/src/lib/staff-session.ts`
- Create: `apps/staff-web/src/components/AppShell.tsx`
- Create: `apps/staff-web/src/components/PrimaryNav.tsx`
- Create: `apps/staff-web/src/components/UserMenu.tsx`
- Test: `apps/staff-web/src/lib/backend-proxy.test.ts`
- Test: `apps/staff-web/src/app/login/page.test.tsx`

**Interfaces:**
- Consumes: backend staff auth endpoints.
- Produces: cookies `qd_staff_access` and `qd_staff_refresh` (`HttpOnly`, `Secure`, `SameSite=Strict`); `backendProxy(request, allowedOperation)` refreshes once on backend 401 and never accepts an arbitrary upstream URL.

- [ ] **Step 1: Write failing BFF security tests**
  - Tokens never appear in browser JSON/HTML/localStorage; cookie flags are correct; invalid `Origin` on mutation returns 403; refresh retries once; logout clears both cookies.
- [ ] **Step 2: Write failing role-navigation tests**
  - `ADMIN` sees Menu/Tables/Orders/Payments/Kitchen; `KITCHEN` sees Kitchen only; direct forbidden routes return 403.
- [ ] **Step 3: Run and verify failure**
  - Run: `pnpm --filter staff-web test`
- [ ] **Step 4: Implement login, BFF session helpers, Next.js Proxy, and responsive shell**
  - Do not decode an unverified JWT in client code for authorization; use the authenticated profile returned through the BFF.
- [ ] **Step 5: Run tests and production build**
  - Run: `pnpm --filter staff-web test && pnpm --filter staff-web build`
- [ ] **Step 6: Commit**
  - `git commit -m "feat(staff): add secure staff session and role-aware shell"`

### Task 15: Restaurant Admin for Menu, Tables, Orders, and Payments

**Files:**
- Create: `apps/staff-web/src/app/(protected)/menu/page.tsx`
- Create: `apps/staff-web/src/app/(protected)/categories/page.tsx`
- Create: `apps/staff-web/src/app/(protected)/tables/page.tsx`
- Create: `apps/staff-web/src/app/(protected)/orders/page.tsx`
- Create: `apps/staff-web/src/app/(protected)/payments/page.tsx`
- Create: `apps/staff-web/src/app/api/catalog/[...path]/route.ts`
- Create: `apps/staff-web/src/app/api/tables/[...path]/route.ts`
- Create: `apps/staff-web/src/app/api/orders/[...path]/route.ts`
- Create: `apps/staff-web/src/app/api/payments/[...path]/route.ts`
- Create: `apps/staff-web/src/features/catalog/ProductTable.tsx`
- Create: `apps/staff-web/src/features/catalog/ProductForm.tsx`
- Create: `apps/staff-web/src/features/catalog/ModifierEditor.tsx`
- Create: `apps/staff-web/src/features/catalog/AvailabilityToggle.tsx`
- Create: `apps/staff-web/src/features/tables/TableList.tsx`
- Create: `apps/staff-web/src/features/tables/TableForm.tsx`
- Create: `apps/staff-web/src/features/tables/QrDownloadDialog.tsx`
- Create: `apps/staff-web/src/features/orders/OrderList.tsx`
- Create: `apps/staff-web/src/features/payments/PaymentList.tsx`
- Test: `apps/staff-web/src/features/catalog/ProductForm.test.tsx`
- Test: `apps/staff-web/src/features/tables/TableList.test.tsx`

**Interfaces:**
- Consumes: staff catalog/table/order/payment APIs through explicit BFF allowlists.
- Produces: product editor payload in centavos; QR SVG download; masked payment identifiers; paginated/filterable order/payment views.

- [ ] **Step 1: Write failing admin workflow tests**
  - Create/edit product with required and optional modifier groups, upload image, toggle availability, preserve validation input after API failure, and announce save status accessibly.
- [ ] **Step 2: Write failing table/QR tests**
  - Create table, download labeled SVG, require confirmation before token regeneration, and explain that regeneration invalidates the printed old QR.
- [ ] **Step 3: Write failing order/payment list tests**
  - Filters, pagination, empty/error/loading states, PHP formatting, and no secret/provider payload exposure.
- [ ] **Step 4: Run and verify failure**
  - Run: `pnpm --filter staff-web test`
- [ ] **Step 5: Implement explicit resource BFFs and admin screens**
  - Enforce per-handler HTTP method and backend path allowlists; reject path traversal and unknown operations.
- [ ] **Step 6: Run tests and production build**
  - Run: `pnpm --filter staff-web test && pnpm --filter staff-web build`
- [ ] **Step 7: Commit**
  - `git commit -m "feat(staff): add restaurant administration workflows"`

### Task 16: Live Kitchen Board

**Files:**
- Create: `apps/staff-web/src/app/(protected)/kitchen/page.tsx`
- Create: `apps/staff-web/src/app/api/kitchen/orders/route.ts`
- Create: `apps/staff-web/src/app/api/kitchen/events/route.ts`
- Create: `apps/staff-web/src/features/kitchen/KitchenBoard.tsx`
- Create: `apps/staff-web/src/features/kitchen/OrderColumn.tsx`
- Create: `apps/staff-web/src/features/kitchen/OrderTicket.tsx`
- Create: `apps/staff-web/src/features/kitchen/useKitchenEvents.ts`
- Test: `apps/staff-web/src/features/kitchen/KitchenBoard.test.tsx`
- Test: `apps/staff-web/src/features/kitchen/useKitchenEvents.test.ts`

**Interfaces:**
- Consumes: kitchen snapshot, transition endpoint, and SSE through a BFF that adds the backend JWT.
- Produces columns `NEW`, `ACCEPTED/PREPARING`, `READY`; `useKitchenEvents()` reconnects and refetches on `snapshot-required` or stream loss.

- [ ] **Step 1: Write failing board tests**
  - Paid order shows table/order/items/modifiers/notes/paid total; pending order never appears; action label always names the next state.
- [ ] **Step 2: Write failing SSE/reconnect tests**
  - New order inserts once, update moves rather than duplicates a ticket, stale version triggers snapshot refetch, disconnect shows a non-blocking Reconnecting state, and reconnect restores the board.
- [ ] **Step 3: Run and verify failure**
  - Run: `pnpm --filter staff-web test`
- [ ] **Step 4: Implement authenticated streaming BFF and kitchen UI**
  - Keep the response stream unbuffered; send heartbeat comments; use optimistic UI only after a transition request is accepted.
- [ ] **Step 5: Verify desktop/tablet accessibility**
  - Keyboard-operable actions, audible new-order notification opt-in, visible focus, no color-only status, and usable layout at 768/1024/1440 widths.
- [ ] **Step 6: Run tests and production build**
  - Run: `pnpm --filter staff-web test && pnpm --filter staff-web build`
- [ ] **Step 7: Commit**
  - `git commit -m "feat(staff): add live kitchen order board"`

### Task 17: End-to-End Acceptance, Security, Observability, and Deployment

**Files:**
- Create: `e2e/scan-order-pay-kitchen.spec.ts`, `e2e/tenant-isolation.spec.ts`, `e2e/staff-admin.spec.ts`
- Create: `apps/customer-web/src/app/test-payments/[sessionId]/page.tsx`
- Create: `services/api/src/testFixtures/java/ph/quickdish/api/payment/TestPaymentController.java`
- Create: `services/api/Dockerfile`, `apps/customer-web/Dockerfile`, `apps/staff-web/Dockerfile`
- Create: `infra/caddy/Caddyfile`
- Create: `services/api/src/main/java/ph/quickdish/api/common/observability/RequestIdFilter.java`
- Create: `docs/runbooks/local-development.md`
- Create: `docs/runbooks/tenant-onboarding.md`
- Create: `docs/runbooks/paymongo-webhooks.md`
- Create: `docs/runbooks/deployment.md`
- Create: `docs/runbooks/backup-restore.md`
- Modify: `compose.yaml`, `.github/workflows/ci.yml`, `README.md`

**Interfaces:**
- Consumes: all prior services and apps.
- Produces: test-only fake payment completion under `local-e2e` profile; production routes `order.<domain>`, `app.<domain>`, and webhook-only API ingress; correlated `X-Request-ID` logs.

- [ ] **Step 1: Write failing Playwright acceptance tests**
  - Scan scene URL → verify Table 12 → select modifiers → cart → checkout → fake hosted payment → pending return → webhook-equivalent completion → kitchen NEW → Accept → Preparing → Ready → Completed → customer status updates.
- [ ] **Step 2: Add cross-tenant and security E2E tests**
  - Tenant A staff cannot load tenant B routes/objects/SSE; guessed scene/order IDs fail; mutation CSRF fails; secrets do not appear in built assets, API responses, or logs.
- [ ] **Step 3: Run E2E and verify failure**
  - Run: `docker compose --profile e2e up -d --build && pnpm e2e`
- [ ] **Step 4: Implement test payment completion and seed fixtures strictly behind `local-e2e`**
  - Application startup must fail if test controllers or fake gateway are enabled with the production profile.
- [ ] **Step 5: Add production containers and Caddy routing**
  - Expose only Caddy publicly; keep API/PostgreSQL/MinIO private; use TLS; disable API docs/internal provisioning publicly; run one API replica for V1 SSE.
- [ ] **Step 6: Add observability and health checks**
  - JSON logs with request ID, tenant surrogate (non-secret), order ID, and provider event ID; redact auth/payment secrets; readiness checks DB/object storage; metrics for payment failures, webhook backlog, SSE clients, and order transition errors.
- [ ] **Step 7: Write operational runbooks**
  - Include tenant/PayMongo onboarding, separate test/live webhook URLs, credential rotation, webhook backlog recovery, daily encrypted PostgreSQL/object backup, quarterly restore drill, deployment, rollback, and the one-API-replica V1 limit.
- [ ] **Step 8: Run the full release gate**
  - Run: `cd services/api && ./mvnw verify && cd ../.. && pnpm lint && pnpm test && pnpm build && pnpm e2e`
  - Expected: all checks pass; Playwright retains screenshots/traces; OpenAPI generation has no diff; secret scan returns no findings.
- [ ] **Step 9: Commit**
  - `git commit -m "feat: complete QuickDish V1 acceptance and deployment"`

---

## Delivery Milestones

1. **Platform foundation:** Tasks 1–4. A provisioned restaurant can authenticate securely with tenant isolation.
2. **Menu and table setup:** Tasks 5–6. Admin APIs can define a menu/table and produce a secure QR that returns a public menu.
3. **Paid order core:** Tasks 7–10. Server-priced orders enter PayMongo and only verified payment reaches a concurrency-safe live kitchen API.
4. **Customer experience:** Tasks 11–13. A diner can scan, order, pay, and track status through the approved PWA design.
5. **Restaurant operations:** Tasks 14–16. Admin and kitchen staff can operate the restaurant without direct API access.
6. **Release candidate:** Task 17. The complete journey passes E2E/security gates and has deploy/backup/incident documentation.

## External References

- [PayMongo Hosted Checkout quick start](https://docs.paymongo.com/docs/payment-channels-hosted-checkout-quick-start) — current `/v2/checkout_sessions` backend flow and webhook-driven fulfillment.
- [PayMongo Hosted Checkout](https://docs.paymongo.com/docs/payment-channels-hosted-checkout) — payment method, QR Ph, checkout-session, and `checkout_session.payment.paid` behavior.
- [PayMongo webhook best practices](https://docs.paymongo.com/docs/developer-tools-best-practices) — raw-body verification, fast acknowledgement, deduplication, retries, and environment separation.
- [PayMongo webhook signature setup](https://docs.paymongo.com/docs/developer-tools-webhook-setup-management) — `Paymongo-Signature` parsing and HMAC-SHA256 verification.
- [PayMongo e-wallets](https://docs.paymongo.com/docs/payment-acceptance-e-wallets) — GCash/Maya method names and mobile-web redirect behavior.
- [Next.js Proxy convention](https://nextjs.org/docs/app/getting-started/proxy) — Next.js 16 naming used for protected-route interception.
- [Next.js installation requirements](https://nextjs.org/docs/app/getting-started/installation) — Node.js and supported-browser floors.
- [Spring Boot Maven metadata](https://repo1.maven.org/maven2/org/springframework/boot/spring-boot-starter-parent/maven-metadata.xml) and [Springdoc Maven metadata](https://repo1.maven.org/maven2/org/springdoc/springdoc-openapi-starter-webmvc-ui/maven-metadata.xml) — versions pinned in this plan.

External documentation has been summarized and rephrased for licensing compliance.
