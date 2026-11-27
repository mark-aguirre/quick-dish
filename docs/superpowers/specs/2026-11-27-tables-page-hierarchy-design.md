# Tables Page Hierarchy Design

## Intent

Remove the repeated introduction from the staff **Tables & QR** page so administrators reach the table controls faster and the page has one clear heading hierarchy.

## Goals

- Keep the existing `Tables & QR` H1 and its purpose line.
- Start the table management controls immediately after the page introduction.
- Preserve all table creation, editing, status, QR preview, regeneration, loading, error, and empty-state behavior.
- Preserve accessible heading structure by avoiding an unnecessary second heading.

## Non-goals

- Rewriting the page title or purpose line.
- Redesigning the table form, table list, or actions.
- Changing API requests, state management, or responsive styling.

## Constraints

- Limit the product change to `apps/staff-web`.
- Keep the existing `qa-section` layout hook and QuickDish design tokens.
- Do not leave an unlabeled semantic `<section>` after removing its heading.

## Approaches

1. **Remove the nested section introduction and use a neutral container. Selected.** This keeps the page-level title and purpose line as the single introduction and removes the duplicate copy without changing behavior.
2. **Remove the page purpose line and retain “Table list.”** Rejected because the page-level introduction gives better context and “Table list” adds little meaning.
3. **Keep both introductions but rewrite them to be more distinct.** Rejected because the second introduction still delays the primary controls and adds unnecessary copy.

## Design

`TablesPage` remains unchanged: it renders the `Tables & QR` H1, the existing purpose line, and `TableList`. `TableList` removes the `Table list` H2 and its helper paragraph. Its root changes from a heading-labelled `<section>` to a neutral `<div className="qa-section">`, followed immediately by the existing form, states, list, and dialogs.

A page-level test will enforce that the default Tables page has only its H1 before any dialogs open. The existing `TableList` test will stop expecting the removed heading.
