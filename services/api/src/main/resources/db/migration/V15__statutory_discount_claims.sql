-- Encrypted statutory claims and immutable, reproducible order calculations.
create table statutory_claims (
    id                              uuid primary key,
    restaurant_id                   uuid         not null references restaurants (id),
    order_id                        uuid         not null,
    claim_type                      varchar(30)  not null,
    status                          varchar(20)  not null,
    version                         bigint       not null default 0,
    id_type                         varchar(40)  not null,
    id_reference_masked             varchar(32)  not null,
    customer_name_key_version       integer      not null,
    customer_name_nonce             bytea        not null,
    customer_name_ciphertext        bytea        not null,
    id_reference_key_version        integer      not null,
    id_reference_nonce              bytea        not null,
    id_reference_ciphertext         bytea        not null,
    submitted_at                    timestamptz  not null,
    decided_at                      timestamptz,
    decided_by                      uuid,
    rejection_reason                varchar(500),
    constraint statutory_claims_restaurant_id_id_key unique (restaurant_id, id),
    constraint statutory_claims_order_key unique (restaurant_id, order_id),
    constraint statutory_claims_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint statutory_claims_type_valid check (claim_type in ('SENIOR_CITIZEN', 'PWD')),
    constraint statutory_claims_status_valid check (status in ('PENDING', 'VERIFIED', 'REJECTED', 'CANCELLED')),
    constraint statutory_claims_version_non_negative check (version >= 0),
    constraint statutory_claims_id_type_not_blank check (char_length(btrim(id_type)) between 1 and 40),
    constraint statutory_claims_mask_not_blank check (char_length(btrim(id_reference_masked)) between 1 and 32),
    constraint statutory_claims_name_key_positive check (customer_name_key_version > 0),
    constraint statutory_claims_name_nonce_length check (octet_length(customer_name_nonce) = 12),
    constraint statutory_claims_name_ciphertext_present check (octet_length(customer_name_ciphertext) >= 17),
    constraint statutory_claims_id_key_positive check (id_reference_key_version > 0),
    constraint statutory_claims_id_nonce_length check (octet_length(id_reference_nonce) = 12),
    constraint statutory_claims_id_ciphertext_present check (octet_length(id_reference_ciphertext) >= 17),
    constraint statutory_claims_decision_consistent check (
        (status = 'PENDING' and decided_at is null and decided_by is null and rejection_reason is null)
        or (status = 'VERIFIED' and decided_at is not null and decided_by is not null and rejection_reason is null)
        or (status = 'REJECTED' and decided_at is not null and decided_by is not null
            and char_length(btrim(rejection_reason)) between 1 and 500)
        or (status = 'CANCELLED' and decided_at is not null)
    )
);

create table calculation_snapshots (
    id                          uuid primary key,
    restaurant_id               uuid         not null references restaurants (id),
    order_id                    uuid         not null,
    claim_id                    uuid,
    calculation_version         varchar(50)  not null,
    policy_version              varchar(50)  not null,
    claim_type                  varchar(30),
    claim_status                varchar(20),
    provisional                 boolean      not null,
    gross_centavos              bigint       not null,
    eligible_gross_centavos     bigint       not null,
    eligible_base_centavos      bigint       not null,
    vat_exempt_centavos         bigint       not null,
    discount_centavos           bigint       not null,
    non_eligible_centavos       bigint       not null,
    payable_centavos            bigint       not null,
    created_at                  timestamptz  not null,
    constraint calculation_snapshots_restaurant_id_id_key unique (restaurant_id, id),
    constraint calculation_snapshots_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint calculation_snapshots_claim_fk foreign key (restaurant_id, claim_id)
        references statutory_claims (restaurant_id, id),
    constraint calculation_snapshots_claim_type_valid check
        (claim_type is null or claim_type in ('SENIOR_CITIZEN', 'PWD')),
    constraint calculation_snapshots_claim_status_valid check
        (claim_status is null or claim_status in ('PENDING', 'VERIFIED', 'REJECTED', 'CANCELLED')),
    constraint calculation_snapshots_claim_consistent check
        ((claim_id is null and claim_type is null and claim_status is null and provisional = false)
         or (claim_id is not null and claim_type is not null and claim_status is not null)),
    constraint calculation_snapshots_amounts_non_negative check (
        gross_centavos >= 0 and eligible_gross_centavos >= 0 and eligible_base_centavos >= 0
        and vat_exempt_centavos >= 0 and discount_centavos >= 0
        and non_eligible_centavos >= 0 and payable_centavos >= 0),
    constraint calculation_snapshots_eligible_within_gross check
        (eligible_gross_centavos <= gross_centavos),
    constraint calculation_snapshots_non_eligible_reconciles check
        (non_eligible_centavos = gross_centavos - eligible_gross_centavos),
    constraint calculation_snapshots_payable_reconciles check
        (payable_centavos = gross_centavos - vat_exempt_centavos - discount_centavos)
);
create index calculation_snapshots_order_idx
    on calculation_snapshots (restaurant_id, order_id, created_at);

alter table orders
    add column current_calculation_snapshot_id uuid,
    add column frozen_calculation_snapshot_id uuid,
    add column calculation_frozen_at timestamptz,
    add constraint orders_current_calculation_fk
        foreign key (restaurant_id, current_calculation_snapshot_id)
        references calculation_snapshots (restaurant_id, id),
    add constraint orders_frozen_calculation_fk
        foreign key (restaurant_id, frozen_calculation_snapshot_id)
        references calculation_snapshots (restaurant_id, id),
    add constraint orders_frozen_calculation_consistent check (
        (frozen_calculation_snapshot_id is null and calculation_frozen_at is null)
        or (frozen_calculation_snapshot_id is not null and calculation_frozen_at is not null
            and frozen_calculation_snapshot_id = current_calculation_snapshot_id)
    );

create function refuse_calculation_snapshot_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Calculation snapshots are immutable'
        using errcode = 'integrity_constraint_violation';
end;
$$;

create trigger calculation_snapshots_immutable
    before update or delete on calculation_snapshots
    for each row execute function refuse_calculation_snapshot_change();

create function enforce_statutory_claim_transition() returns trigger
    language plpgsql as
$$
begin
    if old.status <> 'PENDING' and new is distinct from old then
        raise exception 'A terminal statutory claim cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.status = 'PENDING' and new.status not in ('PENDING', 'VERIFIED', 'REJECTED', 'CANCELLED') then
        raise exception 'Invalid statutory claim status transition'
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;

create trigger statutory_claim_status_transition
    before update on statutory_claims
    for each row execute function enforce_statutory_claim_transition();

create function protect_frozen_order_calculation() returns trigger
    language plpgsql as
$$
begin
    if old.frozen_calculation_snapshot_id is not null and
       (new.current_calculation_snapshot_id is distinct from old.current_calculation_snapshot_id
        or new.total_centavos is distinct from old.total_centavos
        or new.frozen_calculation_snapshot_id is distinct from old.frozen_calculation_snapshot_id) then
        raise exception 'A frozen order calculation cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;

create trigger orders_frozen_calculation_immutable
    before update on orders
    for each row execute function protect_frozen_order_calculation();
