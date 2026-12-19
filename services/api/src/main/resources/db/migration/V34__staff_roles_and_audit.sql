-- Staff roles, per-endpoint permissions, manager override and the general audit log (gaps #4 and #5 of the
-- restaurant-standards audit, phase 1 of four).
--
-- Additive except for two widened checks: two role check constraints are dropped and re-added over a strictly
-- larger set of role names, and two new tables are created empty. No INSERT, no UPDATE, no DELETE, no column drop
-- and no type change, so every existing restaurant, staff user, order, payment, receipt and refund is untouched and
-- the step is re-runnable against a restored backup. It is reversed by dropping the two tables and their trigger
-- function and restoring the two checks over array['ADMIN', 'KITCHEN'].
--
-- Why nothing is backfilled: an audit row states who acted, which roles they held at that moment, which override
-- authorised them and which request carried the act. None of the four is recoverable for history written before
-- this step, so a backfill would invent facts. The trail starts empty on the day this migration runs; older history
-- stays where it is, in order_staff_actions, order_refunds, tab_staff_actions, receipt_prints and
-- staff_change_events, which remain the systems of record for money.
--
-- Safety on an already-populated database:
--   * The two widened checks accept a superset of what they accepted before (ADMIN and KITCHEN stay legal, MANAGER
--     and CASHIER become legal), so every stored row satisfies the new check and the validation scan rejects
--     nothing. Both tables hold a handful of rows per restaurant, so the brief ACCESS EXCLUSIVE lock the swap takes
--     is held for microseconds.
--   * Existing accounts keep exactly the roles they have. Nobody is promoted by this step: an ADMIN stays an ADMIN
--     and a KITCHEN member stays a KITCHEN member, and the two new roles exist only once an administrator grants
--     them. That is the backfill for existing users, and it is deliberately a no-op on the data.
--   * audit_events and staff_override_grants start empty, so their constraints, indexes and trigger cost nothing to
--     create and no existing row has to satisfy them.
--   * Production runs one API replica and Flyway runs with the API stopped, so no running code ever sees a
--     half-applied state.
-- ------------------------------------------------------------------ 1. Four role names instead of two
-- The permission matrix itself is compiled into the application (design D2): staff_users.roles keeps storing role
-- names only, and no table maps a role to a permission. What changes here is which names are legal.
alter table staff_users drop constraint staff_users_roles_valid;
alter table staff_users add constraint staff_users_roles_valid check (
    cardinality(roles) > 0 and roles <@ array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN']::text[]);

-- The access-change trail records the role sets it moved between, so it has to accept the same four names.
alter table staff_change_events drop constraint staff_change_events_roles_valid;
alter table staff_change_events add constraint staff_change_events_roles_valid check (
    (previous_roles is null or previous_roles <@ array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN']::text[])
    and (new_roles is null or new_roles <@ array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN']::text[]));

-- ------------------------------------------------------- 2. A manager's single-use authority over one other act
-- The same shape staff_credential_tokens already proves: 32 random bytes stored only as their SHA-256 digest,
-- looked up only together with the restaurant id, single use, expiring, revocable, never logged and never returned
-- twice. A grant names one permission and one requester, so it cannot be shared between cashiers or spent twice,
-- and the audit row of the act it authorised points back at it, which names the manager who approved.
--
-- Created before audit_events, because an audit row may reference a grant.
create table staff_override_grants (
    id            uuid        primary key,
    restaurant_id uuid        not null,
    -- One of the overridable acts (design section 4). A permission outside this list can never be satisfied by a
    -- grant, which is what keeps the tax identity, the payment credentials and staff access out of reach of a
    -- manager-approved cashier.
    permission    varchar(40) not null,
    token_hash    bytea       not null,
    -- The manager who authorised it and the member who asked for it. They are never the same person: a member who
    -- holds the permission outright never needs a grant.
    granted_by    uuid        not null,
    requested_by  uuid        not null,
    created_at    timestamptz not null default now(),
    expires_at    timestamptz not null,
    consumed_at   timestamptz,
    revoked_at    timestamptz,
    constraint staff_override_grants_restaurant_id_id_key unique (restaurant_id, id),
    constraint staff_override_grants_restaurant_hash_key unique (restaurant_id, token_hash),
    constraint staff_override_grants_granted_by_fk foreign key (restaurant_id, granted_by)
        references staff_users (restaurant_id, id),
    constraint staff_override_grants_requested_by_fk foreign key (restaurant_id, requested_by)
        references staff_users (restaurant_id, id),
    constraint staff_override_grants_permission_valid check (permission in (
        'ORDER_CANCEL_PAID', 'ORDER_REFUND', 'TAB_SHARE_VOID', 'TAB_SHARE_REFUND', 'PAYMENT_CASH_VOID',
        'CASH_DRAWER_ADJUST')),
    constraint staff_override_grants_hash_length check (octet_length(token_hash) = 32),
    constraint staff_override_grants_expiry_after_creation check (expires_at > created_at),
    constraint staff_override_grants_settled_once check (consumed_at is null or revoked_at is null),
    constraint staff_override_grants_two_people check (granted_by <> requested_by)
);
-- The consumption path looks a grant up by restaurant and digest; this index answers "what is live for this member
-- and this permission", which is what the console asks before prompting again.
create index staff_override_grants_requester_idx
    on staff_override_grants (restaurant_id, requested_by, permission);
-- The cleanup job deletes by expiry, across tenants, in bounded batches, exactly as it does for credential tokens.
create index staff_override_grants_cleanup_idx on staff_override_grants (expires_at);

-- ------------------------------------------------------------------ 3. One append-only trail of sensitive acts
-- One table for every sensitive act, written in the same transaction as the act it records, beside the specialised
-- money trails rather than instead of them (design D6): the financial detail stays in order_staff_actions,
-- order_refunds, tab_staff_actions, receipt_prints and staff_change_events, each of which carries constraints that
-- only make sense for its own domain, and this table answers "who did what, to what, when, under whose authority"
-- across all of it, including the eight kinds of act that have no specialised trail at all.
create table audit_events (
    id              uuid         primary key,
    restaurant_id   uuid         not null references restaurants (id),
    -- When the act was committed, not when the row was read.
    occurred_at     timestamptz  not null default now(),
    -- Null only for an act this product performed on its own (a scheduled job or an operator route).
    actor_user_id   uuid,
    -- The roles the actor held at that moment. A current role list cannot answer what someone was allowed to do
    -- last March, which is the question an auditor asks.
    actor_roles     text[]       not null,
    source          varchar(16)  not null,
    event           varchar(48)  not null,
    category        varchar(16)  not null,
    -- What the act was performed on. A subject-less act names the restaurant.
    subject_type    varchar(32)  not null,
    subject_id      uuid,
    -- How the subject was named at that moment, written by the server from its own records so a later rename does
    -- not restate history. Never request text and never a diner's name.
    subject_label   varchar(120),
    -- The few facts the act turned on, with keys fixed per event by AuditDetails. Never a diner name, an ID
    -- reference, a token, a password, a credential or a provider secret; amounts are integer centavos.
    details         jsonb        not null default '{}'::jsonb,
    override_grant_id uuid,
    client_request_id uuid,
    request_id      varchar(64),
    constraint audit_events_restaurant_id_id_key unique (restaurant_id, id),
    -- One row per event name per request key. A request may therefore write its business row and the
    -- MANAGER_OVERRIDE_USED row beside it, or MENU_ITEM_UPDATED and MENU_PRICE_CHANGED, while a double-tapped
    -- refund still writes nothing twice. The three MANAGER_OVERRIDE_* rows carry a null key on purpose and name it
    -- in details instead: a refused override commits while the act rolls back, and the cashier then retries the
    -- same clientRequestId with a fresh grant, which a key binding the refusal would turn into a 500.
    constraint audit_events_client_request_key unique (restaurant_id, client_request_id, event),
    constraint audit_events_actor_fk foreign key (restaurant_id, actor_user_id)
        references staff_users (restaurant_id, id),
    constraint audit_events_override_grant_fk foreign key (restaurant_id, override_grant_id)
        references staff_override_grants (restaurant_id, id),
    constraint audit_events_source_valid check (source in ('STAFF_CONSOLE', 'SYSTEM', 'INTERNAL_API')),
    -- A member's act always names the member.
    constraint audit_events_console_has_actor check (source <> 'STAFF_CONSOLE' or actor_user_id is not null),
    constraint audit_events_actor_roles_valid check (
        cardinality(actor_roles) > 0
        and actor_roles <@ array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN']::text[]),
    constraint audit_events_category_valid check (category in (
        'MENU', 'MONEY', 'SETTINGS', 'STAFF', 'SHIFT', 'PRIVACY')),
    -- The whole catalog, including the names phases 2 to 4 emit, so no later phase has to alter this constraint.
    -- AuditEventCatalogTest reads this file and asserts the list equals the AuditEvent enum.
    constraint audit_events_event_valid check (event in (
        -- MENU
        'MENU_CATEGORY_CREATED', 'MENU_CATEGORY_UPDATED', 'MENU_CATEGORY_DELETED', 'MENU_CATEGORY_REORDERED',
        'MENU_ITEM_CREATED', 'MENU_ITEM_UPDATED', 'MENU_ITEM_DELETED', 'MENU_PRICE_CHANGED',
        'MENU_AVAILABILITY_CHANGED', 'MENU_STOCK_RESTOCKED', 'MENU_IMAGE_UPLOADED',
        -- MONEY
        'ORDER_CANCELLED', 'ORDER_REFUNDED', 'TAB_CLOSED', 'TAB_MOVED', 'TAB_SHARE_VOIDED', 'TAB_SHARE_REFUNDED',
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
        'DSR_FULFILLED', 'DSR_REFUSED', 'STAFF_DATA_EXPORTED', 'STAFF_DATA_ERASED')),
    -- A details document is a handful of facts, never a payload. The cap is what stops this column from becoming a
    -- place to copy an order, a menu or a person into.
    constraint audit_events_details_object check (jsonb_typeof(details) = 'object'),
    constraint audit_events_details_bounded check (octet_length(details::text) <= 4096),
    constraint audit_events_subject_label_printable check (
        subject_label is null or subject_label !~ '[[:cntrl:]]')
);
-- The screen's own query: one restaurant's trail, newest first, stable while new rows arrive.
create index audit_events_recent_idx on audit_events (restaurant_id, occurred_at desc, id desc);
-- The screen's primary filter.
create index audit_events_category_idx on audit_events (restaurant_id, category, occurred_at desc);
-- "What did this person do", which is the second question anyone asks of a trail.
create index audit_events_actor_idx on audit_events (restaurant_id, actor_user_id, occurred_at desc);
-- "What happened to this product / order / member", the question a dispute starts from.
create index audit_events_subject_idx
    on audit_events (restaurant_id, subject_type, subject_id, occurred_at desc);
-- Scanned by the retention purge phase 4 owns. Created now so that phase adds a job, not a migration.
create index audit_events_occurred_at_idx on audit_events (occurred_at);

-- The trail's value is that it cannot be edited, and a service exposing no update is not a guarantee: a compromised
-- or buggy application must not be able to rewrite the record of what it did. Same shape as
-- order_staff_actions_immutable.
create function refuse_audit_event_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Audit events are an append-only record'
        using errcode = 'integrity_constraint_violation';
end;
$$;
create trigger audit_events_immutable
    before update or delete on audit_events
    for each row execute function refuse_audit_event_change();
