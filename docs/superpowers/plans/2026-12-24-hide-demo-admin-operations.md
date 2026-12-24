# Hide Demo Admin Operations Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Hide the Operations sidebar group for the demo Admin experience without changing route access.

**Architecture:** Extend the existing navigation-group filtering policy in `groupedRoutesFor`. Keep route grants and page guards unchanged, then verify policy and rendered navigation behavior.

**Tech Stack:** TypeScript, React, Vitest, Testing Library

**Spec:** `docs/superpowers/specs/2026-12-24-hide-demo-admin-operations-design.md`

## Global Constraints

- Demo Admin means the public profile whose roles are exactly `["DEMO"]`.
- Demo Cashier and Demo Kitchen retain their role-specific Operations navigation.
- Direct route access and demo read-only enforcement remain unchanged.
- Do not modify unrelated order-entry files already changed in the working tree.

## Review Focus

- Demo Admin navigation must omit both the Operations heading and its links.
- Demo Admin route access and `/orders` landing path must remain available.
- Demo Cashier must retain counter Operations navigation.
- Demo Kitchen must retain kitchen Operations navigation.
- Real Admin behavior must remain unchanged.

---

### Task 1: Apply the Admin sidebar group rule to demo Admin

**Files:**
- Modify: `apps/staff-web/src/lib/staff-access.ts`
- Test: `apps/staff-web/src/lib/staff-access.test.ts`
- Test: `apps/staff-web/src/components/AppShell.test.tsx`

**Interfaces:**
- Consumes: `isDemoRole(roles)`, `groupedRoutesFor(roles)`, and existing session fixtures.
- Produces: Demo Admin grouped navigation without the `operations` group; unchanged route grants.

- [x] **Step 1: Add focused regression assertions**

Add tests proving `groupedRoutesFor(["DEMO"])` omits Operations while `routesFor(["DEMO"])` still grants all routes. Add an AppShell test using `DEMO_PROFILE` that confirms no Operations heading or Operations links are rendered. Preserve or add assertions that Demo Cashier and Demo Kitchen keep Operations navigation.

- [x] **Step 2: Run the focused tests before implementation**

Run the staff access-policy and AppShell test files. Expected: new Demo Admin assertions fail under the current group-filtering condition.

- [x] **Step 3: Extend the group-filtering condition**

In `groupedRoutesFor(roles: readonly StaffRole[])`, hide `operations` when roles contain `ADMIN` or represent the Demo Admin profile. Do not modify `routesFor`, `canAccessRoute`, or `homePathFor`.

- [x] **Step 4: Run focused verification**

Run the staff access-policy and AppShell test files. Expected: all tests pass.

- [x] **Step 5: Check the final diff**

Confirm only the approved navigation behavior, focused tests, and these supporting documents changed; leave the pre-existing order-entry edits untouched.
