-- Daily merchant-selected menu highlights. A date, rather than a permanent boolean, makes stale recommendations
-- disappear automatically at the next Asia/Manila calendar day.
alter table products add column chef_recommended_on date;

-- Popularity groups immutable snapshots by merchant and product before joining their orders.
create index order_items_restaurant_product_order_idx
    on order_items (restaurant_id, product_id, order_id);
