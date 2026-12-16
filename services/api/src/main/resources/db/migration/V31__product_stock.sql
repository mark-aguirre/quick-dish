-- Per-product stock counts and the automatic sold-out state (roadmap item 7). Additive only: two nullable columns
-- on products, three checks, one partial index. No INSERT, no UPDATE, no DELETE, no column drop and no type change,
-- so every existing restaurant, category, product and order is untouched and the step is re-runnable against a
-- restored backup. It is reversed by dropping the index, the constraints and the two columns.
--
-- Why null is the default and not zero: null means "this restaurant does not count this product", which is exactly
-- how every product behaved before this step existed. A zero default would mark every dish on every existing menu
-- sold out the moment the migration ran, which is the one outcome this feature must not produce.
--
-- Safety on an already-populated database: both columns are nullable with no default, so Postgres only writes the
-- catalogue entry and never rewrites a row. The three checks are added NOT VALID and validated as separate
-- statements, so the validation pass takes SHARE UPDATE EXCLUSIVE (concurrent reads and writes continue) instead of
-- the ACCESS EXCLUSIVE lock a plain ADD CONSTRAINT holds for its scan. Every existing row holds null in both
-- columns, so each check is trivially satisfied and the validation finds nothing to reject.
alter table products add column stock_quantity      integer;
alter table products add column low_stock_threshold integer;

-- The bound is the same on both columns and is a counting limit, not a money one: 99,999 units of one dish is far
-- past anything a restaurant plates in a day, and it keeps the decrement arithmetic inside integer with room to
-- spare. 0 is a real value on stock_quantity -- it is what sold out means.
alter table products add constraint products_stock_quantity_valid
    check (stock_quantity is null or stock_quantity between 0 and 99999) not valid;
alter table products add constraint products_low_stock_threshold_valid
    check (low_stock_threshold is null or low_stock_threshold between 0 and 99999) not valid;
-- A warning level for a count nobody keeps is a half-written state: it would render a "low stock" badge against no
-- number at all. Tracking must be switched on first.
alter table products add constraint products_low_stock_needs_tracking
    check (low_stock_threshold is null or stock_quantity is not null) not valid;

alter table products validate constraint products_stock_quantity_valid;
alter table products validate constraint products_low_stock_threshold_valid;
alter table products validate constraint products_low_stock_needs_tracking;

-- The staff catalog asks "which of my live products are tracked, and which of those are low or out?" on every page
-- of the menu screen, and the published menu has to leave the sold-out ones out. Both read the tracked rows only,
-- which on a typical menu is a handful, so the index is partial: an untracked product costs nothing to keep here
-- and a checkout that decrements one row does not maintain an entry for every other dish on the menu.
create index products_restaurant_tracked_stock_idx
    on products (restaurant_id, stock_quantity)
    where stock_quantity is not null and deleted_at is null;
