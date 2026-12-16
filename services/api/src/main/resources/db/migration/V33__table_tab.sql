-- The running table tab, order rounds and the split bill (roadmap item 9, gap #4), the half that follows the
-- service charge of V32. Additive only: new tables, new nullable columns, NOT NULL columns with constant defaults,
-- checks added NOT VALID then validated separately, and a few NOT NULL drops, which are catalogue-only in Postgres
-- and rewrite nothing. No INSERT, no UPDATE, no DELETE, no column drop and no type change, so every existing
-- restaurant, order, payment, snapshot, claim, selection, receipt and refund is untouched and the step is
-- re-runnable against a restored backup. It is reversed by dropping the new tables, triggers and columns and
-- restoring the four per-order unique keys.
--
-- Why PAY_PER_ORDER is the default: it is exactly how every restaurant behaved before this step existed. A
-- populated database therefore reads and behaves as it did yesterday — the tab routes do not exist for a
-- PAY_PER_ORDER restaurant, no order gains a tab, and no payment gains a share.
--
-- Safety on an already-populated database, stated so nobody is surprised:
--   * Every new column is nullable or NOT NULL with a constant DEFAULT, both catalogue-only changes, so no row is
--     rewritten.
--   * Every check is added NOT VALID and validated as a separate statement, so the validation pass takes SHARE
--     UPDATE EXCLUSIVE (concurrent reads and writes continue) instead of the ACCESS EXCLUSIVE lock a plain ADD
--     CONSTRAINT holds for its scan. Every existing row satisfies each new check trivially, because every one of
--     them has a non-null order_id and a null share.
--   * The partial unique index that replaces payments_restaurant_order_key accepts exactly the rows the constraint
--     did. It is built in this migration's own transaction, which takes a brief SHARE lock on payments: acceptable
--     for the single-replica deployment V1 runs, at deploy time.
--   * receipts_amounts_reconcile, order_refunds_components_reconcile, orders_frozen_calculation_consistent and the
--     three immutability triggers are left exactly as they are. A tab round never freezes a calculation (it has no
--     payment) and a share's snapshot never points at an order, so none of them is involved.

-- ---------------------------------------------------------------- 1. Which payment model a restaurant runs

-- One restaurant-wide mode, because checkout already share-locks the restaurants row to read the pause switch and
-- the service-charge rate: the mode costs no extra query on the order path, and a mode change mid-checkout
-- serialises against the order it would affect. PAY_PER_ORDER is the default, which is what makes a populated
-- database behave identically to yesterday.
alter table restaurants add column ordering_mode varchar(16) not null default 'PAY_PER_ORDER';
alter table restaurants add constraint restaurants_ordering_mode_valid
    check (ordering_mode in ('PAY_PER_ORDER', 'TABLE_TAB')) not valid;
alter table restaurants validate constraint restaurants_ordering_mode_valid;

-- ------------------------------------------------------------------------------ 2. Tabs and their numbering

-- Tabs are numbered separately from orders: a table's bill is not an order, and sharing the order counter would
-- make "Tab 7" and "Order 7" two different things on one evening. The upsert takes this row's lock inside the
-- opening transaction, so concurrent openings of one restaurant are numbered one at a time and a rollback gives
-- the number back, exactly as restaurant_daily_order_counters already works.
create table restaurant_daily_tab_counters (
    restaurant_id uuid   not null references restaurants (id),
    business_date date   not null,
    last_number   bigint not null,
    primary key (restaurant_id, business_date),
    constraint restaurant_daily_tab_counters_positive check (last_number >= 1)
);

-- A tab is the bill of one table. Its access token is the same shape and the same discipline as an order's: the
-- plaintext is never stored, access_token_hash is its SHA-256 and the only form used to find a tab, and the sealed
-- copy lets a repeated open-or-join return the same token. The token is 24 random bytes written as 32 URL-safe
-- Base64 characters, and the cipher seals that text, so the ciphertext is 32 bytes plus the 16-byte GCM tag, in
-- the same way orders store 43 characters as 59 bytes. Money is whole PHP centavos (bigint) throughout.
create table tabs (
    id                       uuid primary key,
    restaurant_id            uuid         not null references restaurants (id),
    -- The identifier in the diner's URL. Knowing it is not enough: reading a tab also needs its token.
    public_id                uuid         not null,
    table_id                 uuid         not null,
    -- Labels as the diners saw them. A moved tab carries the new table's label (the move rewrites it).
    table_label              varchar(40)  not null,
    restaurant_name          varchar(120) not null,
    business_date            date         not null,
    -- The daily counter above; displayed as "Tab 7".
    tab_number               integer      not null,
    status                   varchar(16)  not null,
    closed_reason            varchar(20),
    closed_by_staff_id       uuid,
    closed_at                timestamptz,
    -- When the sweep found this tab inactive for longer than the configured window. A flag is a prompt for a
    -- person, never a void: the food was served, so the money is owed and no stock goes back.
    flagged_at               timestamptz,
    -- Snapshotted when the tab opens, so one bill never carries two rates and a settings change during dinner
    -- cannot move it.
    service_charge_rate_bp   integer      not null default 0,
    -- Recomputed from the live rounds while the tab is OPEN, frozen while it is SETTLING.
    amount_due_centavos      bigint       not null default 0,
    -- Recomputed from the PAID shares under this row's lock at every settlement, never incremented blind.
    paid_centavos            bigint       not null default 0,
    -- Written once, at close: what a walkout or an offline settlement left unpaid.
    unpaid_centavos          bigint       not null default 0,
    access_token_hash        bytea        not null,
    access_token_key_version integer      not null,
    access_token_nonce       bytea        not null,
    access_token_ciphertext  bytea        not null,
    version                  bigint       not null default 0,
    created_at               timestamptz  not null default now(),
    updated_at               timestamptz  not null default now(),
    constraint tabs_restaurant_id_id_key unique (restaurant_id, id),
    constraint tabs_restaurant_public_id_key unique (restaurant_id, public_id),
    constraint tabs_restaurant_number_key unique (restaurant_id, business_date, tab_number),
    constraint tabs_access_token_hash_key unique (access_token_hash),
    constraint tabs_table_fk foreign key (restaurant_id, table_id)
        references dining_tables (restaurant_id, id),
    constraint tabs_closed_by_fk foreign key (restaurant_id, closed_by_staff_id)
        references staff_users (restaurant_id, id),
    constraint tabs_status_valid check (status in ('OPEN', 'SETTLING', 'CLOSED')),
    constraint tabs_closed_reason_valid check (
        closed_reason is null
        or closed_reason in ('PAID', 'STAFF_CLOSED', 'WALKOUT', 'SETTLED_OFFLINE', 'VOIDED')),
    -- A closed tab always says why, and a tab that is not closed never does.
    constraint tabs_close_consistent check ((status = 'CLOSED') = (closed_reason is not null)),
    constraint tabs_closed_at_consistent check ((status = 'CLOSED') = (closed_at is not null)),
    constraint tabs_number_positive check (tab_number >= 1),
    constraint tabs_service_charge_rate_valid check (service_charge_rate_bp between 0 and 2000),
    constraint tabs_amounts_non_negative check (
        amount_due_centavos >= 0 and paid_centavos >= 0 and unpaid_centavos >= 0),
    -- No overpayment, as a fact of the database rather than a service-level check that is correct until the next
    -- code path. The tab row lock in settlement is what makes the closing decision single; this is the floor
    -- nobody can get under, including a repair script.
    constraint tabs_no_overpayment check (paid_centavos <= amount_due_centavos),
    constraint tabs_label_valid check (
        table_label = btrim(table_label) and char_length(table_label) between 1 and 40
        and table_label !~ '[[:cntrl:]]'),
    constraint tabs_access_token_hash_length check (octet_length(access_token_hash) = 32),
    constraint tabs_access_token_key_version_positive check (access_token_key_version > 0),
    constraint tabs_access_token_nonce_length check (octet_length(access_token_nonce) = 12),
    constraint tabs_access_token_ciphertext_length check (octet_length(access_token_ciphertext) = 48),
    constraint tabs_version_non_negative check (version >= 0)
);
-- One live tab per table. Two writers racing to open a tab must not both win, and only an index can say so for
-- every future writer; it is partial so a table can be used again the moment its tab closes.
create unique index tabs_live_table_key on tabs (restaurant_id, table_id) where status <> 'CLOSED';
create index tabs_restaurant_status_idx on tabs (restaurant_id, status, created_at);
create index tabs_restaurant_flagged_idx on tabs (restaurant_id, flagged_at)
    where status <> 'CLOSED';

-- ------------------------------------------------------------------------ 3. A round is an order on a tab

-- Nullable with no default, so this is metadata only on a populated orders table: every existing order predates
-- tabs and belongs to none. Both columns are set together or not at all.
alter table orders add column tab_id uuid;
alter table orders add column tab_round_sequence integer;
alter table orders add constraint orders_tab_fk foreign key (restaurant_id, tab_id)
    references tabs (restaurant_id, id) not valid;
alter table orders add constraint orders_tab_pair check (
    (tab_id is null) = (tab_round_sequence is null)) not valid;
alter table orders add constraint orders_tab_round_sequence_valid check (
    tab_round_sequence is null or tab_round_sequence >= 1) not valid;
alter table orders validate constraint orders_tab_fk;
alter table orders validate constraint orders_tab_pair;
alter table orders validate constraint orders_tab_round_sequence_valid;
-- Rounds are numbered within their tab, so "Round 2" is one row and a replayed placement cannot invent a second.
create unique index orders_tab_round_key on orders (restaurant_id, tab_id, tab_round_sequence)
    where tab_id is not null;

-- ------------------------------------------------------------------------------- 4. The split plan and shares

-- One live plan per tab. The plan prices every share at once and fixes the tab's amount due, because the service
-- charge is computed on the tab total and a statutory claim on one share moves the post-discount total: share
-- amounts are only well defined relative to each other.
create table tab_splits (
    id                  uuid primary key,
    restaurant_id       uuid        not null references restaurants (id),
    tab_id              uuid        not null,
    mode                varchar(10) not null,
    share_count         integer     not null,
    amount_due_centavos bigint      not null,
    -- The diner's own key for this one plan, so a double-tapped confirm replays it instead of making a second one.
    client_request_id   uuid        not null,
    cancelled_at        timestamptz,
    created_at          timestamptz not null default now(),
    constraint tab_splits_restaurant_id_id_key unique (restaurant_id, id),
    constraint tab_splits_client_request_key unique (restaurant_id, client_request_id),
    constraint tab_splits_tab_fk foreign key (restaurant_id, tab_id) references tabs (restaurant_id, id),
    constraint tab_splits_mode_valid check (mode in ('FULL', 'EVEN', 'ITEMS', 'SEATS')),
    constraint tab_splits_share_count_valid check (share_count between 1 and 20),
    -- A FULL split is one share by definition; every other mode is at least two.
    constraint tab_splits_full_is_one_share check (mode <> 'FULL' or share_count = 1),
    constraint tab_splits_amount_non_negative check (amount_due_centavos >= 0)
);
create unique index tab_splits_live_key on tab_splits (restaurant_id, tab_id) where cancelled_at is null;

-- dining_chairs was keyed (restaurant_id, table_id, id), because an order names a chair of a known table. A share
-- knows its tab, not a table, so it references the chair by tenant and id; this index is what that key needs. It
-- is created before the table that depends on it, so the file reads top to bottom.
create unique index dining_chairs_restaurant_id_id_key on dining_chairs (restaurant_id, id);

-- A share, not a diner, is the money object: it has an amount, an allocation of lines, at most one statutory
-- claim, one payment, its own receipt and its own refunds. There is no participant or guest entity anywhere,
-- which is deliberate — this product is anonymous by design and a durable diner identity would buy no arithmetic.
create table tab_shares (
    id                         uuid primary key,
    restaurant_id              uuid        not null references restaurants (id),
    tab_id                     uuid        not null,
    split_id                   uuid        not null,
    share_index                integer     not null,
    label                      varchar(60) not null,
    -- Set for a SEATS split, null otherwise. The chair keeps its ordering identity in every mode; it simply stops
    -- being a payment boundary once a restaurant runs tabs.
    chair_id                   uuid,
    chair_label                varchar(40),
    status                     varchar(10) not null,
    -- What the settlement matches this share's payment against, such as "7-S2". The restaurant's own reference,
    -- never a provider identifier and never a secret.
    payment_reference          varchar(20) not null,
    gross_centavos             bigint      not null default 0,
    merchant_discount_centavos bigint      not null default 0,
    payable_centavos           bigint      not null default 0,
    service_charge_centavos    bigint      not null default 0,
    amount_due_centavos        bigint      not null default 0,
    calculation_snapshot_id    uuid,
    claim_id                   uuid,
    paid_at                    timestamptz,
    voided_at                  timestamptz,
    version                    bigint      not null default 0,
    created_at                 timestamptz not null default now(),
    updated_at                 timestamptz not null default now(),
    constraint tab_shares_restaurant_id_id_key unique (restaurant_id, id),
    constraint tab_shares_split_index_key unique (restaurant_id, split_id, share_index),
    constraint tab_shares_payment_reference_key unique (restaurant_id, payment_reference),
    constraint tab_shares_tab_fk foreign key (restaurant_id, tab_id) references tabs (restaurant_id, id),
    constraint tab_shares_split_fk foreign key (restaurant_id, split_id)
        references tab_splits (restaurant_id, id),
    constraint tab_shares_chair_fk foreign key (restaurant_id, chair_id)
        references dining_chairs (restaurant_id, id),
    constraint tab_shares_snapshot_fk foreign key (restaurant_id, calculation_snapshot_id)
        references calculation_snapshots (restaurant_id, id),
    constraint tab_shares_claim_fk foreign key (restaurant_id, claim_id)
        references statutory_claims (restaurant_id, id),
    constraint tab_shares_status_valid check (status in ('PLANNED', 'PAYING', 'PAID', 'VOID')),
    constraint tab_shares_index_valid check (share_index between 0 and 19),
    constraint tab_shares_label_valid check (
        label = btrim(label) and char_length(label) between 1 and 60 and label !~ '[[:cntrl:]]'),
    constraint tab_shares_chair_pair check ((chair_id is null) = (chair_label is null)),
    constraint tab_shares_amounts_non_negative check (
        gross_centavos >= 0 and merchant_discount_centavos >= 0 and payable_centavos >= 0
        and service_charge_centavos >= 0 and amount_due_centavos >= 0),
    -- One line, and it makes a mispriced share unrepresentable.
    constraint tab_shares_amount_reconciles check (
        amount_due_centavos = payable_centavos + service_charge_centavos),
    constraint tab_shares_paid_at_consistent check ((status = 'PAID') = (paid_at is not null)),
    constraint tab_shares_voided_at_consistent check ((status = 'VOID') = (voided_at is not null)),
    -- A paid share always has the calculation it was charged under, which is what its receipt is printed from.
    constraint tab_shares_paid_has_a_snapshot check (
        status <> 'PAID' or calculation_snapshot_id is not null),
    constraint tab_shares_version_non_negative check (version >= 0)
);
create index tab_shares_tab_idx on tab_shares (restaurant_id, tab_id, share_index);
create index tab_shares_split_idx on tab_shares (restaurant_id, split_id);

-- The frozen allocation that makes a share re-priceable. A row is already the shape of a statutory calculation
-- line (a gross amount, a tax treatment and an eligibility flag), so the audited arithmetic needs no change.
create table tab_share_items (
    id                          uuid primary key,
    restaurant_id               uuid        not null references restaurants (id),
    share_id                    uuid        not null,
    order_id                    uuid        not null,
    order_item_id               uuid        not null,
    -- Denormalised from the split so the quantity rule below is a local check rather than a join.
    split_mode                  varchar(10) not null,
    -- Whole units for ITEMS and SEATS; null for a FULL or EVEN portion row, where the money columns carry the
    -- portion and a unit count would be a fraction.
    quantity                    integer,
    gross_centavos              bigint      not null,
    merchant_discount_centavos  bigint      not null default 0,
    tax_treatment               varchar(20) not null,
    statutory_discount_eligible boolean     not null,
    created_at                  timestamptz not null default now(),
    constraint tab_share_items_restaurant_id_id_key unique (restaurant_id, id),
    constraint tab_share_items_share_item_key unique (restaurant_id, share_id, order_item_id),
    constraint tab_share_items_share_fk foreign key (restaurant_id, share_id)
        references tab_shares (restaurant_id, id),
    constraint tab_share_items_item_fk foreign key (restaurant_id, order_id, order_item_id)
        references order_items (restaurant_id, order_id, id),
    constraint tab_share_items_split_mode_valid check (split_mode in ('FULL', 'EVEN', 'ITEMS', 'SEATS')),
    constraint tab_share_items_quantity_pair check (
        (quantity is not null) = (split_mode in ('ITEMS', 'SEATS'))),
    constraint tab_share_items_quantity_valid check (quantity is null or quantity between 1 and 99),
    constraint tab_share_items_tax_treatment_valid check (
        tax_treatment in ('VATABLE', 'VAT_EXEMPT', 'ZERO_RATED')),
    constraint tab_share_items_amounts_non_negative check (
        gross_centavos >= 0 and merchant_discount_centavos >= 0)
);
create index tab_share_items_share_idx on tab_share_items (restaurant_id, share_id);
create index tab_share_items_order_idx on tab_share_items (restaurant_id, order_id, order_item_id);

-- The audit trail of a tab. order_staff_actions.order_id is NOT NULL and load-bearing there, so a tab act gets
-- its own append-only table rather than a weakened version of that one.
create table tab_staff_actions (
    id                uuid primary key,
    restaurant_id     uuid         not null references restaurants (id),
    tab_id            uuid         not null,
    share_id          uuid,
    action            varchar(20)  not null,
    reason_code       varchar(30),
    note              varchar(500),
    actor_id          uuid         not null,
    refund_id         uuid,
    client_request_id uuid         not null,
    created_at        timestamptz  not null default now(),
    constraint tab_staff_actions_restaurant_id_id_key unique (restaurant_id, id),
    constraint tab_staff_actions_client_request_key unique (restaurant_id, client_request_id),
    constraint tab_staff_actions_tab_fk foreign key (restaurant_id, tab_id) references tabs (restaurant_id, id),
    constraint tab_staff_actions_share_fk foreign key (restaurant_id, share_id)
        references tab_shares (restaurant_id, id),
    constraint tab_staff_actions_actor_fk foreign key (restaurant_id, actor_id)
        references staff_users (restaurant_id, id),
    constraint tab_staff_actions_refund_fk foreign key (restaurant_id, refund_id)
        references order_refunds (restaurant_id, id),
    constraint tab_staff_actions_action_valid check (
        action in ('CLOSE_TAB', 'MOVE_TAB', 'VOID_SHARE', 'REFUND_SHARE')),
    -- An act about a share names one; an act about the tab does not.
    constraint tab_staff_actions_share_consistent check (
        (action in ('VOID_SHARE', 'REFUND_SHARE')) = (share_id is not null)),
    constraint tab_staff_actions_refund_consistent check (action = 'REFUND_SHARE' or refund_id is null),
    constraint tab_staff_actions_note_valid check (
        note is null or (note = btrim(note) and char_length(note) between 1 and 500
            and note !~ '[[:cntrl:]]'))
);
create index tab_staff_actions_tab_idx on tab_staff_actions (restaurant_id, tab_id, created_at);

create function refuse_tab_staff_action_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Tab staff actions are an append-only record'
        using errcode = 'integrity_constraint_violation';
end;
$$;
create trigger tab_staff_actions_immutable
    before update or delete on tab_staff_actions
    for each row execute function refuse_tab_staff_action_change();

-- A share's status is forward-only, in the same shape as enforce_statutory_claim_transition. VOID is reachable
-- from PLANNED and from PAYING (the hosted session is expired first, through the existing expiry path); it is
-- never reachable from PAID, because money that arrived is unmade by a refund and nothing else.
create function enforce_tab_share_transition() returns trigger
    language plpgsql as
$$
begin
    if old.status = new.status then
        return new;
    end if;
    if not ((old.status = 'PLANNED' and new.status in ('PAYING', 'PAID', 'VOID'))
         or (old.status = 'PAYING' and new.status in ('PAID', 'VOID'))) then
        raise exception 'A tab share cannot move from % to %', old.status, new.status
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;
create trigger tab_shares_status_transition
    before update on tab_shares
    for each row execute function enforce_tab_share_transition();

-- --------------------------------------------------------- 5. Payments: an order or a share, never both

-- A share payment is an ordinary payments row with tab_share_id set and order_id null, so it flows through the
-- existing claim, lease, session, webhook, settlement, expiry and reconciliation code with no new plumbing:
-- WebhookCandidateLocator looks a session up by (provider, environment, provider_session_id) and never joins
-- orders. Null order_id is the honest statement that this money was paid against a tab rather than one order.
alter table payments add column tab_id uuid;
alter table payments add column tab_share_id uuid;
alter table payments alter column order_id drop not null;
alter table payments add constraint payments_tab_fk foreign key (restaurant_id, tab_id)
    references tabs (restaurant_id, id) on delete restrict not valid;
alter table payments add constraint payments_share_fk foreign key (restaurant_id, tab_share_id)
    references tab_shares (restaurant_id, id) on delete restrict not valid;
-- Exactly one subject. Any other combination is unrepresentable, which is what every money reader depends on.
alter table payments add constraint payments_one_subject check (
    ((order_id is not null)::int + (tab_share_id is not null)::int) = 1) not valid;
alter table payments add constraint payments_share_names_its_tab check (
    (tab_share_id is null) = (tab_id is null)) not valid;
alter table payments validate constraint payments_tab_fk;
alter table payments validate constraint payments_share_fk;
alter table payments validate constraint payments_one_subject;
alter table payments validate constraint payments_share_names_its_tab;
-- One payment per order stays true; it just stops applying to rows that name no order. The partial index accepts
-- exactly the rows the constraint did, because every row that was already there has a non-null order_id.
alter table payments drop constraint payments_restaurant_order_key;
create unique index payments_restaurant_order_key on payments (restaurant_id, order_id)
    where order_id is not null;
create unique index payments_restaurant_share_key on payments (restaurant_id, tab_share_id)
    where tab_share_id is not null;

-- ------------------------------------- 6. The claim, the calculation, the selection, the receipt, the refund

-- Each of these four tables gains a share as a second possible subject, with a check that exactly one is named.
-- Their order_id becomes nullable, which is a catalogue-only change, and every row already there keeps its order.
alter table calculation_snapshots add column tab_share_id uuid;
alter table calculation_snapshots alter column order_id drop not null;
alter table calculation_snapshots add constraint calculation_snapshots_share_fk
    foreign key (restaurant_id, tab_share_id) references tab_shares (restaurant_id, id) not valid;
alter table calculation_snapshots add constraint calculation_snapshots_one_subject check (
    ((order_id is not null)::int + (tab_share_id is not null)::int) = 1) not valid;
alter table calculation_snapshots validate constraint calculation_snapshots_share_fk;
alter table calculation_snapshots validate constraint calculation_snapshots_one_subject;
create index calculation_snapshots_share_idx
    on calculation_snapshots (restaurant_id, tab_share_id, created_at) where tab_share_id is not null;

alter table statutory_claims add column tab_share_id uuid;
alter table statutory_claims alter column order_id drop not null;
alter table statutory_claims add constraint statutory_claims_share_fk
    foreign key (restaurant_id, tab_share_id) references tab_shares (restaurant_id, id) not valid;
alter table statutory_claims add constraint statutory_claims_one_subject check (
    ((order_id is not null)::int + (tab_share_id is not null)::int) = 1) not valid;
alter table statutory_claims validate constraint statutory_claims_share_fk;
alter table statutory_claims validate constraint statutory_claims_one_subject;
-- One claim per subject, as before, now stated once per subject kind.
alter table statutory_claims drop constraint statutory_claims_order_key;
create unique index statutory_claims_order_key on statutory_claims (restaurant_id, order_id)
    where order_id is not null;
create unique index statutory_claims_share_key on statutory_claims (restaurant_id, tab_share_id)
    where tab_share_id is not null;

-- The selection is the recorded choice between the merchant promotion and the statutory benefit, which a claimed
-- share needs exactly as a claimed order does: the two are alternatives on one eligible amount, never a stack, so
-- a share that took the statutory benefit carries a smaller merchant discount and the reconcile check still holds.
-- Its snapshot_key already covers a share's selection one-to-one, so no unique key changes here.
alter table order_discount_selections add column tab_share_id uuid;
alter table order_discount_selections alter column order_id drop not null;
alter table order_discount_selections add constraint order_discount_selections_share_fk
    foreign key (restaurant_id, tab_share_id) references tab_shares (restaurant_id, id) not valid;
alter table order_discount_selections add constraint order_discount_selections_one_subject check (
    ((order_id is not null)::int + (tab_share_id is not null)::int) = 1) not valid;
alter table order_discount_selections validate constraint order_discount_selections_share_fk;
alter table order_discount_selections validate constraint order_discount_selections_one_subject;

-- One receipt per paid share and none for the tab: each payer is a purchaser entitled to an invoice for what they
-- paid, and a Senior or PWD claimant must hold one that names them. Issuing a tab receipt as well would
-- double-report the restaurant's gross receipts.
alter table receipts add column tab_share_id uuid;
alter table receipts alter column order_id drop not null;
alter table receipts add constraint receipts_share_fk
    foreign key (restaurant_id, tab_share_id) references tab_shares (restaurant_id, id) not valid;
alter table receipts add constraint receipts_one_subject check (
    ((order_id is not null)::int + (tab_share_id is not null)::int) = 1) not valid;
alter table receipts validate constraint receipts_share_fk;
alter table receipts validate constraint receipts_one_subject;
alter table receipts drop constraint receipts_order_key;
create unique index receipts_order_key on receipts (restaurant_id, order_id) where order_id is not null;
create unique index receipts_share_key on receipts (restaurant_id, tab_share_id)
    where tab_share_id is not null;

-- A share refund sets tab_share_id (the subject whose payment is refunded) and, for a line refund, also order_id
-- (the round whose units leave the ticket), which is why this is an OR rather than the XOR the four tables above
-- use: order_refund_lines keys on (restaurant_id, order_id, order_item_id), so a line refund has to name a round
-- for that existing key to hold. A line refund is only ever offered when the named units belong to one share.
alter table order_refunds add column tab_share_id uuid;
alter table order_refunds alter column order_id drop not null;
alter table order_refunds add constraint order_refunds_share_fk
    foreign key (restaurant_id, tab_share_id) references tab_shares (restaurant_id, id) not valid;
alter table order_refunds add constraint order_refunds_has_a_subject check (
    order_id is not null or tab_share_id is not null) not valid;
alter table order_refunds add constraint order_refunds_lines_name_a_round check (
    kind <> 'LINES' or order_id is not null) not valid;
alter table order_refunds validate constraint order_refunds_share_fk;
alter table order_refunds validate constraint order_refunds_has_a_subject;
alter table order_refunds validate constraint order_refunds_lines_name_a_round;
create index order_refunds_share_idx on order_refunds (restaurant_id, tab_share_id, created_at)
    where tab_share_id is not null;

-- The refund guard compared order_id with <>, which is NULL rather than false once the column is nullable. It is
-- restated with IS DISTINCT FROM so the guard stays exact for a share refund, whose order_id is null on both
-- sides. Nothing else about the function changes.
create or replace function guard_order_refund_change() returns trigger
    language plpgsql as
$$
begin
    if tg_op = 'DELETE' then
        raise exception 'Order refunds are a permanent record'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.restaurant_id <> new.restaurant_id or old.order_id is distinct from new.order_id
       or old.tab_share_id is distinct from new.tab_share_id
       or old.payment_id <> new.payment_id or old.resulting_snapshot_id <> new.resulting_snapshot_id
       or old.kind <> new.kind or old.amount_centavos <> new.amount_centavos
       or old.gross_centavos <> new.gross_centavos
       or old.merchant_discount_centavos <> new.merchant_discount_centavos
       or old.vat_exempt_centavos <> new.vat_exempt_centavos
       or old.statutory_discount_centavos <> new.statutory_discount_centavos
       or old.currency <> new.currency or old.reason_code <> new.reason_code
       or old.actor_id <> new.actor_id or old.client_request_id <> new.client_request_id
       or old.provider <> new.provider or old.environment <> new.environment
       or old.provider_reason <> new.provider_reason or old.requested_at <> new.requested_at then
        raise exception 'What an order refund records cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.status <> new.status and not (
           (old.status = 'REQUESTED' and new.status in ('PENDING', 'SUCCEEDED', 'FAILED'))
        or (old.status = 'PENDING' and new.status in ('SUCCEEDED', 'FAILED'))) then
        raise exception 'An order refund cannot move from % to %', old.status, new.status
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.provider_refund_id is not null and new.provider_refund_id is distinct from old.provider_refund_id then
        raise exception 'A provider refund id cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.provider_transfer_link is not null
       and new.provider_transfer_link is distinct from old.provider_transfer_link then
        raise exception 'A refund claim link cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;

-- The selection agreement compared order_id with =, which is NULL rather than true once a selection's subject can
-- be a share: both sides are null, and null = null is null. It is restated with IS NOT DISTINCT FROM and extended
-- to compare the share subject as well, so a share's selection has to agree with its own snapshot and its own
-- claim exactly as an order's does. Nothing else about the function changes; it is the same restatement this step
-- already makes to guard_order_refund_change, and for the same reason.
create or replace function enforce_discount_selection_agreement() returns trigger
    language plpgsql as
$$
declare
    agrees boolean;
begin
    select case when new.selected_option = 'MERCHANT'
                then new.merchant_payable_centavos
                else new.statutory_payable_centavos end = s.payable_centavos
           and s.claim_id = new.claim_id
           and s.order_id is not distinct from new.order_id
           and s.tab_share_id is not distinct from new.tab_share_id
           and c.order_id is not distinct from new.order_id
           and c.tab_share_id is not distinct from new.tab_share_id
           and s.provisional = new.provisional
      into agrees
      from calculation_snapshots s
      join statutory_claims c
        on c.restaurant_id = new.restaurant_id and c.id = new.claim_id
     where s.restaurant_id = new.restaurant_id and s.id = new.snapshot_id;
    if agrees is distinct from true then
        raise exception 'A discount selection must agree with its calculation snapshot and its claim'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;

-- -------------------------------------------------------------- 7. The two sums the database keeps honest

-- The shares of a live plan sum to its amount due. It has to hold at commit across several inserts, so it is a
-- deferred constraint trigger rather than a check; a cancelled plan is exempt, because closing a settling tab
-- voids its unpaid shares and cancels the plan in the same transaction.
create function check_tab_split_shares_reconcile() returns trigger
    language plpgsql as
$$
declare
    planned bigint;
    allocated bigint;
begin
    select s.amount_due_centavos into planned
      from tab_splits s
     where s.restaurant_id = new.restaurant_id and s.id = new.split_id and s.cancelled_at is null;
    if not found then
        return null;
    end if;
    select coalesce(sum(amount_due_centavos), 0) into allocated
      from tab_shares
     where restaurant_id = new.restaurant_id and split_id = new.split_id;
    if allocated <> planned then
        raise exception 'Tab shares do not sum to their split plan'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;
create constraint trigger tab_shares_reconcile
    after insert or update on tab_shares
    deferrable initially deferred
    for each row execute function check_tab_split_shares_reconcile();

-- The tab's paid total is the sum of its paid shares, recomputed rather than incremented, so a lost update cannot
-- close a tab that is a share short. Deferred for the same reason as above: the share and the tab are written in
-- one transaction.
-- The proof itself, so the two trigger functions below state it once. They are separate functions because a
-- plpgsql trigger resolves every field it names against its own table's row type: one body reading both
-- new.tab_id and new.id would fail to resolve on whichever table it was attached to.
create function assert_tab_paid_total(tenant uuid, subject uuid) returns void
    language plpgsql as
$$
declare
    collected bigint;
    recorded  bigint;
begin
    select paid_centavos into recorded from tabs where restaurant_id = tenant and id = subject;
    if not found then
        return;
    end if;
    select coalesce(sum(amount_due_centavos), 0) into collected
      from tab_shares
     where restaurant_id = tenant and tab_id = subject and status = 'PAID';
    if recorded <> collected then
        raise exception 'A tab''s paid total does not match its paid shares'
            using errcode = 'integrity_constraint_violation';
    end if;
end;
$$;
create function check_tab_shares_paid_total() returns trigger
    language plpgsql as
$$
begin
    perform assert_tab_paid_total(new.restaurant_id, new.tab_id);
    return null;
end;
$$;
create function check_tabs_paid_total() returns trigger
    language plpgsql as
$$
begin
    perform assert_tab_paid_total(new.restaurant_id, new.id);
    return null;
end;
$$;
create constraint trigger tab_shares_paid_total_reconcile
    after insert or update on tab_shares
    deferrable initially deferred
    for each row execute function check_tab_shares_paid_total();
create constraint trigger tabs_paid_total_reconcile
    after update on tabs
    deferrable initially deferred
    for each row when (new.paid_centavos is distinct from old.paid_centavos)
    execute function check_tabs_paid_total();
