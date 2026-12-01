-- What merchant promotions did to one order, frozen at checkout. Every row here is append-only: the merchant may
-- edit, pause or archive a campaign afterwards and a stored order never changes. All money is whole PHP centavos.
--
-- The order of the two layers is fixed. Merchant promotions reduce the catalog gross first and are stored on the
-- lines; the statutory Senior Citizen/PWD calculation then runs from those stored net line amounts. A snapshot
-- therefore reconciles exactly as
--   payable_centavos = gross_centavos - merchant_discount_centavos - vat_exempt_centavos - discount_centavos.

-- Line snapshots: where the line came from, what the merchant promotions took off it, and what it is worth after.
-- The net amount is computed by the database, so it can never disagree with the two columns it comes from.
alter table order_items
    add column source                     varchar(20) not null default 'CUSTOMER',
    add column merchant_discount_centavos bigint      not null default 0;

alter table order_items
    add column net_line_total_centavos bigint not null
        generated always as (line_total_centavos - merchant_discount_centavos) stored;

alter table order_items
    add constraint order_items_source_valid check (source in ('CUSTOMER', 'PROMOTION_REWARD')),
    add constraint order_items_merchant_discount_valid check (
        merchant_discount_centavos >= 0 and merchant_discount_centavos <= line_total_centavos);

-- One row per promotion an order actually received, with the name, type and activation as published then. The
-- revision reference is what makes the row reproducible: the revision it points at is itself immutable.
create table order_promotion_applications (
    id                uuid primary key,
    restaurant_id     uuid         not null references restaurants (id),
    order_id          uuid         not null,
    position          integer      not null,
    promotion_id      uuid         not null,
    revision_number   integer      not null,
    name              varchar(120) not null,
    promotion_type    varchar(30)  not null,
    activation_mode   varchar(20)  not null,
    promo_code        varchar(64),
    discount_centavos bigint       not null,
    created_at        timestamptz  not null default now(),
    constraint order_promotion_applications_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_promotion_applications_restaurant_order_id_id_key unique (restaurant_id, order_id, id),
    constraint order_promotion_applications_position_key unique (restaurant_id, order_id, position),
    constraint order_promotion_applications_promotion_key unique (restaurant_id, order_id, promotion_id),
    constraint order_promotion_applications_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint order_promotion_applications_revision_fk
        foreign key (restaurant_id, promotion_id, revision_number)
        references promotion_revisions (restaurant_id, promotion_id, revision_number),
    constraint order_promotion_applications_position_valid check (position >= 0),
    constraint order_promotion_applications_revision_positive check (revision_number > 0),
    constraint order_promotion_applications_name_not_blank check (char_length(btrim(name)) > 0),
    constraint order_promotion_applications_type_valid check (promotion_type in ('PERCENTAGE', 'FIXED_AMOUNT')),
    constraint order_promotion_applications_activation_valid check (
        activation_mode in ('AUTOMATIC', 'PROMO_CODE')),
    constraint order_promotion_applications_code_matches_activation check (
        (activation_mode = 'PROMO_CODE' and promo_code is not null)
        or (activation_mode = 'AUTOMATIC' and promo_code is null)),
    constraint order_promotion_applications_code_normalized check (
        promo_code is null
        or (promo_code = upper(btrim(promo_code)) and char_length(promo_code) between 1 and 64
            and promo_code !~ '[[:cntrl:]]')),
    constraint order_promotion_applications_discount_positive check (discount_centavos > 0)
);
create index order_promotion_applications_order_idx
    on order_promotion_applications (restaurant_id, order_id, position);
create index order_promotion_applications_promotion_idx
    on order_promotion_applications (restaurant_id, promotion_id, revision_number, created_at);

-- Where each application's discount landed: one row per order line component it reduced. component_id is the
-- product of the base component or the chosen option of a modifier component, kept as provenance only.
create table order_promotion_adjustments (
    id                uuid        primary key,
    restaurant_id     uuid        not null references restaurants (id),
    order_id          uuid        not null,
    application_id    uuid        not null,
    order_item_id     uuid        not null,
    component_type    varchar(10) not null,
    component_id      uuid        not null,
    discount_centavos bigint      not null,
    created_at        timestamptz not null default now(),
    constraint order_promotion_adjustments_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_promotion_adjustments_component_key
        unique (restaurant_id, application_id, order_item_id, component_type, component_id),
    constraint order_promotion_adjustments_application_fk
        foreign key (restaurant_id, order_id, application_id)
        references order_promotion_applications (restaurant_id, order_id, id),
    constraint order_promotion_adjustments_item_fk foreign key (restaurant_id, order_id, order_item_id)
        references order_items (restaurant_id, order_id, id),
    constraint order_promotion_adjustments_component_valid check (component_type in ('BASE', 'MODIFIER')),
    constraint order_promotion_adjustments_discount_positive check (discount_centavos > 0)
);
create index order_promotion_adjustments_order_idx
    on order_promotion_adjustments (restaurant_id, order_id, application_id, order_item_id);

-- The combined calculation. gross_centavos stays the trusted catalog gross; the merchant layer is stored beside it
-- and post_promotion_gross_centavos, the amount the statutory layer worked from, is computed from both. Snapshots
-- written before this migration carry no merchant discount, so their post-promotion gross equals their gross.
alter table calculation_snapshots
    add column promotion_policy_version   varchar(50),
    add column merchant_discount_centavos bigint not null default 0;

alter table calculation_snapshots
    add column post_promotion_gross_centavos bigint not null
        generated always as (gross_centavos - merchant_discount_centavos) stored;

alter table calculation_snapshots
    drop constraint calculation_snapshots_eligible_within_gross,
    drop constraint calculation_snapshots_non_eligible_reconciles,
    drop constraint calculation_snapshots_payable_reconciles,
    add constraint calculation_snapshots_merchant_discount_valid check (
        merchant_discount_centavos >= 0 and merchant_discount_centavos <= gross_centavos),
    add constraint calculation_snapshots_merchant_discount_names_its_policy check (
        merchant_discount_centavos = 0 or promotion_policy_version is not null),
    add constraint calculation_snapshots_eligible_within_post_promotion_gross check (
        eligible_gross_centavos <= post_promotion_gross_centavos),
    add constraint calculation_snapshots_non_eligible_reconciles check (
        non_eligible_centavos = post_promotion_gross_centavos - eligible_gross_centavos),
    add constraint calculation_snapshots_payable_reconciles check (
        payable_centavos = gross_centavos - merchant_discount_centavos
            - vat_exempt_centavos - discount_centavos);

create function refuse_order_promotion_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Order promotion applications and adjustments are immutable'
        using errcode = 'integrity_constraint_violation';
end;
$$;

create trigger order_promotion_applications_immutable
    before update or delete on order_promotion_applications
    for each row execute function refuse_order_promotion_change();

create trigger order_promotion_adjustments_immutable
    before update or delete on order_promotion_adjustments
    for each row execute function refuse_order_promotion_change();

-- Allocation must reconcile at both boundaries: every application's discount is fully allocated to components, and
-- every line's stored merchant discount is exactly what was allocated to it. Checked when the transaction commits,
-- because the lines, the applications and their adjustments are written in one transaction.
create function check_order_promotion_reconciliation() returns trigger
    language plpgsql as
$$
declare
    broken bigint;
begin
    select count(*)
      into broken
      from order_promotion_applications a
      left join (
           select application_id, sum(discount_centavos) as allocated
             from order_promotion_adjustments
            where restaurant_id = new.restaurant_id and order_id = new.order_id
            group by application_id) d on d.application_id = a.id
     where a.restaurant_id = new.restaurant_id and a.order_id = new.order_id
       and a.discount_centavos <> coalesce(d.allocated, 0);
    if broken > 0 then
        raise exception 'Promotion adjustments do not add up to the promotion discount'
            using errcode = 'integrity_constraint_violation';
    end if;

    select count(*)
      into broken
      from order_items i
      left join (
           select order_item_id, sum(discount_centavos) as allocated
             from order_promotion_adjustments
            where restaurant_id = new.restaurant_id and order_id = new.order_id
            group by order_item_id) d on d.order_item_id = i.id
     where i.restaurant_id = new.restaurant_id and i.order_id = new.order_id
       and i.merchant_discount_centavos <> coalesce(d.allocated, 0);
    if broken > 0 then
        raise exception 'Order line merchant discounts do not add up to their promotion adjustments'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;

create constraint trigger order_items_promotion_reconcile
    after insert on order_items
    deferrable initially deferred
    for each row when (new.merchant_discount_centavos > 0)
    execute function check_order_promotion_reconciliation();

create constraint trigger order_promotion_applications_reconcile
    after insert on order_promotion_applications
    deferrable initially deferred
    for each row execute function check_order_promotion_reconciliation();

create constraint trigger order_promotion_adjustments_reconcile
    after insert on order_promotion_adjustments
    deferrable initially deferred
    for each row execute function check_order_promotion_reconciliation();
