# Kitchen Two-Tap Flow Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the four-action kitchen lifecycle with Start order and Complete order, including a six-second undo grace period and matching customer progress.

**Architecture:** Keep the existing order-status enum and transition endpoint so historical data and API contracts remain readable, but change the legal active path to `NEW -> PREPARING -> COMPLETED`. The staff board becomes a two-stage projection and delays the completion POST for six seconds while hiding the ticket locally; customer progress normalizes legacy active statuses into the simplified visible path.

**Tech Stack:** Java 24, Spring Boot, JPA/JDBC, PostgreSQL, Next.js 16, React 19, TypeScript, Vitest, Testing Library, Playwright.

**Spec:** `docs/superpowers/specs/2026-11-30-kitchen-two-tap-flow-design.md`

## Global Constraints

- The active kitchen path is exactly `NEW -> PREPARING -> COMPLETED`.
- The only primary ticket labels are `Start order` and `Complete order`.
- Keep `ACCEPTED` and `READY` readable for historical and in-flight deployment compatibility; do not remove enum or database values.
- Group legacy `ACCEPTED` and `READY` orders into Preparing and allow either to complete in one action.
- Do not add delivery confirmation, flow settings, new dependencies, or a database migration.
- Keep tenant scoping, role checks, expected-version concurrency, paid-only visibility, no-store responses, and SSE event isolation unchanged.
- Completion has a 6,000 ms client grace period; the UI must not announce backend success before the POST succeeds.
- Preserve 44px targets, keyboard focus recovery, live announcements, offline disabling, reduced motion, and the existing QuickDish visual system.

## Review Focus

- An order left in `ACCEPTED` or `READY` during deployment appears under Preparing and can move directly to `COMPLETED`; pin this in Task 1 integration tests and Task 2 UI tests.
- A remote `COMPLETED` event received during the local grace period cancels the delayed duplicate request and never restores the order; pin this in Task 3 integration tests.
- Several rapid completions have independent timers, and undoing one does not affect another; pin this in Task 3 hook and board tests.
- A network failure or version conflict after the grace period restores or reconciles the ticket and leaves a usable Retry path; pin this in Task 3 board tests.
- A refresh, SSE snapshot, or truncated-board refill during the grace period does not reinsert a locally pending ticket, and refill happens only after a committed completion; pin this in Task 3 board tests.

---

### Task 1: Change the backend kitchen transition contract

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/OrderStatus.java:7-42`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/KitchenOrderService.java:27-132`
- Modify: `services/api/src/main/java/ph/quickdish/api/kitchen/OrderTransitionService.java:11-48`
- Modify: `services/api/src/test/java/ph/quickdish/api/ordering/OrderStatusTest.java:13-69`
- Modify: `services/api/src/test/java/ph/quickdish/api/kitchen/OrderTransitionIT.java:37-338`
- Modify: `services/api/src/test/java/ph/quickdish/api/kitchen/KitchenSseIT.java:205-335`

**Interfaces:**
- Consumes: existing `POST /api/staff/v1/kitchen/orders/{orderId}/transitions` body `{ expectedVersion, targetStatus }`.
- Produces: `OrderStatus.kitchenSuccessor()` returns `PREPARING` for `NEW`, `COMPLETED` for `ACCEPTED`, `PREPARING`, and `READY`, and empty for unpaid, failed, and completed orders.
- Produces: every successful request still increments the version once, appends one timeline event, and publishes one tenant-scoped SSE event.

- [ ] **Step 1: Rewrite the domain tests for the approved path**

Update `OrderStatusTest` to assert:

```java
assertThat(OrderStatus.NEW.kitchenSuccessor()).contains(OrderStatus.PREPARING);
assertThat(OrderStatus.ACCEPTED.kitchenSuccessor()).contains(OrderStatus.COMPLETED);
assertThat(OrderStatus.PREPARING.kitchenSuccessor()).contains(OrderStatus.COMPLETED);
assertThat(OrderStatus.READY.kitchenSuccessor()).contains(OrderStatus.COMPLETED);
```

Keep empty-successor assertions for `AWAITING_PAYMENT`, `PAYMENT_FAILED`, and `COMPLETED`, and keep the all-pairs refusal test.

- [ ] **Step 2: Rewrite HTTP and SSE tests before production code**

In `OrderTransitionIT`:

- Replace the normal path with `NEW -> PREPARING -> COMPLETED` and assert one version/timeline increment per action.
- Change the legal-transition matrix to the new path plus the two legacy completion bridges.
- Add `legacyAcceptedAndReadyOrdersCanCompleteInOneTransition`.
- Update stale-version, concurrent-writer, tenant-isolation, invalid-body, and completed-board-removal scenarios to target `PREPARING` or `COMPLETED` as appropriate.

In `KitchenSseIT`, make a `NEW -> PREPARING` request and assert one `order-status-changed` event with status `PREPARING` and version `old + 1`; keep refused and cross-tenant requests silent.

- [ ] **Step 3: Run the focused backend tests and verify they fail**

Run:

```powershell
cd services/api
.\mvnw.cmd -Dtest=OrderStatusTest,OrderTransitionIT,KitchenSseIT test
```

Expected: FAIL because the production successor still requires `ACCEPTED` and `READY`.

- [ ] **Step 4: Implement the new successor rules and update contract documentation**

Change only `OrderStatus.kitchenSuccessor()` and the stale Javadocs in `OrderStatus`, `KitchenOrderService`, and `OrderTransitionService`. Keep `isOnKitchenBoard()`, `BOARD_STATUSES`, `PAID_STATUSES`, persistence constraints, role checks, tenant predicates, expected-version checks, and event publication unchanged.

- [ ] **Step 5: Run the focused backend tests**

Run the command from Step 3.

Expected: PASS for all three classes, with each successful transition writing exactly one event and incrementing the version exactly once.

- [ ] **Step 6: Commit the backend contract**

```powershell
git add services/api/src/main/java/ph/quickdish/api/ordering/OrderStatus.java services/api/src/main/java/ph/quickdish/api/ordering/KitchenOrderService.java services/api/src/main/java/ph/quickdish/api/kitchen/OrderTransitionService.java services/api/src/test/java/ph/quickdish/api/ordering/OrderStatusTest.java services/api/src/test/java/ph/quickdish/api/kitchen/OrderTransitionIT.java services/api/src/test/java/ph/quickdish/api/kitchen/KitchenSseIT.java
git commit -m "feat(kitchen): reduce order workflow to two actions"
```

---

### Task 2: Convert the staff board to New and Preparing

**Files:**
- Modify: `apps/staff-web/src/features/kitchen/kitchen-view.ts:1-57`
- Modify: `apps/staff-web/src/features/kitchen/OrderTicket.tsx:1-82`
- Modify: `apps/staff-web/src/features/kitchen/KitchenSummary.tsx:1-36`
- Modify: `apps/staff-web/src/features/kitchen/OrderColumn.tsx:1-88`
- Modify: `apps/staff-web/src/features/kitchen/KitchenBoard.tsx:14-463`
- Modify: `apps/staff-web/src/features/kitchen/KitchenBoard.test.tsx`
- Modify: `apps/staff-web/src/styles/kitchen.css:1-930`
- Modify: `apps/staff-web/src/app/api/kitchen/orders/[orderId]/transitions/route.test.ts:1-15`

**Interfaces:**
- Consumes: Task 1 accepts `NEW -> PREPARING` and any active non-NEW kitchen status -> `COMPLETED`.
- Produces: `KitchenStage = "new" | "preparing"`; `stageFor(order)` returns `new` only for `NEW` and `preparing` for `ACCEPTED`, `PREPARING`, or `READY`.
- Produces: ticket action map targets `PREPARING` for `NEW` and `COMPLETED` for every other board status.

- [ ] **Step 1: Replace the three-stage UI assertions with two-stage assertions**

Update `KitchenBoard.test.tsx` to assert:

- The board has `New orders` and `Preparing`, with no `Ready to serve` heading, summary, or mobile tab.
- A `NEW` ticket exposes `Start order`; `ACCEPTED`, `PREPARING`, and `READY` fixtures all expose `Complete order` under Preparing.
- Clicking Start order sends `{ expectedVersion, targetStatus: "PREPARING" }`, renders the returned Preparing ticket, and focuses Complete order.
- Successful completion removes the ticket and moves focus to the next Preparing action or the Preparing empty-state fallback.
- Remote `COMPLETED` events still remove only newer versions.
- Offline/reconnecting state disables both actions.

Update the proxy route test example payload from `ACCEPTED` to `PREPARING`.

- [ ] **Step 2: Run the staff kitchen test and verify it fails**

Run:

```powershell
pnpm --filter @quickdish/staff-web exec vitest run src/features/kitchen/KitchenBoard.test.tsx src/app/api/kitchen/orders/[orderId]/transitions/route.test.ts
```

Expected: FAIL because the current UI renders three stages and four action labels.

- [ ] **Step 3: Implement the two-stage projection and action map**

- Change `KitchenStage` and `stageFor` in `kitchen-view.ts`; remove Ready-specific elapsed-time copy so every active ticket uses its kitchen release time.
- Change `OrderTicket` to `Start order -> PREPARING` for `NEW` and `Complete order -> COMPLETED` for `ACCEPTED`, `PREPARING`, and `READY`.
- Remove the Ready summary and column definitions.
- Replace Ready-specific focus helpers in `KitchenBoard` with Preparing-column helpers.
- Build counts, mobile tabs, and columns from `new` and `preparing` only.
- Keep schemas accepting legacy statuses and SSE statuses unchanged.

- [ ] **Step 4: Adapt the kitchen stylesheet to two columns**

Change summary, desktop column, loading skeleton, and mobile-tab grids from three tracks to two. Remove unused Ready-lane styling. Keep Start order green and give Complete order the approved mango treatment, including hover, pressed, disabled, focus, and reduced-motion states.

- [ ] **Step 5: Run focused staff tests, type checking, and lint**

Run:

```powershell
pnpm --filter @quickdish/staff-web exec vitest run src/features/kitchen/KitchenBoard.test.tsx src/app/api/kitchen/orders/[orderId]/transitions/route.test.ts
pnpm --filter @quickdish/staff-web typecheck
pnpm --filter @quickdish/staff-web lint
```

Expected: all commands PASS.

- [ ] **Step 6: Commit the two-stage board**

```powershell
git add apps/staff-web/src/features/kitchen apps/staff-web/src/styles/kitchen.css apps/staff-web/src/app/api/kitchen/orders/[orderId]/transitions/route.test.ts
git commit -m "feat(staff): simplify kitchen board to two stages"
```

---

### Task 3: Add the six-second completion grace period

**Files:**
- Create: `apps/staff-web/src/features/kitchen/useCompletionGracePeriod.ts`
- Create: `apps/staff-web/src/features/kitchen/useCompletionGracePeriod.test.ts`
- Modify: `apps/staff-web/src/features/kitchen/KitchenBoard.tsx`
- Modify: `apps/staff-web/src/features/kitchen/KitchenBoard.test.tsx`
- Modify: `apps/staff-web/src/styles/kitchen.css`

**Interfaces:**
- Consumes: `KitchenOrder` and the existing completion POST callback.
- Produces:

```ts
export const COMPLETION_GRACE_MS = 6_000;
export interface PendingCompletion {
  order: KitchenOrder;
  originalIndex: number;
}
export function useCompletionGracePeriod(
  onExpire: (pending: PendingCompletion) => void,
): {
  pending: readonly PendingCompletion[];
  schedule(order: KitchenOrder, originalIndex: number): void;
  undo(orderId: string): PendingCompletion | undefined;
  settle(orderId: string): void;
  isPending(orderId: string): boolean;
};
```

- Produces: the board POSTs `COMPLETED` only after 6,000 ms unless Undo or a remote completion settles the pending action first.

- [ ] **Step 1: Write failing hook tests with fake timers**

Create `useCompletionGracePeriod.test.ts` using `renderHook`, `act`, and Vitest fake timers. Assert:

- `schedule` exposes one pending record and invokes `onExpire` once at exactly 6,000 ms.
- `undo` returns the matching record, clears its timer, and does not affect another pending order.
- `settle` cancels a pending timer without treating it as an undo.
- unmount clears every timer.

- [ ] **Step 2: Write failing board integration tests**

Add tests to `KitchenBoard.test.tsx` that assert:

- Complete order removes the ticket immediately, shows `Order #… will complete shortly` and an accessible Undo button, and sends no POST before 6,000 ms.
- Undo within the grace period restores the ticket at its prior position, restores focus, announces the cancellation, and sends no completion request.
- Expiry sends exactly one `COMPLETED` request; successful completion clears the notice and refills a truncated board only then.
- Two pending orders can expire or be undone independently.
- A newer remote `COMPLETED` event settles the local pending action and prevents the delayed duplicate POST.
- A board refresh during the grace period does not reinsert a pending ticket.
- A failed delayed POST restores the ticket and exposes Retry; a 409 reloads the authoritative board.

- [ ] **Step 3: Run the new focused tests and verify they fail**

Run:

```powershell
pnpm --filter @quickdish/staff-web exec vitest run src/features/kitchen/useCompletionGracePeriod.test.ts src/features/kitchen/KitchenBoard.test.tsx
```

Expected: FAIL because the grace-period hook and Undo UI do not exist.

- [ ] **Step 4: Implement the hook and board integration**

- Keep timer handles in a ref and pending display records in state.
- On local completion, capture the order’s index, remove it from `ordersRef` and rendered orders, schedule the delayed commit, and move focus within Preparing.
- Filter pending IDs out of reconciled snapshots.
- On Undo, reinsert the unchanged order at its captured index if it is still absent; do not call the backend.
- On expiry, use the captured version in the existing transition request. On failure, restore or reload before showing Retry.
- On a newer remote completion, call `settle(orderId)` before normal removal.
- Render one live-region notice per pending order. Use truthful pre-commit copy and an accessible label such as `Undo completion for 20261130-0001`.

- [ ] **Step 5: Style pending-completion notices and all states**

Add compact success-toned notices below the board columns with a 44px Undo control, visible focus, responsive wrapping, and no new animation requirement.

- [ ] **Step 6: Run focused staff verification**

Run:

```powershell
pnpm --filter @quickdish/staff-web exec vitest run src/features/kitchen
pnpm --filter @quickdish/staff-web typecheck
pnpm --filter @quickdish/staff-web lint
```

Expected: all commands PASS with no timers left after tests.

- [ ] **Step 7: Commit the reversible completion interaction**

```powershell
git add apps/staff-web/src/features/kitchen apps/staff-web/src/styles/kitchen.css
git commit -m "feat(staff): add undo grace period for kitchen completion"
```

---

### Task 4: Align customer progress and end-to-end coverage

**Files:**
- Modify: `apps/customer-web/src/features/order/order-model.ts:1-93`
- Modify: `apps/customer-web/src/features/order/OrderTimeline.tsx:1-54`
- Modify: `apps/customer-web/src/features/order/OrderStatus.test.tsx`
- Modify: `e2e/scan-order-pay-kitchen.spec.ts:133-164`

**Interfaces:**
- Consumes: backend statuses remain the full existing enum.
- Produces: visible customer timeline steps are Payment, Sent to the kitchen, Being prepared, Completed.
- Produces: `orderProgressStatus(status)` maps `ACCEPTED` and `READY` to `PREPARING`, while preserving the other statuses.

- [ ] **Step 1: Write failing customer progress tests**

Update `OrderStatus.test.tsx` to assert:

- `ACCEPTED`, `PREPARING`, and `READY` all show the Being prepared headline and never show removed workflow labels.
- The timeline has exactly four steps: Payment, Sent to the kitchen, Being prepared, Completed.
- A legacy `ACCEPTED` or `READY` status marks Being prepared as current rather than leaving the timeline without an `aria-current` step.
- `COMPLETED` remains terminal and displays the kitchen-complete copy.

- [ ] **Step 2: Run the customer test and verify it fails**

Run:

```powershell
pnpm --filter @quickdish/customer-web exec vitest run src/features/order/OrderStatus.test.tsx
```

Expected: FAIL because the current customer timeline exposes Accepted and Ready.

- [ ] **Step 3: Implement simplified customer copy and status normalization**

- Keep the order schemas unchanged.
- Add `orderProgressStatus(status: OrderStatusName)` in `order-model.ts`.
- Change legacy `ACCEPTED` and `READY` copy to the same safe Being prepared message as `PREPARING`.
- Replace `TIMELINE_STEPS` with the four approved visible steps.
- Make `OrderTimeline` find its current index using `orderProgressStatus(status)` while still reading timestamps from matching retained timeline events.

- [ ] **Step 4: Update the full journey test**

In `scan-order-pay-kitchen.spec.ts`:

- Click `Start order`, then `Complete order`.
- Begin waiting for the `COMPLETED` transition response before clicking Complete order, so the test waits for the six-second grace period without a fixed sleep.
- Assert the ticket disappears locally, the completion POST succeeds, and the customer page then shows completed.
- Remove every reference to Start preparing, Mark ready, and Mark served.

- [ ] **Step 5: Run customer and cross-surface verification**

Run:

```powershell
pnpm --filter @quickdish/customer-web test
pnpm --filter @quickdish/customer-web typecheck
pnpm --filter @quickdish/customer-web lint
pnpm --filter @quickdish/staff-web test
pnpm --filter @quickdish/staff-web typecheck
pnpm --filter @quickdish/staff-web lint
cd services/api
.\mvnw.cmd test
```

Expected: all commands PASS.

With the local E2E stack running, run:

```powershell
pnpm exec playwright test e2e/scan-order-pay-kitchen.spec.ts
```

Expected: the scan-to-payment-to-kitchen journey completes with two kitchen actions.

- [ ] **Step 6: Perform the UI quality gate once**

Visually inspect `/kitchen` at desktop and phone widths. Verify two columns/tabs, one action per ticket, pending Undo notices, focus recovery, and no Ready UI. Then run the required detector once:

```powershell
& 'C:\Users\maguirre\.kiro\skills\impeccable\scripts\impeccable.cmd' detect --json apps/staff-web/src/features/kitchen apps/staff-web/src/styles/kitchen.css apps/customer-web/src/features/order
```

Expected: no blocking design-detector findings.

- [ ] **Step 7: Commit customer and journey alignment**

```powershell
git add apps/customer-web/src/features/order e2e/scan-order-pay-kitchen.spec.ts
git commit -m "feat(order): align progress with two-tap kitchen flow"
```

- [ ] **Step 8: Verify the final diff is scoped**

Run:

```powershell
git status --short
git diff --check
git log -4 --oneline
```

Expected: only the approved kitchen-flow, customer-progress, tests, and design/plan documents are present; `git diff --check` is silent.
