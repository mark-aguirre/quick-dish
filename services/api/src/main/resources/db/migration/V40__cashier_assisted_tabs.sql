-- Cashier-assisted table tabs: a member of staff may open or join a table's tab, add a round to it and prepare
-- its split, which are three acts the tab trail and the audit trail had no names for.
--
-- Additive only: two CHECK constraints on tab_staff_actions and one on audit_events are dropped and re-added over
-- strictly larger sets of names. No INSERT, no UPDATE, no DELETE, no column drop, no type change and no new
-- table, so every existing tab, round, share, payment, receipt and audit row is untouched and the step is
-- re-runnable against a restored backup. It is reversed by restoring the three checks over their earlier lists,
-- which is safe only once no row names one of the new acts.
--
-- Safety on an already-populated database:
--   * Each widened check accepts a superset of what it accepted before, so every stored row satisfies the new
--     check and the validation scan rejects nothing.
--   * tab_staff_actions holds a handful of rows per tab, so the brief ACCESS EXCLUSIVE lock each swap takes is
--     held for microseconds. audit_events can be large, which is why its swap is NOT VALID first and validated
--     second, exactly as V37 and V39 do it: the ACCESS EXCLUSIVE lock is then held only for the catalog change
--     and the scan runs under SHARE UPDATE EXCLUSIVE.
--   * Production runs one API replica and Flyway runs with the API stopped, so no running code sees a
--     half-applied state.

-- ------------------------------------------------------------------ 1. Three more acts on a tab's own trail
alter table tab_staff_actions drop constraint tab_staff_actions_action_valid;
alter table tab_staff_actions add constraint tab_staff_actions_action_valid check (
    action in ('OPEN_TAB', 'ADD_ROUND', 'CREATE_SPLIT', 'CLOSE_TAB', 'MOVE_TAB', 'VOID_SHARE', 'REFUND_SHARE'));

-- The share-naming set is unchanged: opening a tab, adding a round and preparing a split are all acts about the
-- whole bill, so none of them names a share. Re-declared because the check is written as an equality against
-- that set and reading it beside the widened action list is what makes the pairing reviewable.
alter table tab_staff_actions drop constraint tab_staff_actions_share_consistent;
alter table tab_staff_actions add constraint tab_staff_actions_share_consistent check (
    (action in ('VOID_SHARE', 'REFUND_SHARE')) = (share_id is not null));

-- ------------------------------------------------------- 2. Three more names in the audit event catalog
-- The whole catalog is spelled out again, as V34 does, so the constraint stays one readable list rather than a
-- chain of additions. AuditEventCatalogTest asserts this list equals the AuditEvent enum.
alter table audit_events drop constraint audit_events_event_valid;
alter table audit_events add constraint audit_events_event_valid check (event in (
    -- MENU
    'MENU_CATEGORY_CREATED', 'MENU_CATEGORY_UPDATED', 'MENU_CATEGORY_DELETED', 'MENU_CATEGORY_REORDERED',
    'MENU_ITEM_CREATED', 'MENU_ITEM_UPDATED', 'MENU_ITEM_DELETED', 'MENU_PRICE_CHANGED',
    'MENU_AVAILABILITY_CHANGED', 'MENU_STOCK_RESTOCKED', 'MENU_IMAGE_UPLOADED',
    -- MONEY
    'ORDER_CANCELLED', 'ORDER_REFUNDED', 'TAB_CLOSED', 'TAB_MOVED', 'TAB_OPENED_BY_STAFF',
    'TAB_ROUND_ADDED_BY_STAFF', 'TAB_SPLIT_PREPARED_BY_STAFF', 'TAB_SHARE_VOIDED', 'TAB_SHARE_REFUNDED',
    'RECEIPT_REPRINTED', 'DISCOUNT_CLAIM_VERIFIED', 'DISCOUNT_CLAIM_REJECTED', 'CLAIM_EVIDENCE_VIEWED',
    'PROMOTION_CREATED', 'PROMOTION_UPDATED', 'PROMOTION_PUBLISHED', 'PROMOTION_PAUSED', 'PROMOTION_RESUMED',
    'PROMOTION_ARCHIVED', 'REPORT_EXPORTED', 'ORDER_CREATED_BY_STAFF', 'CASH_PAYMENT_COLLECTED',
    'CASH_PAYMENT_VOIDED', 'COUNTER_PAYMENT_RECORDED',
    -- SETTINGS
    'SETTINGS_UPDATED', 'TAX_IDENTITY_UPDATED', 'PAYMENT_CREDENTIALS_UPDATED', 'ORDERING_PAUSED',
    'ORDERING_RESUMED', 'TABLE_CREATED', 'TABLE_UPDATED', 'TABLE_TOKEN_REGENERATED',
    'CHAIR_TOKEN_REGENERATED', 'CHAIR_ARCHIVED', 'KITCHEN_STATION_CREATED', 'KITCHEN_STATION_UPDATED',
    'KITCHEN_STATION_DELETED', 'BIR_PERMIT_UPDATED', 'RECEIPT_SERIES_CHANGED',
    -- STAFF
    'STAFF_INVITED', 'STAFF_INVITE_RESENT', 'STAFF_ROLES_CHANGED', 'STAFF_DEACTIVATED', 'STAFF_REACTIVATED',
    'STAFF_PASSWORD_RESET_SENT', 'MANAGER_OVERRIDE_GRANTED', 'MANAGER_OVERRIDE_USED',
    'MANAGER_OVERRIDE_DENIED',
    -- SHIFT
    'SHIFT_OPENED', 'SHIFT_CLOSED', 'X_READ_TAKEN', 'Z_READ_TAKEN', 'CASH_COUNT_RECORDED',
    'CASH_VARIANCE_APPROVED', 'CASH_DRAWER_ADJUSTED', 'BUSINESS_DAY_LOCKED',
    -- PRIVACY
    'RETENTION_POLICY_CHANGED', 'PRIVACY_NOTICE_PUBLISHED', 'CLAIM_EVIDENCE_PURGED', 'DSR_RECEIVED',
    'DSR_FULFILLED', 'DSR_REFUSED', 'STAFF_DATA_EXPORTED', 'STAFF_DATA_ERASED')) not valid;
alter table audit_events validate constraint audit_events_event_valid;
