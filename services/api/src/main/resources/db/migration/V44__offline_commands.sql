-- Controlled offline cash operation: the signed catalog a terminal prices against while the network is down, and
-- the queue of cash-only acts it replays when the network returns (recommendation #7 of the cashier feature-gap
-- audit, phase 4 of five in the cashier program).
--
-- What it adds: `catalog_snapshots`, a numbered, digested and server-signed copy of what a register was allowed to
-- sell and at what price; and `offline_commands`, the queue of acts a terminal performed against one of those
-- snapshots while it could not reach the API, each keyed by the id the client generated for it.
--
-- Two decisions this schema encodes, both deliberate:
--   * The snapshot is signed by the server and verified by the server, never by the browser. No verification key
--     ships to a terminal, so a tampered snapshot is caught at sync rather than trusted at the till. `digest` is
--     what the terminal stores to prove which catalog it priced against; `signature` is what the server checks.
--     `retired_at` is how a price change invalidates a snapshot without deleting the record that it was issued.
--   * Only cash is representable offline. `kind` is restricted by CHECK to the four acts that need no provider --
--     take cash for an order, take cash for a share, record a drawer movement, hold a cart -- so an offline
--     terminal cannot queue a card or e-wallet payment at all. That is a schema-level guarantee, not a UI rule:
--     provider-authoritative payment truth cannot be reached without the provider, so it is never promised.
--
-- The command id is the client's own idempotency key. A terminal generates it when the cashier confirms the act,
-- keeps it through every retry, and the primary key is what makes applying the same act twice impossible however
-- many times a flaky connection resends the batch. `(restaurant_id, id)` is the tenant-scoped key every read uses.
--
-- Additive: two new tables, built empty. No existing table is altered, no column is dropped, no type is changed and
-- no row is inserted, updated or deleted. Nothing is backfilled: no terminal has ever operated offline, so there is
-- no queued act and no issued snapshot to carry forward. It is reversed by dropping the two tables.
--
-- Safety on an already-populated database: both tables are created empty with their constraints in place, so no
-- validation scan runs and no existing row is read.
--
-- Money is not stored here. The amounts an offline act carries live in its `payload`, are re-read by the server
-- when the command is applied, and become whole PHP centavos on the `payments` and `cash_movements` rows the
-- apply writes. A figure in a payload is a claim by a terminal, never an amount this product has accepted.

-- --------------------------------------------------- 1. The catalog a terminal was allowed to price against

create table catalog_snapshots (
    id            uuid        primary key,
    restaurant_id uuid        not null references restaurants (id),
    -- Counted per restaurant. The terminal stores it beside the snapshot and sends it with every queued command,
    -- so the server can tell which prices an offline sale was taken at.
    version       bigint      not null,
    -- A hex digest of the snapshot document, for the terminal to prove which copy it holds.
    digest        varchar(64) not null,
    -- The server's HMAC over that digest, under a key only the server holds. The browser never verifies it.
    signature     varchar(128) not null,
    issued_at     timestamptz not null default now(),
    -- When a price, availability or promotion change made this snapshot stale. A command priced against a retired
    -- snapshot is refused rather than applied.
    retired_at    timestamptz,
    constraint catalog_snapshots_restaurant_id_id_key unique (restaurant_id, id),
    -- The key the commands below point at: one snapshot per version per restaurant.
    constraint catalog_snapshots_version_key unique (restaurant_id, version),
    constraint catalog_snapshots_version_positive check (version > 0),
    constraint catalog_snapshots_digest_format check (digest ~ '^[0-9a-f]{64}$'),
    constraint catalog_snapshots_signature_format check (signature ~ '^[0-9a-f]{64,128}$'),
    constraint catalog_snapshots_retired_after_issued check (retired_at is null or retired_at >= issued_at)
);
-- What a terminal asks for on every sign-in: this restaurant's live snapshot.
create unique index catalog_snapshots_live_key on catalog_snapshots (restaurant_id) where retired_at is null;

-- ------------------------------------------------------------ 2. The cash-only acts queued while offline

create table offline_commands (
    -- Supplied by the client, not the server: it is the idempotency key of one offline act, generated when the
    -- cashier confirmed it and kept through every retry of the batch.
    id                uuid        primary key,
    restaurant_id     uuid        not null references restaurants (id),
    register_id       uuid        not null,
    kind              varchar(24) not null,
    -- What the act asked for, as the terminal recorded it: the order or share, the tender, the reason code, the
    -- cart lines. Every figure in it is re-priced and re-checked by the server before anything is written.
    payload           jsonb       not null,
    -- Which catalog the terminal priced this act against.
    snapshot_version  bigint      not null,
    state             varchar(8)  not null,
    -- Why the act could not be applied, as a stable code the conflict screen branches on.
    conflict_code     varchar(32),
    created_at        timestamptz not null default now(),
    applied_at        timestamptz,
    constraint offline_commands_restaurant_id_id_key unique (restaurant_id, id),
    constraint offline_commands_register_fk foreign key (restaurant_id, register_id)
        references registers (restaurant_id, id) on delete restrict,
    constraint offline_commands_snapshot_fk foreign key (restaurant_id, snapshot_version)
        references catalog_snapshots (restaurant_id, version) on delete restrict,
    -- Cash only, by constraint. No provider request is representable offline, so none can be queued.
    constraint offline_commands_kind_valid check (kind in (
        'COLLECT_ORDER_CASH', 'COLLECT_SHARE_CASH', 'RECORD_DRAWER_MOVEMENT', 'HOLD_CART')),
    constraint offline_commands_state_valid check (state in ('QUEUED', 'APPLIED', 'REJECTED')),
    constraint offline_commands_conflict_valid check (conflict_code is null or conflict_code in (
        'STOCK_UNAVAILABLE', 'PROMOTION_LAPSED', 'CLAIM_NEEDS_VERIFICATION', 'RECEIPT_ALREADY_ISSUED',
        'SHIFT_CLOSED_ELSEWHERE', 'SNAPSHOT_UNKNOWN', 'SNAPSHOT_RETIRED', 'SUBJECT_ALREADY_SETTLED')),
    -- A rejection names its reason and nothing else does, so no screen has to guess why a command is in the list.
    constraint offline_commands_conflict_matches_state check ((state = 'REJECTED') = (conflict_code is not null)),
    constraint offline_commands_applied_matches_state check ((state = 'APPLIED') = (applied_at is not null)),
    constraint offline_commands_applied_after_created check (applied_at is null or applied_at >= created_at),
    constraint offline_commands_payload_is_object check (jsonb_typeof(payload) = 'object')
);
-- The unsynced count the console shell shows, and the gate that holds a shift close while a register still has
-- queued work: one register's commands by state.
create index offline_commands_register_state_idx on offline_commands (restaurant_id, register_id, state);
-- The conflict review screen: what this restaurant's sync refused, newest first.
create index offline_commands_rejected_idx on offline_commands (restaurant_id, created_at desc)
    where state = 'REJECTED';
