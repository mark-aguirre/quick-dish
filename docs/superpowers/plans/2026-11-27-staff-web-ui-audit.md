# Staff Web UI Audit and Enhancement Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Bring every `apps/staff-web` page into the approved QuickDish staff design while preserving business behavior.

**Architecture:** Keep existing routes and API flows. Centralize visual behavior in staff CSS and small shared status/page patterns, then improve each operational surface with responsive, accessible markup.

**Tech Stack:** Next.js 16, React 19, TypeScript, CSS, Vitest, Testing Library, Playwright.

**Spec:** User-approved QuickDish design brief in this session; product constraints in `PRODUCT.md`.

## Global Constraints

- Use Baloo 2 ExtraBold for display headings and Nunito for interface text.
- Use the supplied semantic cream, green, mint, yellow, status, and food-pastel palette.
- Keep controls at least 44px, target WCAG 2.2 AA, and preserve existing business rules.
- Use strict test-first red-green-refactor for behavioral and semantic changes.
- Keep documentation to this concise plan only.

## Review Focus

- Staff can identify the page, current state, and primary action immediately.
- Destructive actions require deliberate confirmation.
- Raw backend statuses are converted to readable labels with non-color cues.
- Dense tables remain usable at 320px without page-level horizontal overflow.
- Loading, empty, error, disabled, and success states remain clear and accessible.

---

### Task 1: Shared staff hierarchy and responsive system

**Files:** `src/styles/staff.css`, route page components, auth pages, shell components, related tests.

- [ ] Add failing semantic tests for one page heading, branded auth treatment, and current navigation.
- [ ] Verify RED, implement shared hierarchy and responsive styling, then verify GREEN.

### Task 2: Operational statuses and responsive data views

**Files:** order, payment, kitchen, category, and table feature components plus tests.

- [ ] Add failing tests for readable status badges, responsive data labels, direct frequent actions, and protected destructive actions.
- [ ] Verify RED, implement the smallest reusable patterns, then verify GREEN.

### Task 3: Whole-app finish and verification

**Files:** affected CSS/components and existing E2E coverage.

- [ ] Run app tests, typecheck, lint, and build.
- [ ] Inspect rendered desktop, tablet, and mobile views when the local environment permits.
- [ ] Run the Impeccable detector once over changed UI targets and fix verified findings.
- [ ] Review the final diff for accidental behavior changes and unnecessary churn.
