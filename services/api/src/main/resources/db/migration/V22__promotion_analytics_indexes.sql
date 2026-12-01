-- Indexes for the attributable promotion analytics queries. Nothing here changes a stored amount, a row or a
-- constraint: the analytics read side is built entirely from rows that already exist (promotion reservations, the
-- immutable order promotion applications and adjustments, the order line snapshots and the frozen calculation
-- snapshots), so this migration only adds what those queries ask the planner for.
--
-- The queries were written first and then checked against the indexes V17-V21 already created:
--   * the attribution base reads promotion_reservations by (restaurant_id, promotion_id) with state = 'REDEEMED'
--     and a settled_at range. promotion_reservations_promotion_idx covers the first three columns but ends in
--     created_at, so the date window of a long-running campaign can only be filtered row by row. That one
--     predicate is what the index below serves.
--   * the applications are read by (restaurant_id, order_id, id), covered by
--     order_promotion_applications_restaurant_order_id_id_key.
--   * the adjustments are grouped by application, covered by order_promotion_adjustments_component_key, which
--     starts with (restaurant_id, application_id).
--   * the order lines are read by (restaurant_id, order_id), covered by order_items_position_key.
--   * the orders and their frozen calculation snapshots are read by (restaurant_id, id), covered by
--     orders_restaurant_id_id_key and calculation_snapshots_restaurant_id_id_key.
--   * the revision roll-up reads promotion_revisions by (restaurant_id, promotion_id, revision_number), covered by
--     promotion_revisions_restaurant_promotion_revision_key.
-- No other index is added, because no other predicate of these queries is unindexed.

-- Paid attribution of one campaign over a date window: the redemption ledger rows a paid (or zero-pay released)
-- order left behind, newest first. Partial, because only REDEEMED rows are sales; a live hold and a released hold
-- are deliberately invisible to analytics.
create index promotion_reservations_redeemed_idx
    on promotion_reservations (restaurant_id, promotion_id, settled_at)
    where state = 'REDEEMED';
