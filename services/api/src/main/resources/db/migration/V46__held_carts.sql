-- Carts parked at the counter (recommendation #2 of the cashier feature-gap audit, phase 2 of five in the cashier
-- program). V41 to V45 did not create this table, so it is added here under its own version.
--
-- What it adds: `held_carts`, one row per cart a member of staff keyed and parked rather than placed, so the
-- customer who cannot decide steps aside and the queue keeps moving.
--
-- Why a cart is not an order. A held cart reserves no stock, holds no promotion, charges nobody, appears on no
-- kitchen board and carries no price: it is re-priced against the live catalog by the ordinary
-- `StaffOrderEntryService.create` path when it is recalled and placed, which is why there is no amount column
-- anywhere below. A stored total would be a figure nothing guarantees.
--
-- Why the claim is a reference. A pending statutory claim is named by id only. The claim's own evidence -- the
-- holder's name and ID reference -- stays in `statutory_claims` under the custody rules that already govern it and
-- is never copied into a cart, which is also why a cart is readable by any terminal of the restaurant.
--
-- What the three request keys are for. Holding, recalling and discarding are each one act a double-tapped button
-- may repeat, so each carries the caller's own key and each key is unique per restaurant: a repeat replays the act
-- rather than performing a second one. They are three columns rather than one because the three acts happen at
-- three different times on the same row.
--
-- Why a discard is a column rather than a delete. `HELD_CART_DISCARDED` is audited, and a discard that is replayed
-- has to answer the same `204` it answered the first time; a deleted row could only answer `404`. The row is
-- therefore kept with `discarded_at` set and is excluded from every read, which is what makes a discarded cart
-- indistinguishable from one that never existed to anybody asking for it.
--
-- Additive: one new table, built empty. No existing table is altered, no column is dropped, no type is changed and
-- no row is inserted, updated or deleted. Nothing is backfilled and nothing could be: a cart that was never parked
-- leaves no trace to carry forward. It is reversed by dropping the table.
--
-- Safety on an already-populated database: the table is created empty with its constraints in place, so no
-- validation scan runs and no existing row is read. Every foreign key is composite and tenant-scoped, so a cart
-- can only ever name a table, a claim and a staff member of its own restaurant.
--
-- This migration adds no money column, because a held cart has no amount.

create table held_carts (
    id                       uuid        primary key,
    restaurant_id            uuid        not null references restaurants (id),
    -- What the cashier finds it by, such as a customer's first name. Optional: most carts are picked back up in
    -- seconds and naming them would be work for nothing.
    label                    varchar(60),
    state                    varchar(8)  not null,
    channel                  varchar(16) not null,
    -- The table a dine-in cart is for, with the label as it stood when the cart was held, so the counter reads
    -- the same table it keyed even if the floor is renamed afterwards.
    table_id                 uuid,
    table_label              varchar(40),
    promo_code               varchar(64),
    -- By reference only. Never the claim's evidence.
    statutory_claim_id       uuid,
    -- The lines and bundles exactly as the staff order request carries them, so a recalled cart is re-priced by
    -- the shipped create path with no pricing code of its own. Every figure a payload might carry is ignored.
    payload                  jsonb       not null,
    -- Kept on the row so the list can say "4 lines" without reading every payload.
    line_count               integer     not null,
    held_by                  uuid        not null,
    held_at                  timestamptz not null default now(),
    recalled_at              timestamptz,
    discarded_at             timestamptz,
    -- The cashier's own explanation for throwing the cart away. It stays on this row rather than in the audit
    -- document, which holds declared facts and no free text, and it never reaches a diner.
    discard_note             varchar(280),
    client_request_id        uuid        not null,
    recall_client_request_id uuid,
    discard_client_request_id uuid,
    created_at               timestamptz not null default now(),
    updated_at               timestamptz not null default now(),
    constraint held_carts_restaurant_id_id_key unique (restaurant_id, id),
    -- A double-tapped Hold answers with the cart it already held.
    constraint held_carts_client_request_key unique (restaurant_id, client_request_id),
    constraint held_carts_table_fk foreign key (restaurant_id, table_id)
        references dining_tables (restaurant_id, id) on delete restrict,
    constraint held_carts_claim_fk foreign key (restaurant_id, statutory_claim_id)
        references statutory_claims (restaurant_id, id) on delete restrict,
    constraint held_carts_held_by_fk foreign key (restaurant_id, held_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint held_carts_state_valid check (state in ('HELD', 'RECALLED')),
    -- A diner's own channel cannot be parked: a cart is keyed by a member of staff at a counter.
    constraint held_carts_channel_valid check (channel in ('DINE_IN_STAFF', 'TAKEOUT')),
    -- A dine-in cart names a table and a takeout cart names none, and the label travels with the id.
    constraint held_carts_table_matches_channel check ((channel = 'DINE_IN_STAFF') = (table_id is not null)),
    constraint held_carts_table_label_pair check ((table_id is null) = (table_label is null)),
    constraint held_carts_label_printable check (
        label is null or (label = btrim(label) and char_length(label) between 1 and 60
            and label !~ '[[:cntrl:]]')),
    -- The contract's own cap on one order's lines, so a cart can never hold a sale that could not be placed.
    constraint held_carts_line_count_bounded check (line_count between 0 and 50),
    -- Recalled and discarded are each a time plus the key of the act that set it, or neither.
    constraint held_carts_recalled_consistent check ((state = 'RECALLED') = (recalled_at is not null)),
    constraint held_carts_recall_key_pair check ((recalled_at is null) = (recall_client_request_id is null)),
    constraint held_carts_discard_key_pair check ((discarded_at is null) = (discard_client_request_id is null)),
    constraint held_carts_discard_note_printable check (
        discard_note is null or (char_length(btrim(discard_note)) between 1 and 280
            and discard_note !~ '[[:cntrl:]]')),
    constraint held_carts_note_only_when_discarded check (discarded_at is not null or discard_note is null),
    constraint held_carts_updated_after_created check (updated_at >= created_at)
);
-- A recall and a discard replay by their own key, each at most once per restaurant.
create unique index held_carts_recall_request_key on held_carts (restaurant_id, recall_client_request_id)
    where recall_client_request_id is not null;
create unique index held_carts_discard_request_key on held_carts (restaurant_id, discard_client_request_id)
    where discard_client_request_id is not null;
-- The list the counter reads: this restaurant's live carts, newest first. A discarded cart is left out of the
-- index as well as out of the query, because no read of this table ever wants one.
create index held_carts_live_idx on held_carts (restaurant_id, held_at desc) where discarded_at is null;
