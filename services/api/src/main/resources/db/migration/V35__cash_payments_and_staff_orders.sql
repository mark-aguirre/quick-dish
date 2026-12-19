-- Cash and counter payments, and staff-entered orders (gap #3 of the restaurant-standards audit, phase 2 of four).
--
-- A cash payment is an ordinary payments row with provider = 'CASH', environment = 'NONE', payment_method = 'cash',
-- written directly as PAID with paid_at set, so every reader that already asks "did money arrive" (status = 'PAID'
-- and paid_at is not null) answers yes for it with no cash branch: the receipt sweep, the receipt documents, the
-- payments screen, the three reports and the refund path are untouched. A staff-entered order is an ordinary order
-- with a channel and an author, so pricing, promotions, the statutory calculation, VAT, the service charge, stock
-- reservation and the immutable line snapshots are the shipped transaction.
--
-- Additive except for eight widened checks and two narrowed unique indexes. No INSERT, no UPDATE, no DELETE, no
-- column drop and no type change, so every existing restaurant, order, payment, receipt, refund and table keeps the
-- row it has. It is reversed by dropping the new columns, checks and indexes and restoring the eight checks and the
-- two indexes over their narrower definitions.
--
-- Safety on an already-populated database:
--   * The eight widened checks (payments.provider, payments.environment, payments.payment_method,
--     payments_pending_has_session, receipts.payment_method, order_refunds.provider, order_refunds.environment and
--     the refund's provider minimum) accept a strict superset of what they accepted before, so every stored row
--     satisfies the new text and the validation scan refuses nothing. Each is added NOT VALID and validated in a
--     second statement (V33's precedent), so the table takes a brief ACCESS EXCLUSIVE lock for the catalogue change
--     and a SHARE UPDATE EXCLUSIVE one for the scan rather than a long exclusive lock.
--   * The new payment columns (tendered_centavos, change_centavos, collected_by, client_request_id) are nullable and
--     null on every existing row, which is exactly what payments_cash_columns_pair requires of a non-cash row.
--   * The two defaulted non-null columns (orders.channel, dining_tables.kind) are metadata-only additions on
--     PostgreSQL 11 and later, and each default is the value every existing row logically has: every order so far
--     came from a QR code and every table so far is a table.
--   * The two settleable unique indexes are the one place a lock matters: each is a DROP INDEX plus a CREATE UNIQUE
--     INDEX on payments, which blocks writes to that table while it builds. Production runs one API replica and
--     Flyway runs with the API stopped, so no running code sees a half-applied state.
--   * Nothing is backfilled. A payment written before this step has no tender, no change and no collector, which is
--     the truth: it was settled by a provider, not at a counter.

-- ------------------------------------------------------------------ 1. A payment that arrived in the drawer

-- The tender is payment_method, not a new column: that column already is the tender dimension the payments report
-- groups by, the receipt prints and phase 3's Z-read will read, and provider = 'CASH' separates drawer money from
-- provider money. environment names which stored PayMongo credential set a row belongs to, and cash belongs to none,
-- so 'NONE' is the honest value and the biconditional below keeps the two columns from ever disagreeing.
alter table payments drop constraint payments_provider_valid;
alter table payments add constraint payments_provider_valid
    check (provider in ('PAYMONGO', 'FAKE', 'CASH')) not valid;
alter table payments validate constraint payments_provider_valid;

alter table payments drop constraint payments_environment_valid;
alter table payments add constraint payments_environment_valid
    check (environment in ('TEST', 'LIVE', 'NONE')) not valid;
alter table payments validate constraint payments_environment_valid;

alter table payments drop constraint payments_method_valid;
alter table payments add constraint payments_method_valid
    check (payment_method is null or payment_method in ('card', 'gcash', 'paymaya', 'qrph', 'cash')) not valid;
alter table payments validate constraint payments_method_valid;

-- What the cashier was handed, what they gave back, who took it, and the request key that took it. Change is stored
-- rather than recomputed: a BIR-style receipt prints it and a drawer count reconciles against it, and once a refund
-- has moved what amount_centavos means on a screen it can no longer be derived.
alter table payments add column tendered_centavos bigint;
alter table payments add column change_centavos   bigint;
alter table payments add column collected_by      uuid;
-- The idempotency key of one tender. Nullable, because a provider payment is keyed by its session rather than by a
-- staff request; required for cash, so a double-tapped Confirm replays the stored tender instead of taking money
-- twice or colliding with the settleable index below.
alter table payments add column client_request_id uuid;

alter table payments add constraint payments_collected_by_fk foreign key (restaurant_id, collected_by)
    references staff_users (restaurant_id, id) on delete restrict not valid;
alter table payments validate constraint payments_collected_by_fk;

-- A cash payment is paid, names no provider identity, and its change follows from its tender. The database owns all
-- of it, because the application is one bug away from writing a PENDING cash row the receipt sweep would then ignore
-- for ever.
alter table payments add constraint payments_cash_environment check (
    (provider = 'CASH') = (environment = 'NONE')) not valid;
alter table payments add constraint payments_cash_is_paid check (
    provider <> 'CASH' or status = 'PAID') not valid;
alter table payments add constraint payments_cash_method check (
    provider <> 'CASH' or payment_method = 'cash') not valid;
alter table payments add constraint payments_cash_has_no_provider_ids check (
    provider <> 'CASH' or (provider_session_id is null and checkout_url is null and provider_payment_id is null
        and lease_expires_at is null)) not valid;
alter table payments add constraint payments_cash_columns_pair check (
    (provider = 'CASH') = (tendered_centavos is not null and change_centavos is not null
        and collected_by is not null)) not valid;
alter table payments add constraint payments_cash_has_request_key check (
    provider <> 'CASH' or client_request_id is not null) not valid;
alter table payments add constraint payments_cash_change_reconciles check (
    tendered_centavos is null or tendered_centavos = amount_centavos + change_centavos) not valid;
-- PHP 10,000 of change catches an extra zero in the tender without ever refusing a plausible banknote.
alter table payments add constraint payments_cash_change_bounded check (
    change_centavos is null or change_centavos between 0 and 1000000) not valid;
alter table payments validate constraint payments_cash_environment;
alter table payments validate constraint payments_cash_is_paid;
alter table payments validate constraint payments_cash_method;
alter table payments validate constraint payments_cash_has_no_provider_ids;
alter table payments validate constraint payments_cash_columns_pair;
alter table payments validate constraint payments_cash_has_request_key;
alter table payments validate constraint payments_cash_change_reconciles;
alter table payments validate constraint payments_cash_change_bounded;

-- A session belongs to a payment the provider answered for. Cash never has one and is PAID from birth, so the rule
-- is relaxed for it alone and stays exactly as it was for every provider row.
alter table payments drop constraint payments_pending_has_session;
alter table payments add constraint payments_pending_has_session check (
    provider = 'CASH' or status not in ('PENDING', 'PAID')
    or (provider_session_id is not null and checkout_url is not null)) not valid;
alter table payments validate constraint payments_pending_has_session;

-- Money moves once per request key. Nulls are distinct, so provider payments (which carry none) are unaffected.
create unique index payments_client_request_key on payments (restaurant_id, client_request_id)
    where client_request_id is not null;
-- The index phase 3's X-read and drawer report scan: one cashier's collections in a window, newest first.
create index payments_cash_collected_idx on payments (restaurant_id, collected_by, paid_at desc)
    where provider = 'CASH';

-- ------------------------------------------------------- 2. At most one settleable payment per subject

-- A diner who tapped Pay, failed at the provider and then walked to the counter leaves an EXPIRED row behind. Under
-- the index as it stood that order could never be paid at all, by cash or by a fresh checkout. The invariant every
-- reader actually depends on is narrower than "one payment": at most one PAID payment and at most one live one, which
-- is what the status predicate states. Every reader that must see a single row already filters on status or on PAID.
drop index payments_restaurant_order_key;
create unique index payments_restaurant_order_key on payments (restaurant_id, order_id)
    where order_id is not null and status in ('CREATING', 'PENDING', 'PAID');
drop index payments_restaurant_share_key;
create unique index payments_restaurant_share_key on payments (restaurant_id, tab_share_id)
    where tab_share_id is not null and status in ('CREATING', 'PENDING', 'PAID');

-- --------------------------------------------------------------------------- 3. The receipt prints cash

-- ReceiptIssuer copies the payment's method onto the receipt, so the receipt has to accept the same five names or a
-- cash sale would print no method at all.
alter table receipts drop constraint receipts_payment_method_valid;
alter table receipts add constraint receipts_payment_method_valid check (
    payment_method is null or payment_method in ('card', 'gcash', 'paymaya', 'qrph', 'cash')) not valid;
alter table receipts validate constraint receipts_payment_method_valid;

-- ------------------------------------------------------------- 4. Cash out of the drawer is a refund row

-- A cash refund is written SUCCEEDED with settled_at set in the same transaction that takes the money out of the
-- drawer: there is no provider to wait for, so a REQUESTED row would be a lie the reconciliation pass would then
-- chase for ever. The unsettled index is partial on the waiting states, so that pass never sees a cash row.
alter table order_refunds drop constraint order_refunds_provider_valid;
alter table order_refunds add constraint order_refunds_provider_valid
    check (provider in ('PAYMONGO', 'FAKE', 'CASH')) not valid;
alter table order_refunds validate constraint order_refunds_provider_valid;

alter table order_refunds drop constraint order_refunds_environment_valid;
alter table order_refunds add constraint order_refunds_environment_valid
    check (environment in ('TEST', 'LIVE', 'NONE')) not valid;
alter table order_refunds validate constraint order_refunds_environment_valid;

-- PayMongo's 100-centavo minimum is a fact about PayMongo. A drawer has no minimum: a peso can be handed back.
alter table order_refunds drop constraint order_refunds_amount_meets_provider_minimum;
alter table order_refunds add constraint order_refunds_amount_meets_provider_minimum check (
    provider = 'CASH' or amount_centavos = 0 or amount_centavos >= 100) not valid;
alter table order_refunds validate constraint order_refunds_amount_meets_provider_minimum;

alter table order_refunds add constraint order_refunds_cash_is_settled check (
    provider <> 'CASH' or (status = 'SUCCEEDED' and provider_refund_id is null
        and provider_transfer_link is null and lease_expires_at is null)) not valid;
alter table order_refunds validate constraint order_refunds_cash_is_settled;

-- ------------------------------------------------------------------ 5. Where an order came from, and who entered it

-- Three channels, immutable per order. The reports, the kitchen ticket and phase 3's Z-read all separate
-- self-service sales from counter sales, and the biconditional makes "a staff order with no author" and "a diner
-- order with one" unrepresentable. Delivery and pickup-with-an-ETA are not in this phase and are deliberately not in
-- the list, so adding them later is a widened check rather than a remodel.
alter table orders add column channel varchar(16) not null default 'DINE_IN_QR';
alter table orders add column created_by_staff_id uuid;
alter table orders add constraint orders_channel_valid check (
    channel in ('DINE_IN_QR', 'DINE_IN_STAFF', 'TAKEOUT')) not valid;
alter table orders add constraint orders_channel_author check (
    (channel = 'DINE_IN_QR') = (created_by_staff_id is null)) not valid;
alter table orders add constraint orders_created_by_staff_fk foreign key (restaurant_id, created_by_staff_id)
    references staff_users (restaurant_id, id) on delete restrict not valid;
alter table orders validate constraint orders_channel_valid;
alter table orders validate constraint orders_channel_author;
alter table orders validate constraint orders_created_by_staff_fk;
create index orders_restaurant_channel_idx on orders (restaurant_id, channel, created_at);

-- ------------------------------------------------------------------------ 6. The counter as a service point

-- orders.table_id and orders.table_label are not null and are read everywhere: the kitchen board, the ticket, the
-- receipt, the payments screen, the claim detail, the promotion analytics and the by-table report. A takeout sale is
-- therefore attached to a reserved service point -- one dining_tables row per restaurant with kind = 'COUNTER',
-- created on first use -- rather than to a null table. "Counter" is a truthful answer to "where was this sold", and
-- not one read site changes. The scene resolver reads kind = 'TABLE' only, so the service point's token resolves to
-- nothing and no QR code for it exists anywhere.
alter table dining_tables add column kind varchar(12) not null default 'TABLE';
alter table dining_tables add constraint dining_tables_kind_valid check (kind in ('TABLE', 'COUNTER')) not valid;
alter table dining_tables validate constraint dining_tables_kind_valid;
create unique index dining_tables_counter_key on dining_tables (restaurant_id) where kind = 'COUNTER';
