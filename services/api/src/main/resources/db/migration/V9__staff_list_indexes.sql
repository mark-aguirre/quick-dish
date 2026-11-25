-- Indexes for the staff order and payment lists. Both lists are always scoped to one restaurant and sorted newest first
-- (created_at desc, id desc), with an optional status filter. The existing (restaurant_id, status, created_at) indexes
-- serve the filtered lists; these serve the unfiltered ones, so a page is read in index order instead of being sorted.
-- Additive only: no existing object is changed or dropped.
create index orders_restaurant_created_idx on orders (restaurant_id, created_at desc, id desc);
create index payments_restaurant_created_idx on payments (restaurant_id, created_at desc, id desc);
