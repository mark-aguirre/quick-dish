# Direct Kitchen Ticket Printing Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Print a kitchen ticket through the board's hidden print frame without opening or navigating to another page or tab.

**Architecture:** Replace the ticket anchor with a callback-driven button. `KitchenBoard` will add manual jobs to the existing serialized hidden-iframe queue, using a unique job identity so printing the same order twice reloads the frame.

**Tech Stack:** Next.js 16, React 19, TypeScript, Vitest, Testing Library, Playwright

**Spec:** `docs/superpowers/specs/2026-12-24-direct-kitchen-ticket-print-design.md`

## Global Constraints

- Preserve the selected station and paper size in every manual ticket URL.
- Manual printing must work independently of the **Auto-print new orders** preference.
- Do not bypass the browser print dialog; silent printing remains limited to kiosk-printing mode.
- Do not change ticket layout, printed-ticket tracking, or unrelated kitchen behavior.

## Review Focus

- Auto-print preference is off: a manual click still starts a print job.
- A non-default station or paper size is selected: the hidden-frame URL carries those exact preferences.
- The same ticket is printed twice: the second job creates a fresh frame load rather than reusing inert React state.
- A print job is already active: the manual job waits in the same queue and starts only after the current slot releases.
- The action runs in a real browser: the kitchen board stays open and no new page or tab is created.

---

### Task 1: Route Manual Ticket Printing Through the Hidden Queue

**Files:**
- Modify: `apps/staff-web/src/features/kitchen/OrderTicket.tsx`
- Modify: `apps/staff-web/src/features/kitchen/OrderColumn.tsx`
- Modify: `apps/staff-web/src/features/kitchen/KitchenBoard.tsx`
- Test: `apps/staff-web/src/features/kitchen/KitchenBoard.test.tsx`
- Test: `e2e/kitchen-alerts.spec.ts`

**Interfaces:**
- `OrderTicketProps` consumes `onPrint?: () => void` and renders no print control when it is absent.
- `OrderColumnProps` consumes `onPrint?: (order: KitchenOrder) => void` and binds each card to its order.
- `KitchenBoard` produces manual print jobs from `ticketHref(order.id, { station, paper, autoPrint: true })`.
- Each active print job carries a unique identity plus its `src`, allowing the same URL to reload on a later job.

- [ ] **Step 1: Replace the link-only regression test with failing manual-print tests**

In `KitchenBoard.test.tsx`, cover these assertions:

- The control has role `button` and accessible name `Print ticket for 20261123-NEW`; no link with that name exists.
- With default preferences, clicking the button renders `iframe[title="Kitchen ticket being printed"]` whose `src` is `/kitchen/tickets/${ids.NEW}?station=all&paper=80mm&autoprint=1`.
- The default `autoPrint: false` preference does not suppress that manual job.
- After choosing another available station and paper size, the clicked ticket URL contains those values and `autoprint=1`.
- After the first frame's `load` event and the 4,000 ms queue release, printing the same order again replaces it with a fresh iframe node carrying the same URL.
- When another print job occupies the slot, a manual job does not replace that frame before its `load` event and release timer; it starts afterward.

- [ ] **Step 2: Run the focused unit test and verify it fails**

Run:

```powershell
& "C:\Users\maguirre\AppData\Local\node\corepack\v1\pnpm\12.21.0\pnpm-native.exe" --filter @quickdish/staff-web exec vitest run src/features/kitchen/KitchenBoard.test.tsx
```

Expected: FAIL because **Print ticket** is still a link targeting a new tab and no manual hidden-frame job starts.

- [ ] **Step 3: Add the callback-driven print button**

Update `OrderTicketProps` and `OrderColumnProps` to the interfaces above. In `OrderTicket`, render a `type="button"` control with the existing classes, icon, visible label, and accessible order-specific name. Remove `href`, `target="_blank"`, and `rel="noopener"` from this action.

- [ ] **Step 4: Generalize the existing print queue for manual jobs**

In `KitchenBoard.tsx`, keep one FIFO queue for automatic and manual jobs. Add a unique identity to each active job and use it as the iframe `key`. Manual jobs must use the current `prefs.stationId`, current `prefs.paper`, and `autoPrint: true`; enqueueing them must not inspect `prefs.autoPrint`.

- [ ] **Step 5: Run the focused unit test and verify it passes**

Run the command from Step 2.

Expected: `KitchenBoard.test.tsx` passes, including the direct-print, preference, repeated-print, and queue-order cases.

- [ ] **Step 6: Change the browser test from popup navigation to in-board printing**

In `e2e/kitchen-alerts.spec.ts`, update `the kitchen prints a ticket from the board, and the next copy is marked a reprint` so it:

- records the browser context's page count before clicking;
- clicks the **Print ticket** button;
- asserts the page count does not increase;
- locates the hidden iframe and verifies its ticket content, page rule, no-money rule, and `NEW TICKET` banner;
- triggers a second print from the board and verifies the freshly loaded frame shows `REPRINT`;
- continues applying the accessibility check to the ticket frame content.

- [ ] **Step 7: Run static and focused verification**

Run:

```powershell
& "C:\Users\maguirre\AppData\Local\node\corepack\v1\pnpm\12.21.0\pnpm-native.exe" --filter @quickdish/staff-web exec eslint src/features/kitchen/OrderTicket.tsx src/features/kitchen/OrderColumn.tsx src/features/kitchen/KitchenBoard.tsx src/features/kitchen/KitchenBoard.test.tsx
& "C:\Users\maguirre\AppData\Local\node\corepack\v1\pnpm\12.21.0\pnpm-native.exe" --filter @quickdish/staff-web typecheck
```

Expected: ESLint emits no diagnostics for changed files, and staff-web typecheck passes.

If the local Docker E2E stack is available, run:

```powershell
& "C:\Users\maguirre\AppData\Local\node\corepack\v1\pnpm\12.21.0\pnpm-native.exe" exec playwright test e2e/kitchen-alerts.spec.ts --grep "the kitchen prints a ticket"
```

Expected: the focused Playwright test passes without creating a second page.

- [ ] **Step 8: Commit the focused change**

```powershell
git add docs/superpowers/specs/2026-12-24-direct-kitchen-ticket-print-design.md docs/superpowers/plans/2026-12-24-direct-kitchen-ticket-print.md apps/staff-web/src/features/kitchen/OrderTicket.tsx apps/staff-web/src/features/kitchen/OrderColumn.tsx apps/staff-web/src/features/kitchen/KitchenBoard.tsx apps/staff-web/src/features/kitchen/KitchenBoard.test.tsx e2e/kitchen-alerts.spec.ts
git commit -m "fix(staff-web): print kitchen tickets from board"
```
