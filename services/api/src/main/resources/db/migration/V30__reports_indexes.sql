-- The one index the Reports area needs (roadmap item 6). Additive only: one partial index, no INSERT, no UPDATE,
-- no DELETE, no new column, no column drop and no type change, so every existing restaurant, order, payment and
-- receipt is untouched and the step is re-runnable against a restored backup. It is reversed by dropping the index.
--
-- Why it is needed: every report starts from the same window, "the confirmed payments of this restaurant between
-- two instants", and orders itself by the moment the payment was confirmed. The existing
-- payments_restaurant_status_idx is (restaurant_id, status, created_at), so a paid_at range over it still filters
-- rows after the index scan, and payments_restaurant_created_idx is ordered by the wrong column. Nothing else
-- these queries touch needs a new index: the order join uses orders (restaurant_id, id), the line join uses
-- order_items_restaurant_order_id_id_key (restaurant_id, order_id, id), the refunds use order_refunds_order_idx,
-- the frozen calculation uses calculation_snapshots (restaurant_id, id) and the receipt uses
-- receipts_order_key (restaurant_id, order_id).
--
-- Safety on an already-populated database: a plain CREATE INDEX takes a SHARE lock on payments, which blocks
-- writes to that table (reads continue) while the index is built. At the V1 deployment's scale -- one API replica,
-- one restaurant's payments per tenant row -- that is milliseconds, and migrations already run with the API
-- stopped. CREATE INDEX CONCURRENTLY is deliberately not used: Flyway runs each migration inside a transaction and
-- Postgres refuses CONCURRENTLY there. If this ever has to run against a large live table, split it into its own
-- manually applied step first.
--
-- The predicate matches the reports' own predicate exactly (status = 'PAID' and paid_at is not null, which
-- payments_paid_has_paid_at already guarantees for a PAID row), so the index holds only the rows a report reads
-- and costs nothing on the checkout path, where a payment is written as CREATING or PENDING.
create index payments_restaurant_paid_at_idx
    on payments (restaurant_id, paid_at)
    where status = 'PAID' and paid_at is not null;
