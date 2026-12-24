-- The seventeen acts the cashier program records, added to the audit event catalog (phase 5 of five, and the last
-- schema step of the program).
--
-- Additive only: one CHECK constraint on audit_events is dropped and re-added over a strictly larger set of names.
-- No INSERT, no UPDATE, no DELETE, no column drop, no type change and no new table, so every existing audit row is
-- untouched and the step is re-runnable against a restored backup. It is reversed by restoring the check over
-- V40's list, which is safe only once no row names one of the new acts.
--
-- Safety on an already-populated database:
--   * The widened check accepts a superset of what it accepted before, so every stored row satisfies it and the
--     validation scan rejects nothing.
--   * audit_events can be large, which is why the swap is NOT VALID first and validated second, exactly as V37,
--     V39 and V40 do it: the ACCESS EXCLUSIVE lock is then held only for the catalog change and the scan runs
--     under SHARE UPDATE EXCLUSIVE, blocking neither reads nor writes.
--   * Production runs one API replica and Flyway runs with the API stopped, so no running code sees a
--     half-applied state.

-- ------------------------------------------------------- Seventeen more names in the audit event catalog
-- The whole catalog is spelled out again, as V34 and V40 do, so the constraint stays one readable list rather
-- than a chain of additions. AuditEventCatalogTest asserts this list equals the AuditEvent enum, and
-- OpenApiContractTest asserts it equals the contract's AuditEventName, so all three change together.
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
    -- MONEY, added by the cashier program: correcting an unpaid sale, discarding a held cart, acting on a
    -- payment that needs attention, one tender of a split bill, and the two facts a device print turns on.
    'ORDER_CORRECTED', 'HELD_CART_DISCARDED', 'PAYMENT_RECOVERY_ACTED', 'PAYMENT_ALLOCATION_ADDED',
    'RECEIPT_PRINT_QUEUED', 'RECEIPT_PRINT_FAILED',
    -- SETTINGS
    'SETTINGS_UPDATED', 'TAX_IDENTITY_UPDATED', 'PAYMENT_CREDENTIALS_UPDATED', 'ORDERING_PAUSED',
    'ORDERING_RESUMED', 'TABLE_CREATED', 'TABLE_UPDATED', 'TABLE_TOKEN_REGENERATED',
    'CHAIR_TOKEN_REGENERATED', 'CHAIR_ARCHIVED', 'KITCHEN_STATION_CREATED', 'KITCHEN_STATION_UPDATED',
    'KITCHEN_STATION_DELETED', 'BIR_PERMIT_UPDATED', 'RECEIPT_SERIES_CHANGED',
    -- SETTINGS, added by the cashier program: the named drawers and the printers paired to them.
    'REGISTER_CREATED', 'REGISTER_UPDATED', 'PRINTER_CONFIGURED',
    -- STAFF
    'STAFF_INVITED', 'STAFF_INVITE_RESENT', 'STAFF_ROLES_CHANGED', 'STAFF_DEACTIVATED', 'STAFF_REACTIVATED',
    'STAFF_PASSWORD_RESET_SENT', 'MANAGER_OVERRIDE_GRANTED', 'MANAGER_OVERRIDE_USED',
    'MANAGER_OVERRIDE_DENIED',
    -- STAFF, added by the cashier program: quick terminal re-entry, which identifies nobody new and widens no
    -- permission, so its three acts sit beside the other acts performed on a member's access.
    'TERMINAL_PIN_SET', 'TERMINAL_UNLOCKED', 'TERMINAL_LOCKED_OUT',
    -- SHIFT
    'SHIFT_OPENED', 'SHIFT_CLOSED', 'X_READ_TAKEN', 'Z_READ_TAKEN', 'CASH_COUNT_RECORDED',
    'CASH_VARIANCE_APPROVED', 'CASH_DRAWER_ADJUSTED', 'BUSINESS_DAY_LOCKED',
    -- SHIFT, added by the cashier program: offline cash operation is a fact about a drawer, so it is filed with
    -- the drawer rather than with the money it later becomes.
    'OFFLINE_MODE_ENTERED', 'OFFLINE_MODE_EXITED', 'OFFLINE_COMMAND_APPLIED', 'OFFLINE_COMMAND_REJECTED',
    'CATALOG_SNAPSHOT_ISSUED',
    -- PRIVACY
    'RETENTION_POLICY_CHANGED', 'PRIVACY_NOTICE_PUBLISHED', 'CLAIM_EVIDENCE_PURGED', 'DSR_RECEIVED',
    'DSR_FULFILLED', 'DSR_REFUSED', 'STAFF_DATA_EXPORTED', 'STAFF_DATA_ERASED')) not valid;
alter table audit_events validate constraint audit_events_event_valid;
