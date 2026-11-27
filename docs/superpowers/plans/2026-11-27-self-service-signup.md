# Self-Service Restaurant Signup Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a restaurant owner create a restaurant and first admin account from QuickDish Staff, then enter the console already signed in.

**Architecture:** Add a contract-first `POST /api/staff/v1/auth/signup` backend operation that reuses transactional restaurant provisioning and returns a staff session. A same-origin Next.js BFF route validates the browser request, supplies an idempotency key, keeps tokens in HttpOnly cookies, and exposes only fixed errors. A `/signup` page collects the restaurant and owner fields.

**Tech Stack:** Spring Boot 4 / Java 21, OpenAPI-generated TypeScript client, Next.js 16 / React 19 / Zod, JUnit and Vitest.

**Spec:** `docs/superpowers/specs/2026-11-22-quickdish-design.md` (this change supersedes only its “no public self-serve signup yet” V1 limitation).

## Global Constraints

- Collect restaurant name/code and owner display name/email/password; no billing or PayMongo setup.
- Reuse existing slug, email, display-name, and 12–128 character password rules.
- Rate-limit signup attempts by trusted client IP.
- Never return credentials to browser JavaScript or include passwords/tokens in logs and problem responses.
- Preserve operator-only provisioning and all existing login behavior.

## Review Focus

- Concurrent or retried requests must not create duplicate restaurants or admins.
- Taken restaurant codes must produce a safe, actionable conflict.
- Unknown JSON fields, oversized bodies, cross-origin requests, and malformed input must be rejected before provisioning.
- Signup throttling must use the trusted client address and return `Retry-After`.
- A successful signup must set the same secure session cookies as login and redirect into the console.

---

### Task 1: Backend signup contract and implementation

**Files:**
- Modify: `contracts/openapi/quickdish.yaml`
- Modify: `services/api/src/main/java/ph/quickdish/api/identity/StaffAuthController.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/identity/StaffAuthService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/identity/SignupThrottle.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/common/security/SecurityConfiguration.java`
- Modify/Test: `services/api/src/test/java/ph/quickdish/api/identity/StaffAuthIT.java`
- Create/Test: `services/api/src/test/java/ph/quickdish/api/identity/SignupThrottleTest.java`

**Interfaces:**
- Produces: `POST /api/staff/v1/auth/signup`, `StaffSignupRequest`, and `StaffSession`.

- [ ] Add failing integration and throttle tests for creation, automatic session issuance, validation/conflict safety, idempotent replay, and per-IP throttling.
- [ ] Run the targeted Maven tests and confirm they fail for the missing endpoint/classes.
- [ ] Add the OpenAPI operation, throttle, controller DTO, service orchestration, and anonymous security rule with `Cache-Control: no-store`.
- [ ] Run the targeted Maven tests and confirm they pass.

### Task 2: Generated client and secure BFF route

**Files:**
- Regenerate: `packages/api-client/src/generated/schema.d.ts`
- Modify: `apps/staff-web/src/lib/staff-auth.ts`
- Create: `apps/staff-web/src/app/api/auth/signup/route.ts`
- Create/Test: `apps/staff-web/src/app/api/auth/signup/route.test.ts`

**Interfaces:**
- Consumes: generated `StaffSignupRequest` and backend signup operation.
- Produces: same-origin `POST /api/auth/signup`, returning `204` with existing staff session cookies.

- [ ] Add failing route tests for success, normalized slug, conflict, throttling, bounded strict input, same-origin protection, and hidden backend details.
- [ ] Regenerate the API client and implement the signup helper and BFF route.
- [ ] Run the signup route tests, API contract check, and typecheck.

### Task 3: Signup page and login entry point

**Files:**
- Create: `apps/staff-web/src/components/SignupForm.tsx`
- Create/Test: `apps/staff-web/src/components/SignupForm.test.tsx`
- Create: `apps/staff-web/src/app/signup/page.tsx`
- Create/Test: `apps/staff-web/src/app/signup/page.test.tsx`
- Modify: `apps/staff-web/src/app/login/page.tsx`
- Modify/Test: `apps/staff-web/src/app/login/page.test.tsx`
- Modify: `apps/staff-web/src/proxy.ts`
- Modify: `apps/staff-web/src/styles/staff.css`

**Interfaces:**
- Consumes: `POST /api/auth/signup`.
- Produces: public `/signup` page and a login-page link.

- [ ] Add failing component/page tests for labels, validation, accessible errors, submission, busy state, login link, and signed-in redirects.
- [ ] Implement the page and form using existing UI components and authentication layout styles.
- [ ] Run staff-web tests, lint, typecheck, and build.
- [ ] Run the repository API check and relevant backend/frontend suites.
