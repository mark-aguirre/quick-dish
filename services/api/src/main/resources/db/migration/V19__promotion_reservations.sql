-- Redemption-count and budget capacity of merchant promotions: what one checkout holds, what a paid order
-- consumed, and the per-promotion counters both are read through. All money is whole PHP centavos.
--
-- A promoted checkout reserves its capacity in the same transaction as the order and its promotion applications, so
-- two diners competing for the last redemption or the last budget centavo cannot both win. A hold lasts 30 minutes.
-- It becomes REDEEMED when the order is actually paid (or released with nothing to pay), and RELEASED only once the
-- payment provider has confirmed that its unpaid session can never be paid; an ambiguous or still-payable session
-- keeps the hold. The counters exist so a menu, a quote and a checkout can read remaining capacity in one row, and
-- a deferred constraint trigger proves they always equal the reservations behind them.

create table promotion_usage_counters (
    restaurant_id              uuid        not null,
    promotion_id               uuid        not null,
    reserved_redemptions       bigint      not null default 0,
    reserved_discount_centavos bigint      not null default 0,
    redeemed_redemptions       bigint      not null default 0,
    redeemed_discount_centavos bigint      not null default 0,
    updated_at                 timestamptz not null default now(),
    constraint promotion_usage_counters_pkey primary key (restaurant_id, promotion_id),
    constraint promotion_usage_counters_promotion_fk foreign key (restaurant_id, promotion_id)
        references promotions (restaurant_id, id) on delete cascade,
    constraint promotion_usage_counters_non_negative check (
        reserved_redemptions >= 0 and reserved_discount_centavos >= 0
        and redeemed_redemptions >= 0 and redeemed_discount_centavos >= 0)
);

-- One row per promotion one order holds capacity for. holds_capacity is false for a campaign the merchant left
-- unlimited: the row is then only the redemption ledger of a paid order and counts against no limit.
create table promotion_reservations (
    id                uuid primary key,
    restaurant_id     uuid        not null references restaurants (id),
    promotion_id      uuid        not null,
    revision_number   integer     not null,
    order_id          uuid        not null,
    application_id    uuid        not null,
    state             varchar(10) not null,
    holds_capacity    boolean     not null,
    redemptions       bigint      not null,
    discount_centavos bigint      not null,
    reserved_at       timestamptz not null,
    expires_at        timestamptz not null,
    lease_expires_at  timestamptz,
    settled_at        timestamptz,
    release_reason    varchar(20),
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    constraint promotion_reservations_restaurant_id_id_key unique (restaurant_id, id),
    constraint promotion_reservations_order_promotion_key unique (restaurant_id, order_id, promotion_id),
    constraint promotion_reservations_counter_fk foreign key (restaurant_id, promotion_id)
        references promotion_usage_counters (restaurant_id, promotion_id),
    constraint promotion_reservations_revision_fk foreign key (restaurant_id, promotion_id, revision_number)
        references promotion_revisions (restaurant_id, promotion_id, revision_number),
    constraint promotion_reservations_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint promotion_reservations_application_fk foreign key (restaurant_id, order_id, application_id)
        references order_promotion_applications (restaurant_id, order_id, id),
    constraint promotion_reservations_state_valid check (state in ('RESERVED', 'REDEEMED', 'RELEASED')),
    constraint promotion_reservations_redemptions_positive check (redemptions > 0),
    constraint promotion_reservations_discount_positive check (discount_centavos > 0),
    constraint promotion_reservations_hold_valid check (expires_at > reserved_at),
    constraint promotion_reservations_settled_with_state check (
        (state = 'RESERVED') = (settled_at is null)),
    constraint promotion_reservations_reason_with_state check (
        (state = 'RELEASED') = (release_reason is not null)),
    constraint promotion_reservations_reason_valid check (release_reason is null or release_reason = 'EXPIRED'),
    constraint promotion_reservations_lease_only_while_reserved check (
        state = 'RESERVED' or lease_expires_at is null)
);
create index promotion_reservations_promotion_idx
    on promotion_reservations (restaurant_id, promotion_id, state, created_at);
create index promotion_reservations_order_idx
    on promotion_reservations (restaurant_id, order_id, promotion_id);
-- The expiry pass reads across restaurants because it serves all of them; every row it then writes is addressed by
-- its own restaurant id and id.
create index promotion_reservations_due_idx
    on promotion_reservations (expires_at, id)
    where state = 'RESERVED' and holds_capacity;

-- What a reservation holds never changes, and a row is never deleted: it is the capacity record of a placed order.
-- Only the state moves, and only forwards. The one move out of RELEASED exists for the race the payment provider
-- can create: a session we were told could no longer be paid, paid after all. Capacity is then recorded as used
-- rather than silently lost.
create function guard_promotion_reservation_state() returns trigger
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
       and not (old.state = 'RESERVED' or (old.state = 'RELEASED' and new.state = 'REDEEMED')) then
        raise exception 'A promotion reservation cannot move from % to %', old.state, new.state
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;

create trigger promotion_reservations_state_guard
    before update or delete on promotion_reservations
    for each row execute function guard_promotion_reservation_state();

-- The counters are read instead of the rows, so they must say exactly what the rows say: reserved capacity is every
-- live hold of a limited campaign, redeemed capacity is every paid redemption. Checked when the transaction
-- commits, because a reservation and its counter are written in one transaction.
create function check_promotion_usage_reconciliation() returns trigger
    language plpgsql as
$$
declare
    reserved_count    bigint;
    reserved_discount bigint;
    redeemed_count    bigint;
    redeemed_discount bigint;
begin
    select coalesce(sum(redemptions) filter (where state = 'RESERVED' and holds_capacity), 0),
           coalesce(sum(discount_centavos) filter (where state = 'RESERVED' and holds_capacity), 0),
           coalesce(sum(redemptions) filter (where state = 'REDEEMED'), 0),
           coalesce(sum(discount_centavos) filter (where state = 'REDEEMED'), 0)
      into reserved_count, reserved_discount, redeemed_count, redeemed_discount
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
    ) then
        raise exception 'Promotion usage counters do not match their reservations'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;

create constraint trigger promotion_reservations_reconcile
    after insert or update on promotion_reservations
    deferrable initially deferred
    for each row execute function check_promotion_usage_reconciliation();

create constraint trigger promotion_usage_counters_reconcile
    after update on promotion_usage_counters
    deferrable initially deferred
    for each row execute function check_promotion_usage_reconciliation();
