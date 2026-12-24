# Compact Demo Banner Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the oversized in-app demo notice with a slim, responsive read-only status bar.

**Architecture:** Keep `DemoBanner` and all existing authentication behavior. Shorten its visible copy and update its existing CSS block so the normal state fits on one compact row while the failure alert can still add a second row.

**Tech Stack:** React 19, Next.js 16, TypeScript, CSS, Vitest, Testing Library

**Spec:** `docs/superpowers/specs/2026-12-24-compact-demo-banner-design.md`

## Global Constraints

- Do not change demo permissions, routes, authentication, placement, or the sign-in demo chooser.
- Keep Create account and Sign out controls at least 44px high with visible keyboard focus.
- Preserve the sign-out loading and failure states.
- Do not modify unrelated order-entry files already changed in the working tree.

## Review Focus

- A narrow mobile viewport keeps the status and Sign out visible without horizontal overflow.
- A sign-out failure expands below the compact row and remains announced with `role="alert"`.
- The signing-out state still disables the button and exposes `aria-busy`.
- The sticky strip does not cover page content or page controls.
- Create account and Sign out retain 44px pointer targets and visible focus treatment.

---

### Task 1: Compact the demo status strip

**Files:**
- Create: `apps/staff-web/src/components/DemoBanner.test.tsx`
- Modify: `apps/staff-web/src/components/DemoBanner.tsx`
- Modify: `apps/staff-web/src/app/(terminal)/home/home.test.tsx`
- Modify: `apps/staff-web/src/styles/staff.css`

**Interfaces:**
- Consumes: Existing `DemoBanner()` placement and `/api/auth/logout` behavior.
- Produces: The same `DemoBanner()` export with compact visible copy and unchanged actions.

- [ ] **Step 1: Write the component regression tests**

Cover the visible “Demo mode” and “Read-only” labels, Create account destination, successful sign-out, loading state, and failed sign-out alert.

- [ ] **Step 2: Run the focused test and verify the new copy test fails**

Run: `pnpm --filter @quickdish/staff-web test -- DemoBanner.test.tsx`
Expected: FAIL because the current component renders the long multi-line message instead of the compact labels.

- [ ] **Step 3: Implement the compact markup and CSS**

Change only presentation copy and classes in `DemoBanner.tsx`. In `staff.css`, make the normal banner a single compact row; style the read-only text as a restrained status label; make both actions text-style 44px targets; allow the existing error to occupy a full second row; and let the actions wrap into a compact second row at narrow widths without hiding the read-only status.

- [ ] **Step 4: Run focused tests**

Run: `pnpm --filter @quickdish/staff-web test -- DemoBanner.test.tsx`
Expected: PASS.

- [ ] **Step 5: Run staff-web verification**

Run: `pnpm --filter @quickdish/staff-web typecheck`
Expected: PASS.

Run: `pnpm --filter @quickdish/staff-web lint`
Expected: PASS.

- [ ] **Step 6: Review the diff and working tree**

Confirm only the new design/plan documents and demo-banner files changed for this task, while the pre-existing order-entry changes remain untouched.
