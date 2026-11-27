# Tables Page Hierarchy Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove the redundant nested introduction from the staff Tables & QR page while preserving every table-management behavior.

**Architecture:** Keep the page-level H1 and purpose line as the sole introduction. Convert `TableList` from a heading-labelled section to a neutral layout container, leaving its form, list, states, and dialogs unchanged.

**Tech Stack:** Next.js 16, React 19, TypeScript, Vitest, Testing Library

**Spec:** `docs/superpowers/specs/2026-11-27-tables-page-hierarchy-design.md`

## Global Constraints

- Limit the product change to `apps/staff-web`.
- Keep the existing `Tables & QR` H1 and purpose line unchanged.
- Preserve the `qa-section` layout hook and every table-management behavior.
- Do not leave an unlabeled semantic `<section>` after removing its heading.
- Add no dependency and make no CSS change unless verification proves one is required.

## Review Focus

- Default page: the Tables page exposes one heading, its existing H1, before any dialog opens.
- Table controls: add, edit, status, QR preview, and regeneration controls remain rendered and operable after the wrapper change.
- Async states: loading, error, retry, and empty states retain their existing accessible roles and copy.
- Dialogs: edit and QR regeneration headings remain available when those overlays open; the default-page heading assertion must not apply after opening a dialog.
- Layout: removing the nested introduction does not collapse spacing between the page purpose line and the table form at supported widths.

---

### Task 1: Remove the redundant table-list introduction

**Files:**
- Modify: `apps/staff-web/src/app/(protected)/protected.test.tsx`
- Modify: `apps/staff-web/src/features/tables/TableList.test.tsx`
- Modify: `apps/staff-web/src/features/tables/TableList.tsx`

**Interfaces:**
- Consumes: `TablesPage(): Promise<ReactNode>` and `TableList(): ReactNode` as currently exported.
- Produces: the same component interfaces and behavior, with one default page heading and no nested table-list introduction.

- [ ] **Step 1: Write the failing hierarchy test**

Add a direct-route test in `protected.test.tsx` that renders `TablesPage` for `ADMIN_PROFILE`, asserts that the only default heading is the level-one `Tables & QR` heading, and confirms the `Table label` field remains present. Remove the obsolete positive `Table list` heading assertion from `TableList.test.tsx`.

- [ ] **Step 2: Run the hierarchy test to verify it fails**

Run: `pnpm --filter @quickdish/staff-web test -- 'src/app/(protected)/protected.test.tsx'`

Expected: FAIL because the rendered page contains both `Tables & QR` and `Table list` headings.

- [ ] **Step 3: Implement the minimal markup change**

In `TableList.tsx`, remove the `qa-section__heading` block containing `Table list` and its helper paragraph. Change the root from `<section className="qa-section" aria-labelledby="tables-heading">` to `<div className="qa-section">`, and change its closing tag to `</div>`. Do not alter any form, state, list, action, request, or dialog logic.

- [ ] **Step 4: Run focused tests to verify they pass**

Run: `pnpm --filter @quickdish/staff-web test -- 'src/app/(protected)/protected.test.tsx' 'src/features/tables/TableList.test.tsx'`

Expected: both files PASS, including existing control, async-state, and dialog coverage.

- [ ] **Step 5: Run staff-web static and full test verification**

Run:

```powershell
pnpm --filter @quickdish/staff-web lint
pnpm --filter @quickdish/staff-web typecheck
pnpm --filter @quickdish/staff-web test
```

Expected: all commands exit 0 with no new warnings.

- [ ] **Step 6: Verify the rendered hierarchy and spacing**

Render the Tables page at mobile, tablet, and desktop widths available in the project test setup. Confirm the H1 and purpose line form one introduction, the table form follows at the existing `qa-section` spacing, and no controls move or disappear. Run the Impeccable detector once over the changed TSX files.

- [ ] **Step 7: Commit**

```powershell
git add -- 'apps/staff-web/src/app/(protected)/protected.test.tsx' 'apps/staff-web/src/features/tables/TableList.test.tsx' 'apps/staff-web/src/features/tables/TableList.tsx' 'docs/superpowers/specs/2026-11-27-tables-page-hierarchy-design.md' 'docs/superpowers/plans/2026-11-27-tables-page-hierarchy.md'
git commit -m "fix(staff-web): remove redundant tables page intro"
```
