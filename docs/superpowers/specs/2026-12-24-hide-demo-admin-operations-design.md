# Hide Demo Admin Operations Design

## Intent

Make the public demo Admin sidebar match the real Admin sidebar by omitting the entire **Operations** navigation group. The demo remains read-only and retains direct route access.

## Scope

- Hide the Operations heading and all Operations links when the profile roles are exactly the demo Admin experience (`["DEMO"]`).
- Preserve the existing real Admin behavior.
- Preserve Operations navigation for Manager, Cashier, Kitchen, Demo Cashier, and Demo Kitchen profiles.
- Do not change route authorization, landing paths, API permissions, or demo read-only enforcement.

## Approaches

1. **Hide the group in `groupedRoutesFor` (selected).** Extend the existing real Admin presentation rule to the demo Admin profile. This changes sidebar composition without changing access.
2. Remove Operations route access from demo Admin. Rejected because it would change authorization and direct navigation beyond the requested sidebar change.
3. Hide the group in `AppShell`. Rejected because it would duplicate access-policy logic in the rendering layer.

## Verification

Focused access-policy and AppShell tests must prove the Demo Admin sidebar omits Operations while station demo navigation remains unchanged.
