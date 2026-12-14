-- Refund, void, cancel and staff order edit (roadmap item 3).
--
-- What a staff member does to a placed order: cancelling it, refunding all or part of its payment, and taking
-- units off its lines. Money is whole PHP centavos in bigint, every row carries its restaurant_id, every unique
-- key starts with it, references are composite (restaurant_id, id), and no foreign key cascades, so financial
-- history can never be removed by deleting something else.
--
-- Safe on a populated database: every check added to an existing table admits every row that exists today (the
-- allowed value sets only grow, and the new payment counters default to 0), every new column has a constant
-- default so Postgres records it in the catalogue without rewriting a row, and the three new tables are purely
-- additive. The one statement that could fail on real data is the new unique index on a payment's provider
-- payment id, so it is preceded by a check that counts the duplicates and names the remedy. Flyway runs this
-- inside one transaction, so a failure anywhere leaves nothing half-written.

-- 1. The new order status. The allowed set only grows, so no stored row can violate either replaced check.
alter table orders
    drop constraint orders_status_valid,
    add constraint orders_status_valid check (status in (
        'AWAITING_PAYMENT', 'PAYMENT_FAILED', 'NEW', 'ACCEPTED', 'PREPARING', 'READY', 'COMPLETED',
        'CANCELLED'));
alter table order_status_events
    drop constraint order_status_events_status_valid,
    add constraint order_status_events_status_valid check (status in (
        'AWAITING_PAYMENT', 'PAYMENT_FAILED', 'NEW', 'ACCEPTED', 'PREPARING', 'READY', 'COMPLETED',
        'CANCELLED'));

-- 2. The payment's refund totals and the refund-safe provider key.
alter table payments
    add column refunded_centavos       bigint not null default 0,
    add column refund_pending_centavos bigint not null default 0;
alter table payments
    add constraint payments_refund_amounts_non_negative check (
        refunded_centavos >= 0 and refund_pending_centavos >= 0),
    add constraint payments_refund_within_amount check (
        refunded_centavos + refund_pending_centavos <= amount_centavos);

-- A refund webhook names a payment, not a checkout session, so the lookup that finds which restaurant's secret to
-- verify with needs this key to be single-valued. One PayMongo payment settles one session and a session belongs to
-- one payment row, so no existing database can hold a duplicate; the check below says so in a sentence instead of
-- leaving an operator with an index name.
do $$
declare
    duplicates bigint;
begin
    select count(*) into duplicates from (
        select provider, environment, provider_payment_id
          from payments
         where provider_payment_id is not null
         group by provider, environment, provider_payment_id
        having count(*) > 1) d;
    if duplicates > 0 then
        raise exception 'V27 cannot run: % provider payment ids are held by more than one payment row. '
                        'Resolve them before migrating (each PayMongo payment settles exactly one payment).',
                        duplicates
            using errcode = 'integrity_constraint_violation';
    end if;
end;
$$;
create unique index payments_provider_payment_key
    on payments (provider, environment, provider_payment_id)
    where provider_payment_id is not null;

alter table payments
    drop constraint payments_reconciliation_code_valid,
    add constraint payments_reconciliation_code_valid check (
        reconciliation_code is null
        or reconciliation_code in ('STALE_UNPAID', 'ABANDONED_CREATING', 'EXTERNAL_REFUND'));

-- 3. The staff action trail. Insert-only, one row per staff act on an order, including the ones that move no
-- money. It is the provenance a future ledger and a future audit log both need, and it is what the per-tenant rate
-- cap counts.
create table order_staff_actions (
    id            uuid primary key,
    restaurant_id uuid         not null references restaurants (id),
    order_id      uuid         not null,
    action        varchar(30)  not null,
    reason_code   varchar(30)  not null,
    note          varchar(280),
    actor_id      uuid         not null,
    refund_id     uuid,
    -- The caller's own key, so a double-tapped confirm is a replay of the act rather than a second act. Nullable
    -- because the expiry pass and reconciliation write actions with no caller behind them.
    client_request_id uuid,
    created_at    timestamptz  not null,
    constraint order_staff_actions_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_staff_actions_client_request_key unique (restaurant_id, client_request_id),
    constraint order_staff_actions_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint order_staff_actions_actor_fk foreign key (restaurant_id, actor_id)
        references staff_users (restaurant_id, id),
    constraint order_staff_actions_action_valid check (action in (
        'CANCEL_UNPAID', 'CANCEL_PAID', 'REFUND_FULL', 'REFUND_AMOUNT', 'REFUND_LINES')),
    constraint order_staff_actions_reason_valid check (reason_code in (
        'CUSTOMER_CANCELLED', 'ITEM_UNAVAILABLE', 'WRONG_ORDER', 'KITCHEN_ERROR', 'DUPLICATE_ORDER',
        'PRICE_DISPUTE', 'OTHER')),
    -- A free-text note is optional except for OTHER, where it is the only explanation there is.
    constraint order_staff_actions_note_valid check (
        (reason_code <> 'OTHER' and (note is null or char_length(btrim(note)) between 1 and 280))
        or (reason_code = 'OTHER' and char_length(btrim(note)) between 1 and 280)),
    constraint order_staff_actions_note_printable check (note is null or note !~ '[[:cntrl:]]'),
    -- An unpaid cancel never names a refund; every explicit refund action always does. A paid cancel is the one
    -- action that may go either way, and only for one reason: an order with no payment row at all (a zero-pay
    -- order) is cancelled with nothing to refund. That last rule is about rows in another table, so RefundService
    -- owns it and this constraint deliberately stops short of it.
    constraint order_staff_actions_refund_matches_action check (
        (action = 'CANCEL_UNPAID' and refund_id is null)
        or (action in ('REFUND_FULL', 'REFUND_AMOUNT', 'REFUND_LINES') and refund_id is not null)
        or (action = 'CANCEL_PAID'))
);
create index order_staff_actions_order_idx on order_staff_actions (restaurant_id, order_id, created_at);
create index order_staff_actions_tenant_window_idx on order_staff_actions (restaurant_id, created_at);

-- 4. The refunds. order_staff_actions.refund_id is deliberately not a foreign key in the statement above: the
-- refund row is written first in the same transaction, and the constraint is added once order_refunds exists, so
-- the file reads top to bottom.
create table order_refunds (
    id                              uuid primary key,
    restaurant_id                   uuid        not null references restaurants (id),
    order_id                        uuid        not null,
    payment_id                      uuid        not null,
    -- The post-refund calculation of the order, written in the same transaction as this row.
    resulting_snapshot_id           uuid        not null,
    kind                            varchar(20) not null,
    status                          varchar(12) not null,
    -- What the diner gets back, and the components it is made of. The identity below is the whole point of the
    -- table: a receipt can state the VAT and the statutory discount that went back, not just a total.
    amount_centavos                 bigint      not null,
    gross_centavos                  bigint      not null,
    merchant_discount_centavos      bigint      not null,
    vat_exempt_centavos             bigint      not null,
    statutory_discount_centavos     bigint      not null,
    currency                        varchar(3)  not null default 'PHP',
    reason_code                     varchar(30) not null,
    actor_id                        uuid        not null,
    client_request_id               uuid        not null,
    provider                        varchar(20) not null,
    environment                     varchar(4)  not null,
    provider_refund_id              varchar(120),
    provider_reason                 varchar(30) not null,
    -- QR Ph refunds come back as a link the diner has three days to claim, and nothing moves until they do. It is
    -- a bearer capability: it is never logged, never in an error message and never in a metric.
    provider_transfer_link          varchar(512),
    failure_code                    varchar(40),
    attempt_count                   integer     not null default 0,
    lease_expires_at                timestamptz,
    next_attempt_at                 timestamptz,
    requested_at                    timestamptz not null,
    settled_at                      timestamptz,
    created_at                      timestamptz not null default now(),
    updated_at                      timestamptz not null default now(),
    constraint order_refunds_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_refunds_client_request_key unique (restaurant_id, client_request_id),
    constraint order_refunds_provider_refund_key unique (provider, environment, provider_refund_id),
    constraint order_refunds_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint order_refunds_payment_fk foreign key (restaurant_id, payment_id)
        references payments (restaurant_id, id),
    constraint order_refunds_snapshot_fk foreign key (restaurant_id, resulting_snapshot_id)
        references calculation_snapshots (restaurant_id, id),
    constraint order_refunds_actor_fk foreign key (restaurant_id, actor_id)
        references staff_users (restaurant_id, id),
    constraint order_refunds_kind_valid check (kind in ('FULL', 'AMOUNT', 'LINES')),
    constraint order_refunds_status_valid check (status in ('REQUESTED', 'PENDING', 'SUCCEEDED', 'FAILED')),
    constraint order_refunds_provider_valid check (provider in ('PAYMONGO', 'FAKE')),
    constraint order_refunds_environment_valid check (environment in ('TEST', 'LIVE')),
    constraint order_refunds_currency_php check (currency = 'PHP'),
    constraint order_refunds_amounts_non_negative check (
        amount_centavos >= 0 and gross_centavos >= 0 and merchant_discount_centavos >= 0
        and vat_exempt_centavos >= 0 and statutory_discount_centavos >= 0),
    -- A refund of nothing is a void: it takes units off the ticket that cost the diner nothing (a free reward
    -- line, or a cancel after earlier refunds already returned everything). It is never sent to the provider and
    -- is settled on the spot, so it can carry no provider id. An amount refund of zero is meaningless and the
    -- request schema already forbids it.
    constraint order_refunds_zero_amount_is_a_void check (
        amount_centavos > 0
        or (kind in ('FULL', 'LINES') and provider_refund_id is null and status = 'SUCCEEDED')),
    -- PayMongo's documented minimum is 100 centavos, so a row between 1 and 99 could never have been sent.
    -- RefundService refuses that range with 409 refund-below-provider-minimum; this says so in storage too.
    constraint order_refunds_amount_meets_provider_minimum check (
        amount_centavos = 0 or amount_centavos >= 100),
    -- A claim link belongs to a refund that reached the provider, and only ever to one that did.
    constraint order_refunds_transfer_link_needs_provider check (
        provider_transfer_link is null or provider_refund_id is not null),
    -- Printable ASCII only, which is the same rule ProviderRefund applies: absolute https, no space, no control
    -- character and nothing outside ASCII. The URL's own punctuation is not spelled out as a bracket expression,
    -- because '[' and ']' cannot be escaped inside one and the attempt produces a regex Postgres refuses outright.
    -- The length is checked with char_length rather than a repetition count: Postgres caps a regex repetition at
    -- 255, so '{3,500}' is not a large bound but an invalid expression, and the first claim link stored would have
    -- failed with 'invalid regular expression' instead of being accepted.
    constraint order_refunds_transfer_link_is_https check (
        provider_transfer_link is null
        or (char_length(provider_transfer_link) between 11 and 512
            and provider_transfer_link ~ '^https://[!-~]+$')),
    -- The same identity the calculation snapshots reconcile by, read as a difference.
    constraint order_refunds_components_reconcile check (
        amount_centavos = gross_centavos - merchant_discount_centavos - vat_exempt_centavos
            - statutory_discount_centavos),
    constraint order_refunds_reason_valid check (reason_code in (
        'CUSTOMER_CANCELLED', 'ITEM_UNAVAILABLE', 'WRONG_ORDER', 'KITCHEN_ERROR', 'DUPLICATE_ORDER',
        'PRICE_DISPUTE', 'OTHER')),
    -- Only the four values PayMongo documents are ever sent; our own codes stay internal.
    constraint order_refunds_provider_reason_valid check (provider_reason in (
        'duplicate', 'fraudulent', 'requested_by_customer', 'others')),
    constraint order_refunds_refund_id_format check (
        provider_refund_id is null or provider_refund_id ~ '^(rf|ref)_[A-Za-z0-9_]{8,100}$'),
    constraint order_refunds_attempts_non_negative check (attempt_count >= 0),
    -- A settled row says when, a waiting row does not; a failed row says why.
    constraint order_refunds_settled_consistent check (
        (status in ('REQUESTED', 'PENDING') and settled_at is null)
        or (status in ('SUCCEEDED', 'FAILED') and settled_at is not null)),
    constraint order_refunds_failure_consistent check (
        (status = 'FAILED') = (failure_code is not null)),
    -- A lease belongs to a row some worker is responsible for, which is both waiting states: transaction A leases
    -- a REQUESTED row, and the reconciliation pass leases a stale PENDING one before it asks the provider. A
    -- terminal row never carries one, which is what transaction B and the pass both clear.
    constraint order_refunds_lease_only_while_unsettled check (
        status in ('REQUESTED', 'PENDING') or lease_expires_at is null)
);
create index order_refunds_order_idx on order_refunds (restaurant_id, order_id, created_at);
create index order_refunds_payment_idx on order_refunds (restaurant_id, payment_id, created_at);
-- The reconciliation pass reads across restaurants because it serves all of them; every row it then writes is
-- addressed by its own restaurant id and id.
create index order_refunds_unsettled_idx on order_refunds (next_attempt_at, requested_at, id)
    where status in ('REQUESTED', 'PENDING');

alter table order_staff_actions
    add constraint order_staff_actions_refund_fk foreign key (restaurant_id, refund_id)
        references order_refunds (restaurant_id, id);

create table order_refund_lines (
    id                 uuid        primary key,
    restaurant_id      uuid        not null references restaurants (id),
    order_id           uuid        not null,
    refund_id          uuid        not null,
    order_item_id      uuid        not null,
    -- How many units of that line this refund took back, and what they were worth.
    quantity           integer     not null,
    gross_centavos     bigint      not null,
    amount_centavos    bigint      not null,
    created_at         timestamptz not null default now(),
    constraint order_refund_lines_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_refund_lines_refund_item_key unique (restaurant_id, refund_id, order_item_id),
    constraint order_refund_lines_refund_fk foreign key (restaurant_id, refund_id)
        references order_refunds (restaurant_id, id),
    constraint order_refund_lines_item_fk foreign key (restaurant_id, order_id, order_item_id)
        references order_items (restaurant_id, order_id, id),
    constraint order_refund_lines_quantity_positive check (quantity > 0),
    constraint order_refund_lines_amounts_non_negative check (
        gross_centavos >= 0 and amount_centavos >= 0)
);
create index order_refund_lines_item_idx on order_refund_lines (restaurant_id, order_id, order_item_id);

-- 5. Append-only enough. A refund row's money, actor, reason, order, payment and snapshot never change, nothing is
-- ever deleted, and the status only moves forward. The guard is the same shape as
-- guard_promotion_reservation_state.
create function guard_order_refund_change() returns trigger
    language plpgsql as
$$
begin
    if tg_op = 'DELETE' then
        raise exception 'Order refunds are a permanent record'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.restaurant_id <> new.restaurant_id or old.order_id <> new.order_id
       or old.payment_id <> new.payment_id or old.resulting_snapshot_id <> new.resulting_snapshot_id
       or old.kind <> new.kind or old.amount_centavos <> new.amount_centavos
       or old.gross_centavos <> new.gross_centavos
       or old.merchant_discount_centavos <> new.merchant_discount_centavos
       or old.vat_exempt_centavos <> new.vat_exempt_centavos
       or old.statutory_discount_centavos <> new.statutory_discount_centavos
       or old.currency <> new.currency or old.reason_code <> new.reason_code
       or old.actor_id <> new.actor_id or old.client_request_id <> new.client_request_id
       or old.provider <> new.provider or old.environment <> new.environment
       or old.provider_reason <> new.provider_reason or old.requested_at <> new.requested_at then
        raise exception 'What an order refund records cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.status <> new.status and not (
           (old.status = 'REQUESTED' and new.status in ('PENDING', 'SUCCEEDED', 'FAILED'))
        or (old.status = 'PENDING' and new.status in ('SUCCEEDED', 'FAILED'))) then
        raise exception 'An order refund cannot move from % to %', old.status, new.status
            using errcode = 'integrity_constraint_violation';
    end if;
    -- The provider's own id and the claim link it may issue are each written once, when they become known.
    if old.provider_refund_id is not null and new.provider_refund_id is distinct from old.provider_refund_id then
        raise exception 'A provider refund id cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.provider_transfer_link is not null
       and new.provider_transfer_link is distinct from old.provider_transfer_link then
        raise exception 'A refund claim link cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;
create trigger order_refunds_guard
    before update or delete on order_refunds
    for each row execute function guard_order_refund_change();

create function refuse_order_refund_line_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Order refund lines are immutable'
        using errcode = 'integrity_constraint_violation';
end;
$$;
create trigger order_refund_lines_immutable
    before update or delete on order_refund_lines
    for each row execute function refuse_order_refund_line_change();

create function refuse_order_staff_action_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Order staff actions are an append-only record'
        using errcode = 'integrity_constraint_violation';
end;
$$;
create trigger order_staff_actions_immutable
    before update or delete on order_staff_actions
    for each row execute function refuse_order_staff_action_change();

-- 6. The counters cannot lie. Deferred, so a refund row and its payment counters are written in one transaction
-- and checked when that transaction commits, exactly like promotion_usage_counters.
create function check_payment_refund_reconciliation() returns trigger
    language plpgsql as
$$
declare
    succeeded bigint;
    waiting   bigint;
begin
    select coalesce(sum(amount_centavos) filter (where status = 'SUCCEEDED'), 0),
           coalesce(sum(amount_centavos) filter (where status in ('REQUESTED', 'PENDING')), 0)
      into succeeded, waiting
      from order_refunds
     where restaurant_id = new.restaurant_id and payment_id = new.payment_id;
    if not exists (
        select 1 from payments p
         where p.restaurant_id = new.restaurant_id and p.id = new.payment_id
           and p.refunded_centavos = succeeded and p.refund_pending_centavos = waiting) then
        raise exception 'Payment refund totals do not match their refunds'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;
create constraint trigger order_refunds_reconcile
    after insert or update on order_refunds
    deferrable initially deferred
    for each row execute function check_payment_refund_reconciliation();

-- The payment side of the same proof, keyed by the row that changed. The guard is scoped so an ordinary payment
-- update (a lease, a session, a settlement) does not pay for this query.
create function check_payment_refund_totals() returns trigger
    language plpgsql as
$$
declare
    succeeded bigint;
    waiting   bigint;
begin
    select coalesce(sum(amount_centavos) filter (where status = 'SUCCEEDED'), 0),
           coalesce(sum(amount_centavos) filter (where status in ('REQUESTED', 'PENDING')), 0)
      into succeeded, waiting
      from order_refunds
     where restaurant_id = new.restaurant_id and payment_id = new.id;
    if new.refunded_centavos <> succeeded or new.refund_pending_centavos <> waiting then
        raise exception 'Payment refund totals do not match their refunds'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;
create constraint trigger payments_refund_totals_reconcile
    after update on payments
    deferrable initially deferred
    for each row when (new.refunded_centavos is distinct from old.refunded_centavos
                       or new.refund_pending_centavos is distinct from old.refund_pending_centavos)
    execute function check_payment_refund_totals();

-- 7. Snapshot provenance. Nothing else about calculation_snapshots changes: a REFUND_REMAINDER row is an ordinary
-- row of that table and must satisfy every constraint already on it. The two identities the table carries by
-- construction (vat_exempt = eligible_gross - eligible_base, and discount = round_half_up(20% x eligible_base))
-- are deliberately not constraints: the second is false of an amount-mode remainder row, because the refund's
-- statutory component has to telescope.
alter table calculation_snapshots
    add column kind varchar(20) not null default 'CHARGE';
alter table calculation_snapshots
    add constraint calculation_snapshots_kind_valid check (kind in ('CHARGE', 'REFUND_REMAINDER'));

-- 8. Promotion capacity reversal.
alter table promotion_usage_counters
    add column reversed_redemptions       bigint not null default 0,
    add column reversed_discount_centavos bigint not null default 0;
alter table promotion_usage_counters
    add constraint promotion_usage_counters_reversed_non_negative check (
        reversed_redemptions >= 0 and reversed_discount_centavos >= 0);

-- Exactly three constraints change. The two that look as though they should are deliberately left alone:
-- promotion_reservations_settled_with_state is (state = 'RESERVED') = (settled_at is null) and
-- promotion_reservations_lease_only_while_reserved is state = 'RESERVED' or lease_expires_at is null, both of
-- which already admit REVERSED word for word. settled_at therefore keeps meaning when the reservation was
-- redeemed, not when it last moved, which is what keeps a closed campaign report in the date window it was closed
-- in; a reversal's own time is on the refund row and the staff action row.
alter table promotion_reservations
    drop constraint promotion_reservations_state_valid,
    add constraint promotion_reservations_state_valid check (
        state in ('RESERVED', 'REDEEMED', 'RELEASED', 'REVERSED')),
    drop constraint promotion_reservations_reason_valid,
    add constraint promotion_reservations_reason_valid check (
        release_reason is null or release_reason in ('EXPIRED', 'SUPERSEDED', 'CANCELLED', 'REFUNDED')),
    drop constraint promotion_reservations_reason_with_state,
    add constraint promotion_reservations_reason_with_state check (
        (state in ('RELEASED', 'REVERSED')) = (release_reason is not null));

-- The V19 state guard gains one allowed move, REDEEMED -> REVERSED, and nothing else. The triggers keep pointing
-- at the same function names, so no trigger is dropped and recreated.
create or replace function guard_promotion_reservation_state() returns trigger
    language plpgsql as
$$
begin
    if tg_op = 'DELETE' then
        raise exception 'Promotion reservations are a permanent record'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.restaurant_id <> new.restaurant_id or old.promotion_id <> new.promotion_id
       or old.order_id <> new.order_id or old.application_id <> new.application_id
       or old.revision_number <> new.revision_number or old.holds_capacity <> new.holds_capacity
       or old.redemptions <> new.redemptions or old.discount_centavos <> new.discount_centavos
       or old.reserved_at <> new.reserved_at or old.expires_at <> new.expires_at then
        raise exception 'What a promotion reservation holds cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.state <> new.state
       and not (old.state = 'RESERVED' or (old.state = 'RELEASED' and new.state = 'REDEEMED')
                or (old.state = 'REDEEMED' and new.state = 'REVERSED')) then
        raise exception 'A promotion reservation cannot move from % to %', old.state, new.state
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;

-- The reconciliation adds two sums and changes none of the four it already had, in particular
-- redeemed_count = sum(redemptions) filter (where state = 'REDEEMED'). The filters are disjoint, so a row that
-- moves REDEEMED -> REVERSED leaves redeemed_* and enters reversed_* in the same breath: the capacity a reversal
-- frees is freed by the move itself, and reversed_* is a reporting counter and nothing more. Every existing row
-- has reversed_* = 0 and an empty REVERSED set sums to 0, so every existing campaign still reconciles the moment
-- this step finishes.
create or replace function check_promotion_usage_reconciliation() returns trigger
    language plpgsql as
$$
declare
    reserved_count    bigint;
    reserved_discount bigint;
    redeemed_count    bigint;
    redeemed_discount bigint;
    reversed_count    bigint;
    reversed_discount bigint;
begin
    select coalesce(sum(redemptions) filter (where state = 'RESERVED' and holds_capacity), 0),
           coalesce(sum(discount_centavos) filter (where state = 'RESERVED' and holds_capacity), 0),
           coalesce(sum(redemptions) filter (where state = 'REDEEMED'), 0),
           coalesce(sum(discount_centavos) filter (where state = 'REDEEMED'), 0),
           coalesce(sum(redemptions) filter (where state = 'REVERSED'), 0),
           coalesce(sum(discount_centavos) filter (where state = 'REVERSED'), 0)
      into reserved_count, reserved_discount, redeemed_count, redeemed_discount,
           reversed_count, reversed_discount
      from promotion_reservations
     where restaurant_id = new.restaurant_id and promotion_id = new.promotion_id;
    if not exists (
        select 1
          from promotion_usage_counters c
         where c.restaurant_id = new.restaurant_id and c.promotion_id = new.promotion_id
           and c.reserved_redemptions = reserved_count
           and c.reserved_discount_centavos = reserved_discount
           and c.redeemed_redemptions = redeemed_count
           and c.redeemed_discount_centavos = redeemed_discount
           and c.reversed_redemptions = reversed_count
           and c.reversed_discount_centavos = reversed_discount
    ) then
        raise exception 'Promotion usage counters do not match their reservations'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;

-- Analytics attributes a sale whether or not it was later reversed, so the index that serves that query has to
-- admit both states or the planner cannot use it at all. Same columns, same purpose, one more state. The two
-- statements are adjacent, so no window exists in which the attribution query has no index.
drop index promotion_reservations_redeemed_idx;
create index promotion_reservations_attributed_idx
    on promotion_reservations (restaurant_id, promotion_id, settled_at)
    where state in ('REDEEMED', 'REVERSED');

-- 9. The webhook inbox accepts refund events. A refund event's payment id goes in the existing
-- provider_payment_id column (V8__payment_webhook_inbox.sql:51), so an inbox row names both identifiers and the
-- settlement's comparison has a stored side. Existing rows are all checkout_session.payment.paid with a session
-- id, so the new type-versus-identifier check validates trivially.
alter table payment_webhook_events
    alter column provider_session_id drop not null,
    add column provider_refund_id     varchar(120),
    add column refund_status          varchar(20),
    add column refund_amount_centavos bigint;
alter table payment_webhook_events
    add constraint payment_webhook_events_refund_id_format check (
        provider_refund_id is null or provider_refund_id ~ '^(rf|ref)_[A-Za-z0-9_]{8,100}$'),
    -- All four statuses PayMongo documents for a refund; 'pending' and 'processing' both mean "wait".
    add constraint payment_webhook_events_refund_status_valid check (
        refund_status is null or refund_status in ('pending', 'processing', 'succeeded', 'failed')),
    add constraint payment_webhook_events_refund_amount_positive check (
        refund_amount_centavos is null or refund_amount_centavos > 0),
    -- A session event always names its session; a refund event always names its refund.
    add constraint payment_webhook_events_identifiers_match_type check (
        (event_type like 'checkout\_session.%' and provider_session_id is not null)
        or (event_type like 'payment.refund%' and provider_refund_id is not null));
