# Kitchen Two-Tap Flow Design

## Intent

QuickDish kitchen staff currently move every order through four manual actions: Start preparing, Begin cooking, Mark ready, and Mark served. For the small and medium Philippine restaurants QuickDish targets, those distinctions add work without helping the kitchen finish orders.

The approved flow gives the kitchen ownership of the full operational lifecycle in two taps: **Start order**, then **Complete order**.

## Goals

- Reduce a paid order from four staff actions to two.
- Show only one obvious primary action on each ticket.
- Keep paid orders visible until the kitchen starts them, then keep them in Preparing until completion.
- Remove completed tickets from the active board immediately.
- Protect an accidental completion with a six-second Undo action instead of a confirmation dialog.
- Keep optimistic concurrency, tenant isolation, paid-only kitchen visibility, live updates, keyboard focus, and offline safeguards intact.

## Non-goals and anti-goals

- Do not track a separate ready-for-service or delivered-to-table handoff.
- Do not add a waiter or runner workflow.
- Do not add configuration for alternate kitchen flows.
- Do not delete historical `ACCEPTED` or `READY` values from stored orders or timelines.
- Do not add a confirmation dialog to normal progress.
- Do not let the UI claim completion when the backend rejected or never received the transition.

## Approaches considered

### A. Kitchen handoff

Kitchen staff would tap Start and Ready; serving staff would tap Served. This preserves delivery truth and cuts kitchen work to two taps, but still leaves a third operational action and a separate ready queue.

### B. Kitchen completion, selected

Kitchen staff tap Start order and Complete order. The Ready lane and served confirmation are removed. This is the approved direction because it gives the lean restaurant team the shortest complete workflow.

## Selected behavior

The active path is:

```text
NEW --Start order--> PREPARING --Complete order--> COMPLETED
```

- A New ticket offers **Start order** and targets `PREPARING`.
- A Preparing ticket offers **Complete order** and targets `COMPLETED`.
- The board contains only **New orders** and **Preparing** lanes, counts, and mobile tabs.
- Clicking Complete order hides the ticket locally and presents a six-second Undo action.
- The completion request is committed after the grace period. Undo cancels the pending request and restores the ticket at its prior position.
- If the delayed request fails or conflicts, the board reconciles with the server, restores any still-active order, and offers the existing retry path.
- Multiple orders may be pending completion independently.
- A completion received from another live screen settles the local pending action and prevents a duplicate request.
- Completed means the kitchen finished the order. QuickDish does not separately confirm table delivery.

## Historical status compatibility

The `ACCEPTED` and `READY` enum values remain valid for historical records and orders active during deployment. The kitchen board groups either legacy status into Preparing and offers Complete order. The backend permits those legacy active states to move directly to `COMPLETED`, while refusing new attempts to enter them from `NEW` or `PREPARING`.

Customer order progress uses the simplified visible path: Payment, Sent to the kitchen, Being prepared, Completed. If an older order is still `ACCEPTED` or `READY`, the customer view treats it as Being prepared until the order actually reaches `COMPLETED`.

## States and safeguards

- **Loading and empty:** two-column skeleton and two matching empty states.
- **Offline or reconnecting:** both action buttons stay disabled, as today.
- **Start pending:** the ticket remains visible with its busy state until the backend accepts `PREPARING`.
- **Completion grace period:** the ticket is hidden only on the initiating screen; an Undo control remains available for six seconds.
- **Completion failure:** restore the ticket and announce the failure without losing its version or tenant scope.
- **Remote completion:** remove the ticket and cancel any local delayed duplicate.
- **Truncated board:** refill only after completion is committed.
- **Accessibility:** retain 44px controls, visible focus, status announcements, keyboard focus recovery, and reduced-motion behavior.

## Visual direction

Use the existing QuickDish staff design system. New remains the mango-highlighted arrival state, Preparing remains the active work state, and the completion action uses the prominent mango treatment shown in the approved mockup. The board remains flat, dense, and optimized for fast scanning. No new visual language, dependency, or navigation pattern is introduced.
