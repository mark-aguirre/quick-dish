# Sidebar Hover Scrollbar Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Hide the desktop sidebar scrollbar when the pointer is outside the sidebar and reveal the existing themed scrollbar on hover without shifting menu content.

**Architecture:** Add sidebar-scoped scrollbar overrides inside the existing desktop media query. Keep the scrollbar gutter at its current width, make its parts transparent by default, and restore the existing green-and-mango styling on `.qs-chrome:hover`.

**Tech Stack:** CSS, Vitest

**Spec:** Direct user request in this session; the user explicitly waived the design gate.

## Global Constraints

- Apply the behavior only to the desktop `.qs-chrome` sidebar at `min-width: 960px`.
- Preserve vertical scrolling and the current sidebar width.
- Do not alter mobile navigation or add JavaScript pointer state.

## Review Focus

- A pointer outside the desktop sidebar must leave every scrollbar part visually transparent.
- Hovering anywhere inside the desktop sidebar must restore the themed track and thumb.
- The scrollbar must retain its width so labels do not reflow on hover.
- Vertical scrolling must remain enabled.
- Mobile navigation below 960px must retain its current behavior.

---

### Task 1: Desktop sidebar hover scrollbar

**Files:**
- Modify: `apps/staff-web/src/styles/staff.css:433-443`
- Modify: `apps/staff-web/src/components/AppShell.test.tsx`

**Interfaces:**
- Consumes: Existing `.qs-chrome` desktop overflow behavior and global themed scrollbar colors.
- Produces: Sidebar-scoped default and `:hover` scrollbar presentation rules.

- [ ] **Step 1: Write the failing stylesheet contract test**

Add a Vitest case that reads `src/styles/staff.css` and asserts the desktop sidebar rules include a transparent default `scrollbar-color`, a themed hover `scrollbar-color`, transparent WebKit track/thumb parts, themed hover track/thumb parts, and an unchanged explicit WebKit scrollbar width.

- [ ] **Step 2: Run the focused test and verify it fails**

Run: `pnpm --filter @quickdish/staff-web test -- src/components/AppShell.test.tsx`

Expected: FAIL because the hover-only sidebar scrollbar rules do not exist.

- [ ] **Step 3: Implement the CSS-only hover behavior**

Inside the existing `@media (min-width: 960px)` sidebar block, retain `overflow: hidden auto`, reserve the 18px scrollbar width, make the Firefox and WebKit track/thumb presentation transparent by default, and restore `var(--qd-green)` plus `var(--qd-mango, #ffd966)` on `.qs-chrome:hover`. Hide WebKit sidebar arrow buttons so they do not remain visible while the scrollbar is transparent.

- [ ] **Step 4: Run focused verification**

Run: `pnpm --filter @quickdish/staff-web test -- src/components/AppShell.test.tsx`

Expected: PASS.

- [ ] **Step 5: Run static checks**

Run: `pnpm --filter @quickdish/staff-web typecheck`

Expected: PASS.
