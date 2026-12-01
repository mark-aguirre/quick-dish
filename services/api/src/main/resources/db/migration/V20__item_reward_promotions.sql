-- Buy X Get Y and free-item rewards. A revision now carries, besides the two amount rewards, how many units a
-- diner must buy, which unit the reward is, how many of it, and how much of its price the campaign gives away.
-- All money stays whole PHP centavos and the reward rate stays basis points.
--
-- A reward line is a real order line: it is stored at catalog gross with a promotion adjustment of its own, so the
-- kitchen prepares it like any other line and the order still reconciles as
--   payable = gross - merchant_discount - vat_exempt - statutory_discount.

alter table promotion_revisions
    add column buy_quantity                  integer,
    add column qualifier_scope               varchar(20),
    add column reward_quantity               integer,
    add column reward_product_id             uuid,
    add column reward_discount_basis_points  integer;

-- The reward product is the restaurant's own, by the same tenant-prefixed key every other target uses.
alter table promotion_revisions
    add constraint promotion_revisions_reward_product_fk foreign key (restaurant_id, reward_product_id)
        references products (restaurant_id, id),
    add constraint promotion_revisions_buy_quantity_valid check (
        buy_quantity is null or buy_quantity between 1 and 99),
    add constraint promotion_revisions_reward_quantity_valid check (
        reward_quantity is null or reward_quantity between 1 and 99),
    add constraint promotion_revisions_qualifier_scope_valid check (
        qualifier_scope is null or qualifier_scope in ('SCOPE_TARGETS', 'REWARD_PRODUCT')),
    add constraint promotion_revisions_reward_basis_points_valid check (
        reward_discount_basis_points is null or reward_discount_basis_points between 1 and 10000);

alter table promotion_revisions
    drop constraint promotion_revisions_type_valid,
    add constraint promotion_revisions_type_valid check (
        promotion_type in ('PERCENTAGE', 'FIXED_AMOUNT', 'BUY_X_GET_Y', 'FREE_ITEM'));

-- Exactly one reward shape per type, and no leftover column from another shape.
alter table promotion_revisions
    drop constraint promotion_revisions_reward_matches_type,
    add constraint promotion_revisions_reward_matches_type check (
        (promotion_type = 'PERCENTAGE'
            and percentage_basis_points is not null and fixed_discount_centavos is null
            and buy_quantity is null and qualifier_scope is null and reward_quantity is null
            and reward_product_id is null and reward_discount_basis_points is null)
        or
        (promotion_type = 'FIXED_AMOUNT'
            and fixed_discount_centavos is not null and percentage_basis_points is null
            and buy_quantity is null and qualifier_scope is null and reward_quantity is null
            and reward_product_id is null and reward_discount_basis_points is null)
        or
        (promotion_type = 'BUY_X_GET_Y'
            and buy_quantity is not null and qualifier_scope is not null and reward_quantity is not null
            and reward_discount_basis_points is not null
            and percentage_basis_points is null and fixed_discount_centavos is null
            and maximum_discount_centavos is null)
        or
        (promotion_type = 'FREE_ITEM'
            and reward_product_id is not null and reward_quantity is not null
            and buy_quantity is null and qualifier_scope is null and reward_discount_basis_points is null
            and percentage_basis_points is null and fixed_discount_centavos is null
            and maximum_discount_centavos is null));

-- An order may now carry an application of either new type.
alter table order_promotion_applications
    drop constraint order_promotion_applications_type_valid,
    add constraint order_promotion_applications_type_valid check (
        promotion_type in ('PERCENTAGE', 'FIXED_AMOUNT', 'BUY_X_GET_Y', 'FREE_ITEM'));

-- Reward-line provenance: which campaign added the line, and the name it carried when it did. The name is a
-- snapshot like every other line value, so a renamed or archived campaign never changes a placed order.
alter table order_items
    add column reward_promotion_id   uuid,
    add column reward_promotion_name varchar(120);

alter table order_items
    add constraint order_items_reward_promotion_fk foreign key (restaurant_id, reward_promotion_id)
        references promotions (restaurant_id, id),
    add constraint order_items_reward_provenance_matches_source check (
        (source = 'PROMOTION_REWARD'
            and reward_promotion_id is not null
            and reward_promotion_name is not null
            and char_length(btrim(reward_promotion_name)) > 0)
        or
        (source = 'CUSTOMER' and reward_promotion_id is null and reward_promotion_name is null));
