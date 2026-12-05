-- The recorded choice between the merchant promotion layer and the statutory Senior Citizen/PWD benefit of one
-- claimed order. The two are alternatives on the same eligible amount, never a stack: one row per calculation
-- snapshot of a claimed order records both candidate payables, which option was selected and why. Insert-only,
-- like the snapshot it explains. All money is whole PHP centavos.
create table order_discount_selections (
    id                                 uuid primary key,
    restaurant_id                      uuid        not null references restaurants (id),
    order_id                           uuid        not null,
    snapshot_id                        uuid        not null,
    claim_id                           uuid        not null,
    selection_version                  varchar(50) not null,
    selected_option                    varchar(20) not null,
    selection_reason                   varchar(40) not null,
    customer_preference                varchar(20),
    merchant_payable_centavos          bigint      not null,
    statutory_payable_centavos         bigint      not null,
    merchant_discount_forgone_centavos bigint      not null,
    statutory_benefit_forgone_centavos bigint      not null,
    kept_merchant_discount_centavos    bigint      not null,
    excluded_reward_line_count         integer     not null,
    provisional                        boolean     not null,
    created_at                         timestamptz not null,
    constraint order_discount_selections_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_discount_selections_snapshot_key unique (restaurant_id, snapshot_id),
    constraint order_discount_selections_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint order_discount_selections_snapshot_fk foreign key (restaurant_id, snapshot_id)
        references calculation_snapshots (restaurant_id, id),
    constraint order_discount_selections_claim_fk foreign key (restaurant_id, claim_id)
        references statutory_claims (restaurant_id, id),
    constraint order_discount_selections_option_valid check (selected_option in ('MERCHANT', 'STATUTORY')),
    constraint order_discount_selections_reason_valid check (selection_reason in (
        'MERCHANT_LOWER_PAYABLE', 'STATUTORY_LOWER_PAYABLE', 'EQUAL_PAYABLE_STATUTORY_PREFERRED',
        'NO_STATUTORY_BENEFIT', 'CLAIM_REJECTED',
        'CUSTOMER_SELECTED_STATUTORY', 'CUSTOMER_SELECTED_MERCHANT')),
    constraint order_discount_selections_preference_valid check (
        customer_preference is null or customer_preference in ('BEST', 'STATUTORY', 'MERCHANT')),
    constraint order_discount_selections_amounts_non_negative check (
        merchant_payable_centavos >= 0 and statutory_payable_centavos >= 0
        and merchant_discount_forgone_centavos >= 0 and statutory_benefit_forgone_centavos >= 0
        and kept_merchant_discount_centavos >= 0 and excluded_reward_line_count >= 0),
    -- The reason must agree with the option it explains.
    constraint order_discount_selections_reason_matches_option check (
        (selection_reason in ('MERCHANT_LOWER_PAYABLE', 'NO_STATUTORY_BENEFIT', 'CLAIM_REJECTED',
                              'CUSTOMER_SELECTED_MERCHANT')
         and selected_option = 'MERCHANT')
        or (selection_reason in ('STATUTORY_LOWER_PAYABLE', 'EQUAL_PAYABLE_STATUTORY_PREFERRED',
                                 'CUSTOMER_SELECTED_STATUTORY')
            and selected_option = 'STATUTORY')),
    -- The approved comparison rules, as arithmetic the database can check.
    constraint order_discount_selections_lower_payable_reasons check (
        (selection_reason <> 'MERCHANT_LOWER_PAYABLE'
            or merchant_payable_centavos < statutory_payable_centavos)
        and (selection_reason <> 'STATUTORY_LOWER_PAYABLE'
            or statutory_payable_centavos < merchant_payable_centavos)
        and (selection_reason <> 'EQUAL_PAYABLE_STATUTORY_PREFERRED'
            or merchant_payable_centavos = statutory_payable_centavos)
        and (selection_reason <> 'CUSTOMER_SELECTED_MERCHANT'
            or merchant_payable_centavos <= statutory_payable_centavos))
);
create index order_discount_selections_order_idx
    on order_discount_selections (restaurant_id, order_id, created_at);

-- A selection is a permanent record of what the diner was charged and why.
create function refuse_discount_selection_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Discount selections are immutable'
        using errcode = 'integrity_constraint_violation';
end;
$$;

create trigger order_discount_selections_immutable
    before update or delete on order_discount_selections
    for each row execute function refuse_discount_selection_change();

-- A selection and the snapshot it explains are written in one transaction, so the agreement between them is
-- checked when that transaction commits: the payable of the option that was selected is the amount the snapshot
-- persisted, both rows name the same claim and order, the claim belongs to that order too, and a provisional
-- selection can only sit against a provisional snapshot.
create function enforce_discount_selection_agreement() returns trigger
    language plpgsql as
$$
declare
    agrees boolean;
begin
    select case when new.selected_option = 'MERCHANT'
                then new.merchant_payable_centavos
                else new.statutory_payable_centavos end = s.payable_centavos
           and s.claim_id = new.claim_id
           and s.order_id = new.order_id
           and c.order_id = new.order_id
           and s.provisional = new.provisional
      into agrees
      from calculation_snapshots s
      join statutory_claims c
        on c.restaurant_id = new.restaurant_id and c.id = new.claim_id
     where s.restaurant_id = new.restaurant_id and s.id = new.snapshot_id;
    if agrees is distinct from true then
        raise exception 'A discount selection must agree with its calculation snapshot and its claim'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;

create constraint trigger order_discount_selections_agrees_with_snapshot
    after insert on order_discount_selections
    deferrable initially deferred
    for each row execute function enforce_discount_selection_agreement();

-- A superseded campaign's capacity goes back to it: the statutory benefit was selected instead, so the campaign's
-- discount was never granted. The state rule of V19 is unchanged.
alter table promotion_reservations
    drop constraint promotion_reservations_reason_valid,
    add constraint promotion_reservations_reason_valid check (
        release_reason is null or release_reason in ('EXPIRED', 'SUPERSEDED'));
