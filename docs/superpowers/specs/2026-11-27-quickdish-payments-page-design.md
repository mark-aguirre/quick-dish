# QuickDish Payments Page Design

## Intent

Replace the basic staff payment table with a fast, read-only monitoring workspace. Restaurant administrators should see collected, pending, and failed activity at a glance, inspect the related order, copy a safe transaction reference, print a payment record, and export the current result set without gaining any ability to change provider-confirmed payment outcomes.

## Goals

- Match the friendly QuickDish staff-console visual language and supplied Payments reference.
- Keep provider/backend status authoritative and financially accurate.
- Support date range, status-group filters, server-side search, selection, responsive details, printing, and safe CSV export.
- Preserve tenant scoping, ADMIN authorization, masked provider references, and WCAG 2.2 AA behavior.

## Non-goals and anti-goals

- No collection, checkout, manual confirmation, retry, refund execution, or payment-method selection.
- No invented transaction values, sensitive provider payloads, full payment identifiers, card data, or fake analytics.
- No claim that the payment record is a BIR receipt.

## Approved approach

### Selected: expand the existing read model and redesign the existing page

Extend the current staff payment response with order number, table label, a nullable verified payment method, grouped summary totals, and parameterized search. Capture the payment method only from a verified PayMongo paid webhook and leave older or unavailable values blank. Keep provider identifiers masked. The frontend combines this response with the existing order-detail endpoint, generates filtered CSV by walking all matching pages, and prints only the selected payment record.

### Rejected: frontend-only composition

The existing payment API lacks order/table/method fields and server-side search, so a frontend-only build would either miss requirements or misrepresent unavailable data.

### Rejected: permanent sample-data page

Static sample transactions would replace working integrations and could display false financial information.

## Interface

Desktop uses a compact header, four summary cards, a search/filter toolbar, a 58/42 activity-and-details split, a pending-provider notice, and a bottom help strip. Tablet collapses to a two-column summary grid with the details below or in a drawer. Mobile uses payment cards and a full-width details section without horizontal scrolling.

Successful means `PAID`; pending groups `CREATING` and `PENDING`; failed groups `FAILED` and `EXPIRED`. Refunds remain zero and non-interactive because QuickDish has no authorized refund model. Unknown payment methods display as unavailable rather than being inferred.

## States and safety

Provide skeleton loading, empty results with Clear filters, load error with Retry, delayed-provider messaging, explicit text-and-icon statuses, keyboard-selectable rows, focus restoration/announcements, and reduced motion. Printing excludes navigation and controls. Export includes only order number, table, safe method label, amount, status, masked transaction reference, and timestamp.