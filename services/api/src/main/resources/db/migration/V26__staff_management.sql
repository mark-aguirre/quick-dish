-- Staff management, invitations and password resets (roadmap item 2).
--
-- Safe on a populated database: the one destructive statement (dropping staff_users.enabled) is preceded by a
-- backfill that carries its meaning into the new status column, and every other statement is additive. staff_users
-- holds a handful of rows per restaurant, so every lock below is held for microseconds. Flyway runs this inside one
-- transaction, so a failure anywhere leaves nothing half-written.
--
-- Deployment order matters once: the production stack runs a single API replica, so the container is replaced, this
-- migration runs, and only then does the new code start. No running instance ever selects the dropped column.

-- 1. Three states instead of one boolean (design D2). INVITED is new; the two old values map exactly.
alter table staff_users add column status varchar(16);
update staff_users set status = case when enabled then 'ACTIVE' else 'DEACTIVATED' end;
alter table staff_users alter column status set not null;
alter table staff_users add constraint staff_users_status_valid
    check (status in ('INVITED', 'ACTIVE', 'DEACTIVATED'));
-- An invited person has no password yet (design D3); an active one always has one.
alter table staff_users alter column password_hash drop not null;
alter table staff_users add constraint staff_users_active_has_password
    check (status <> 'ACTIVE' or password_hash is not null);
alter table staff_users drop column enabled;

-- 2. One table for invitation and password-reset links (design D4). Only the SHA-256 digest is stored, exactly as
--    for refresh tokens, and a hash is only ever looked up together with the restaurant id, so a link cannot be
--    matched, consumed or revoked across tenants.
create table staff_credential_tokens (
    id            uuid primary key,
    restaurant_id uuid        not null,
    user_id       uuid        not null,
    purpose       varchar(16) not null,
    token_hash    bytea       not null,
    -- The administrator who issued it, or null for a self-service reset request.
    created_by    uuid,
    created_at    timestamptz not null default now(),
    expires_at    timestamptz not null,
    consumed_at   timestamptz,
    revoked_at    timestamptz,
    constraint staff_credential_tokens_restaurant_id_id_key unique (restaurant_id, id),
    constraint staff_credential_tokens_restaurant_hash_key unique (restaurant_id, token_hash),
    constraint staff_credential_tokens_user_fk foreign key (restaurant_id, user_id)
        references staff_users (restaurant_id, id) on delete cascade,
    constraint staff_credential_tokens_purpose_valid check (purpose in ('INVITE', 'PASSWORD_RESET')),
    constraint staff_credential_tokens_hash_length check (octet_length(token_hash) = 32),
    constraint staff_credential_tokens_expiry_after_creation check (expires_at > created_at),
    constraint staff_credential_tokens_settled_once check (consumed_at is null or revoked_at is null)
);
create index staff_credential_tokens_user_idx
    on staff_credential_tokens (restaurant_id, user_id, purpose);
-- The cleanup job deletes by expiry, across tenants, in bounded batches.
create index staff_credential_tokens_cleanup_idx on staff_credential_tokens (expires_at);
-- At most one live link per member and purpose (design D7). The issuer revokes the previous one in the same
-- transaction, so this index states the rule rather than hoping for it.
create unique index staff_credential_tokens_live_key
    on staff_credential_tokens (restaurant_id, user_id, purpose)
    where consumed_at is null and revoked_at is null;

-- 3. The append-only record of who changed whose access (design D23). No general audit log is implied: this table
--    answers questions about staff access only, and nothing updates or deletes a row.
create table staff_change_events (
    id              uuid        primary key,
    restaurant_id   uuid        not null,
    -- Null when the subject acted for themselves (accepting an invite, completing a reset, asking for one).
    actor_user_id   uuid,
    subject_user_id uuid        not null,
    action          varchar(32) not null,
    previous_roles  text[],
    new_roles       text[],
    created_at      timestamptz not null default now(),
    constraint staff_change_events_restaurant_id_id_key unique (restaurant_id, id),
    constraint staff_change_events_subject_fk foreign key (restaurant_id, subject_user_id)
        references staff_users (restaurant_id, id) on delete cascade,
    constraint staff_change_events_actor_fk foreign key (restaurant_id, actor_user_id)
        references staff_users (restaurant_id, id) on delete cascade,
    constraint staff_change_events_action_valid check (action in (
        'INVITED', 'INVITE_RESENT', 'INVITE_ACCEPTED', 'ROLES_CHANGED', 'DEACTIVATED', 'REACTIVATED',
        'PASSWORD_RESET_REQUESTED', 'PASSWORD_RESET_SENT', 'PASSWORD_RESET_COMPLETED')),
    constraint staff_change_events_roles_valid check (
        (previous_roles is null or previous_roles <@ array['ADMIN', 'KITCHEN']::text[])
        and (new_roles is null or new_roles <@ array['ADMIN', 'KITCHEN']::text[]))
);
create index staff_change_events_recent_idx
    on staff_change_events (restaurant_id, created_at desc, id desc);
create index staff_change_events_subject_idx
    on staff_change_events (restaurant_id, subject_user_id, created_at desc);
