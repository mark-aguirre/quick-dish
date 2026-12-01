-- Fixed and choose-your-own bundles. A bundle revision carries one fixed price and the named groups a diner
-- fills: a fixed bundle gives each group exactly one allowed product, and a choose-your-own bundle gives a group
-- several. The price covers the base products of the chosen items only; selected modifiers stay payable.
--
-- A bundle is priced like every other promotion: the chosen items are stored as ordinary order lines at catalog
-- gross, and the difference between their normal base total and the bundle price is a merchant promotion
-- adjustment on those lines. The order therefore still reconciles as
--   payable = gross - merchant_discount - vat_exempt - statutory_discount.

alter table promotion_revisions
    add column bundle_price_centavos bigint;

alter table promotion_revisions
    add constraint promotion_revisions_bundle_price_non_negative check (
        bundle_price_centavos is null or bundle_price_centavos >= 0);

alter table promotion_revisions
    drop constraint promotion_revisions_type_valid,
    add constraint promotion_revisions_type_valid check (
        promotion_type in ('PERCENTAGE', 'FIXED_AMOUNT', 'BUY_X_GET_Y', 'FREE_ITEM', 'BUNDLE'));

-- Exactly one reward shape per type, and no leftover column from another shape.
alter table promotion_revisions
    drop constraint promotion_revisions_reward_matches_type,
    add constraint promotion_revisions_reward_matches_type check (
        (promotion_type = 'PERCENTAGE'
            and percentage_basis_points is not null and fixed_discount_centavos is null
            and buy_quantity is null and qualifier_scope is null and reward_quantity is null
            and reward_product_id is null and reward_discount_basis_points is null
            and bundle_price_centavos is null)
        or
        (promotion_type = 'FIXED_AMOUNT'
            and fixed_discount_centavos is not null and percentage_basis_points is null
            and buy_quantity is null and qualifier_scope is null and reward_quantity is null
            and reward_product_id is null and reward_discount_basis_points is null
            and bundle_price_centavos is null)
        or
        (promotion_type = 'BUY_X_GET_Y'
            and buy_quantity is not null and qualifier_scope is not null and reward_quantity is not null
            and reward_discount_basis_points is not null
            and percentage_basis_points is null and fixed_discount_centavos is null
            and maximum_discount_centavos is null and bundle_price_centavos is null)
        or
        (promotion_type = 'FREE_ITEM'
            and reward_product_id is not null and reward_quantity is not null
            and buy_quantity is null and qualifier_scope is null and reward_discount_basis_points is null
            and percentage_basis_points is null and fixed_discount_centavos is null
            and maximum_discount_centavos is null and bundle_price_centavos is null)
        or
        (promotion_type = 'BUNDLE'
            and bundle_price_centavos is not null
            and buy_quantity is null and qualifier_scope is null and reward_quantity is null
            and reward_product_id is null and reward_discount_basis_points is null
            and percentage_basis_points is null and fixed_discount_centavos is null
            and maximum_discount_centavos is null));

-- An order may now carry a bundle application.
alter table order_promotion_applications
    drop constraint order_promotion_applications_type_valid,
    add constraint order_promotion_applications_type_valid check (
        promotion_type in ('PERCENTAGE', 'FIXED_AMOUNT', 'BUY_X_GET_Y', 'FREE_ITEM', 'BUNDLE'));

-- One group of a bundle: what the diner is choosing and how many of it the bundle includes.
create table promotion_bundle_groups (
    id                uuid        primary key,
    restaurant_id     uuid        not null,
    promotion_id      uuid        not null,
    revision_number   integer     not null,
    position          integer     not null,
    name              varchar(80) not null,
    required_quantity integer     not null,
    created_at        timestamptz not null default now(),
    constraint promotion_bundle_groups_restaurant_id_id_key unique (restaurant_id, id),
    constraint promotion_bundle_groups_revision_position_key
        unique (restaurant_id, promotion_id, revision_number, position),
    constraint promotion_bundle_groups_revision_fk foreign key (restaurant_id, promotion_id, revision_number)
        references promotion_revisions (restaurant_id, promotion_id, revision_number),
    constraint promotion_bundle_groups_position_non_negative check (position >= 0),
    constraint promotion_bundle_groups_name_valid check (
        name = btrim(name) and char_length(name) between 1 and 80 and name !~ '[[:cntrl:]]'),
    constraint promotion_bundle_groups_quantity_valid check (required_quantity between 1 and 99)
);
create index promotion_bundle_groups_revision_idx
    on promotion_bundle_groups (restaurant_id, promotion_id, revision_number, position);

-- What one group allows: the restaurant's own products, or whole categories of them. Exactly one per row.
create table promotion_bundle_group_targets (
    id              uuid        primary key,
    restaurant_id   uuid        not null,
    promotion_id    uuid        not null,
    revision_number integer     not null,
    group_id        uuid        not null,
    product_id      uuid,
    category_id     uuid,
    created_at      timestamptz not null default now(),
    constraint promotion_bundle_group_targets_restaurant_id_id_key unique (restaurant_id, id),
    constraint promotion_bundle_group_targets_group_fk foreign key (restaurant_id, group_id)
        references promotion_bundle_groups (restaurant_id, id),
    constraint promotion_bundle_group_targets_revision_fk
        foreign key (restaurant_id, promotion_id, revision_number)
        references promotion_revisions (restaurant_id, promotion_id, revision_number),
    constraint promotion_bundle_group_targets_product_fk foreign key (restaurant_id, product_id)
        references products (restaurant_id, id),
    constraint promotion_bundle_group_targets_category_fk foreign key (restaurant_id, category_id)
        references categories (restaurant_id, id),
    constraint promotion_bundle_group_targets_exactly_one_reference check (
        num_nonnulls(product_id, category_id) = 1)
);
create index promotion_bundle_group_targets_revision_idx
    on promotion_bundle_group_targets (restaurant_id, promotion_id, revision_number, group_id, id);
create unique index promotion_bundle_group_targets_product_key
    on promotion_bundle_group_targets (restaurant_id, group_id, product_id) where product_id is not null;
create unique index promotion_bundle_group_targets_category_key
    on promotion_bundle_group_targets (restaurant_id, group_id, category_id) where category_id is not null;

-- A published revision's bundle definition is as immutable as its targets and schedules.
create trigger promotion_bundle_groups_immutable
    before insert or update or delete on promotion_bundle_groups
    for each row execute function reject_published_promotion_child_mutation();
create trigger promotion_bundle_group_targets_immutable
    before insert or update or delete on promotion_bundle_group_targets
    for each row execute function reject_published_promotion_child_mutation();

-- Bundle provenance on an order line: which bundle the diner filled, which campaign priced it, and the name that
-- campaign carried at checkout. The instance id groups the lines of one bundle, so two of the same bundle in one
-- order stay apart. A bundle line is a line the diner chose, so it is never a promotion reward line.
alter table order_items
    add column bundle_instance_id    uuid,
    add column bundle_promotion_id   uuid,
    add column bundle_promotion_name varchar(120);

alter table order_items
    add constraint order_items_bundle_promotion_fk foreign key (restaurant_id, bundle_promotion_id)
        references promotions (restaurant_id, id),
    add constraint order_items_bundle_provenance_complete check (
        (bundle_instance_id is null and bundle_promotion_id is null and bundle_promotion_name is null)
        or
        (bundle_instance_id is not null and bundle_promotion_id is not null
            and bundle_promotion_name is not null and char_length(btrim(bundle_promotion_name)) > 0
            and source = 'CUSTOMER'));

create index order_items_bundle_instance_idx
    on order_items (restaurant_id, order_id, bundle_instance_id, position)
    where bundle_instance_id is not null;
