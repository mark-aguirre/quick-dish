-- Versioned merchant promotion definitions. Published revisions and their definition rows are immutable.
-- All amounts are whole PHP centavos; percentage rates are basis points.

create table promotions (
    id                        uuid primary key,
    restaurant_id             uuid         not null references restaurants (id) on delete cascade,
    name                      varchar(120) not null,
    lifecycle                 varchar(20)  not null default 'DRAFT',
    current_revision_number   integer,
    published_revision_number integer,
    version                   bigint       not null default 0,
    created_at                timestamptz  not null default now(),
    updated_at                timestamptz  not null default now(),
    constraint promotions_restaurant_id_id_key unique (restaurant_id, id),
    constraint promotions_name_valid check (
        name = btrim(name) and char_length(name) between 1 and 120 and name !~ '[[:cntrl:]]'),
    constraint promotions_lifecycle_valid check (lifecycle in ('DRAFT', 'PUBLISHED', 'PAUSED', 'ARCHIVED')),
    constraint promotions_current_revision_positive check (
        current_revision_number is null or current_revision_number > 0),
    constraint promotions_published_revision_positive check (
        published_revision_number is null or published_revision_number > 0),
    constraint promotions_version_non_negative check (version >= 0)
);
create index promotions_lifecycle_idx on promotions (restaurant_id, lifecycle, updated_at desc, id);

create table promotion_revisions (
    id                           uuid primary key,
    restaurant_id                uuid         not null,
    promotion_id                 uuid         not null,
    revision_number              integer      not null,
    name                         varchar(120) not null,
    promotion_type               varchar(30)  not null,
    activation_mode              varchar(20)  not null,
    stacking_policy              varchar(20)  not null,
    priority                     integer      not null,
    starts_at                    timestamptz  not null,
    ends_at                      timestamptz  not null,
    minimum_spend_centavos       bigint       not null default 0,
    maximum_discount_centavos    bigint,
    percentage_basis_points      integer,
    fixed_discount_centavos      bigint,
    include_add_ons              boolean      not null default false,
    maximum_redemptions          bigint,
    maximum_budget_centavos      bigint,
    permit_requirement           varchar(20)  not null default 'NOT_SURE',
    permit_agency                varchar(80),
    permit_number                varchar(120),
    permit_valid_from            date,
    permit_valid_until           date,
    published_at                 timestamptz,
    created_at                   timestamptz  not null default now(),
    updated_at                   timestamptz  not null default now(),
    constraint promotion_revisions_restaurant_id_id_key unique (restaurant_id, id),
    constraint promotion_revisions_restaurant_promotion_revision_key
        unique (restaurant_id, promotion_id, revision_number),
    constraint promotion_revisions_promotion_fk foreign key (restaurant_id, promotion_id)
        references promotions (restaurant_id, id),
    constraint promotion_revisions_number_positive check (revision_number > 0),
    constraint promotion_revisions_name_valid check (
        name = btrim(name) and char_length(name) between 1 and 120 and name !~ '[[:cntrl:]]'),
    constraint promotion_revisions_type_valid check (promotion_type in ('PERCENTAGE', 'FIXED_AMOUNT')),
    constraint promotion_revisions_activation_valid check (activation_mode in ('AUTOMATIC', 'PROMO_CODE')),
    constraint promotion_revisions_stacking_valid check (stacking_policy in ('EXCLUSIVE', 'COMPATIBLE')),
    constraint promotion_revisions_priority_valid check (priority between 0 and 1000000),
    constraint promotion_revisions_dates_valid check (starts_at < ends_at),
    constraint promotion_revisions_minimum_spend_non_negative check (minimum_spend_centavos >= 0),
    constraint promotion_revisions_maximum_discount_non_negative check (
        maximum_discount_centavos is null or maximum_discount_centavos >= 0),
    constraint promotion_revisions_percentage_valid check (
        percentage_basis_points is null or percentage_basis_points between 1 and 10000),
    constraint promotion_revisions_fixed_discount_non_negative check (
        fixed_discount_centavos is null or fixed_discount_centavos >= 0),
    constraint promotion_revisions_reward_matches_type check (
        (promotion_type = 'PERCENTAGE' and percentage_basis_points is not null and fixed_discount_centavos is null)
        or
        (promotion_type = 'FIXED_AMOUNT' and fixed_discount_centavos is not null and percentage_basis_points is null)),
    constraint promotion_revisions_redemptions_positive check (
        maximum_redemptions is null or maximum_redemptions > 0),
    constraint promotion_revisions_budget_non_negative check (
        maximum_budget_centavos is null or maximum_budget_centavos >= 0),
    constraint promotion_revisions_permit_requirement_valid check (
        permit_requirement in ('YES', 'NO', 'NOT_SURE')),
    constraint promotion_revisions_permit_dates_valid check (
        permit_valid_from is null or permit_valid_until is null or permit_valid_from <= permit_valid_until)
);
create index promotion_revisions_promotion_idx
    on promotion_revisions (restaurant_id, promotion_id, revision_number desc);

alter table promotions
    add constraint promotions_current_revision_fk
        foreign key (restaurant_id, id, current_revision_number)
        references promotion_revisions (restaurant_id, promotion_id, revision_number),
    add constraint promotions_published_revision_fk
        foreign key (restaurant_id, id, published_revision_number)
        references promotion_revisions (restaurant_id, promotion_id, revision_number);

create table promotion_targets (
    id              uuid primary key,
    restaurant_id   uuid        not null,
    promotion_id    uuid        not null,
    revision_number integer     not null,
    purpose         varchar(10) not null,
    product_id      uuid,
    category_id     uuid,
    table_id        uuid,
    created_at      timestamptz not null default now(),
    constraint promotion_targets_restaurant_id_id_key unique (restaurant_id, id),
    constraint promotion_targets_revision_fk foreign key (restaurant_id, promotion_id, revision_number)
        references promotion_revisions (restaurant_id, promotion_id, revision_number),
    constraint promotion_targets_product_fk foreign key (restaurant_id, product_id)
        references products (restaurant_id, id),
    constraint promotion_targets_category_fk foreign key (restaurant_id, category_id)
        references categories (restaurant_id, id),
    constraint promotion_targets_table_fk foreign key (restaurant_id, table_id)
        references dining_tables (restaurant_id, id),
    constraint promotion_targets_purpose_valid check (purpose in ('INCLUDE', 'EXCLUDE')),
    constraint promotion_targets_exactly_one_reference check (
        num_nonnulls(product_id, category_id, table_id) = 1)
);
create index promotion_targets_revision_idx
    on promotion_targets (restaurant_id, promotion_id, revision_number, purpose, id);
create unique index promotion_targets_product_key
    on promotion_targets (restaurant_id, promotion_id, revision_number, purpose, product_id)
    where product_id is not null;
create unique index promotion_targets_category_key
    on promotion_targets (restaurant_id, promotion_id, revision_number, purpose, category_id)
    where category_id is not null;
create unique index promotion_targets_table_key
    on promotion_targets (restaurant_id, promotion_id, revision_number, purpose, table_id)
    where table_id is not null;

create table promotion_schedules (
    id               uuid primary key,
    restaurant_id    uuid        not null,
    promotion_id     uuid        not null,
    revision_number  integer     not null,
    day_of_week      smallint    not null,
    local_start_time time        not null,
    local_end_time   time        not null,
    created_at       timestamptz not null default now(),
    constraint promotion_schedules_restaurant_id_id_key unique (restaurant_id, id),
    constraint promotion_schedules_restaurant_window_key
        unique (restaurant_id, promotion_id, revision_number, day_of_week, local_start_time, local_end_time),
    constraint promotion_schedules_revision_fk foreign key (restaurant_id, promotion_id, revision_number)
        references promotion_revisions (restaurant_id, promotion_id, revision_number),
    constraint promotion_schedules_day_valid check (day_of_week between 1 and 7),
    constraint promotion_schedules_same_day_window check (local_start_time < local_end_time)
);
create index promotion_schedules_revision_idx
    on promotion_schedules (restaurant_id, promotion_id, revision_number, day_of_week, local_start_time);

create table promotion_codes (
    id               uuid primary key,
    restaurant_id    uuid         not null,
    promotion_id     uuid         not null,
    revision_number  integer      not null,
    normalized_code  varchar(64) not null,
    active           boolean      not null default false,
    created_at       timestamptz  not null default now(),
    updated_at       timestamptz  not null default now(),
    constraint promotion_codes_restaurant_id_id_key unique (restaurant_id, id),
    constraint promotion_codes_restaurant_revision_key
        unique (restaurant_id, promotion_id, revision_number),
    constraint promotion_codes_revision_fk foreign key (restaurant_id, promotion_id, revision_number)
        references promotion_revisions (restaurant_id, promotion_id, revision_number),
    constraint promotion_codes_normalized check (
        normalized_code = upper(btrim(normalized_code))
        and char_length(normalized_code) between 1 and 64
        and normalized_code !~ '[[:cntrl:]]')
);
create unique index promotion_codes_active_restaurant_code_key
    on promotion_codes (restaurant_id, normalized_code) where active;

create function reject_published_promotion_revision_mutation() returns trigger
language plpgsql as $$
begin
    if old.published_at is not null then
        raise exception 'Published promotion revisions are immutable';
    end if;
    return case when tg_op = 'DELETE' then old else new end;
end;
$$;

create trigger promotion_revisions_immutable
    before update or delete on promotion_revisions
    for each row execute function reject_published_promotion_revision_mutation();

create function reject_published_promotion_child_mutation() returns trigger
language plpgsql as $$
begin
    if tg_op in ('UPDATE', 'DELETE') and exists (
        select 1
          from promotion_revisions r
         where r.restaurant_id = old.restaurant_id
           and r.promotion_id = old.promotion_id
           and r.revision_number = old.revision_number
           and r.published_at is not null
    ) then
        raise exception 'Published promotion revision definitions are immutable';
    end if;
    if tg_op in ('INSERT', 'UPDATE') and exists (
        select 1
          from promotion_revisions r
         where r.restaurant_id = new.restaurant_id
           and r.promotion_id = new.promotion_id
           and r.revision_number = new.revision_number
           and r.published_at is not null
    ) then
        raise exception 'Published promotion revision definitions are immutable';
    end if;
    return case when tg_op = 'DELETE' then old else new end;
end;
$$;

create trigger promotion_targets_immutable
    before insert or update or delete on promotion_targets
    for each row execute function reject_published_promotion_child_mutation();
create trigger promotion_schedules_immutable
    before insert or update or delete on promotion_schedules
    for each row execute function reject_published_promotion_child_mutation();

create function protect_published_promotion_code() returns trigger
language plpgsql as $$
begin
    if tg_op = 'UPDATE'
       and old.id = new.id
       and old.restaurant_id = new.restaurant_id
       and old.promotion_id = new.promotion_id
       and old.revision_number = new.revision_number
       and old.normalized_code = new.normalized_code
       and old.created_at = new.created_at then
        return new;
    end if;
    if tg_op in ('UPDATE', 'DELETE') and exists (
        select 1
          from promotion_revisions r
         where r.restaurant_id = old.restaurant_id
           and r.promotion_id = old.promotion_id
           and r.revision_number = old.revision_number
           and r.published_at is not null
    ) then
        raise exception 'Published promotion revision definitions are immutable';
    end if;
    if tg_op in ('INSERT', 'UPDATE') and exists (
        select 1
          from promotion_revisions r
         where r.restaurant_id = new.restaurant_id
           and r.promotion_id = new.promotion_id
           and r.revision_number = new.revision_number
           and r.published_at is not null
    ) then
        raise exception 'Published promotion revision definitions are immutable';
    end if;
    return case when tg_op = 'DELETE' then old else new end;
end;
$$;

create trigger promotion_codes_immutable
    before insert or update or delete on promotion_codes
    for each row execute function protect_published_promotion_code();
