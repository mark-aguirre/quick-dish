-- The shift and the drawer, the X-read and the Z-read, and BIR invoice readiness (gaps #1 and #2 of the
-- restaurant-standards audit, phase 3 of four).
--
-- What it adds: four tables this feature owns (shifts, cash_movements, z_reads and the Z-number counter), the two
-- attribution columns every settled row needs (shift_id, which drawer it moved through, and z_read_id, which
-- business-day document it belongs to), the restaurant's own permit and invoice-series fields, and the six
-- identity columns a receipt freezes at issue so a later settings edit never restates a document already handed
-- over.
--
-- Additive only. No INSERT, no UPDATE, no DELETE, no column drop, no type change and no index rebuild, so every
-- existing restaurant, order, payment, receipt and refund keeps the row it has. It is reversed by dropping the new
-- tables, columns, constraints, indexes and triggers.
--
-- Safety on an already-populated database:
--   * Of the two defaulted non-null columns, restaurants.invoice_series_start carries a constant default, which
--     PostgreSQL 11 and later store in the catalogue with no table rewrite, and 1 is the value every existing
--     series logically has: an existing receipt's printed number is unchanged because
--     series_start - 1 + sequence = sequence. restaurants.cash_shift_enforced_from defaults to now(), which is
--     stable rather than volatile, so it too is evaluated once and stored as the catalogue's missing value, giving
--     every existing tenant this migration's own instant.
--   * Every other new column is nullable and null on every existing row, so every new check passes trivially.
--   * The checks on restaurants are added plainly: that table holds one row per tenant, so the scan is
--     microseconds. The checks on receipts are added NOT VALID and validated in a second statement (V28's
--     precedent), because that table grows with sales: the first statement takes a brief ACCESS EXCLUSIVE for the
--     catalogue change and the second scans under SHARE UPDATE EXCLUSIVE, blocking neither reads nor writes. The
--     four new foreign keys on payments and order_refunds are added the same way.
--   * The four new tables are built empty.
--   * Production runs one API replica with Flyway run while the API is stopped, so no running code sees a
--     half-applied state.
--
-- What is backfilled, and what deliberately is not: nothing is rewritten. An existing payment or refund keeps
-- shift_id = null, which is the truth -- it was settled before a drawer existed -- and cash_shift_enforced_from
-- keeps that truth out of the unattributed-cash detector the two reads carry. It also keeps z_read_id = null, so
-- the first Z-read of a restaurant attributes the whole of its history to itself, which is exactly the window that
-- read already covers (from the earliest payment to its own cutoff). An existing receipt keeps a null series
-- prefix and null permit columns, so it prints precisely as it was printed and its number does not move.

-- ------------------------------------------------------------------------------ 1. One drawer, one open shift

-- QuickDish has no terminal or device registry, so "which drawer" is not a fact the product can establish: one
-- drawer per restaurant is the only attribution that is true, and the partial unique index below is what makes it
-- so. A shift names who opened it, not whose it is.
create table shifts (
    id                    uuid         primary key,
    restaurant_id         uuid         not null references restaurants (id),
    business_date         date         not null,
    status                varchar(12)  not null,
    opened_by             uuid         not null,
    opened_at             timestamptz  not null,
    opening_float_centavos bigint      not null,
    closed_by             uuid,
    closed_at             timestamptz,
    -- What was counted out of the drawer, what the server said should be in it, and the difference. All three are
    -- written in one statement at the close, which is why closed_consistent can state them as one fact.
    counted_centavos      bigint,
    expected_centavos     bigint,
    variance_centavos     bigint,
    variance_approved_by  uuid,
    variance_approved_at  timestamptz,
    close_note            varchar(280),
    open_request_id       uuid         not null,
    close_request_id      uuid,
    constraint shifts_restaurant_id_id_key unique (restaurant_id, id),
    constraint shifts_opened_by_fk foreign key (restaurant_id, opened_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint shifts_closed_by_fk foreign key (restaurant_id, closed_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint shifts_variance_approved_by_fk foreign key (restaurant_id, variance_approved_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint shifts_status_valid check (status in ('OPEN', 'CLOSED')),
    constraint shifts_opening_float_bounded check (opening_float_centavos between 0 and 100000000),
    constraint shifts_counted_bounded check (counted_centavos is null or counted_centavos between 0 and 1000000000),
    -- A closed shift states its count, its expected amount and their difference, or it is not closed. No code path
    -- can store half a close.
    constraint shifts_closed_consistent check ((status = 'CLOSED') = (closed_at is not null and closed_by is not null
        and counted_centavos is not null and expected_centavos is not null and variance_centavos is not null)),
    -- The variance follows from the two numbers printed beside it, always.
    constraint shifts_variance_identity check (
        variance_centavos is null or variance_centavos = counted_centavos - expected_centavos),
    constraint shifts_approval_after_close check (
        variance_approved_at is null or (status = 'CLOSED' and variance_approved_by is not null)),
    constraint shifts_closed_after_opened check (closed_at is null or closed_at > opened_at),
    constraint shifts_close_note_printable check (close_note is null or close_note !~ '[[:cntrl:]]')
);
-- At most one open shift per restaurant. Two concurrent opens are a race no service-level read can settle, so the
-- database settles it.
create unique index shifts_one_open_key on shifts (restaurant_id) where status = 'OPEN';
-- A double-tapped Open replays the shift it already opened rather than opening a second one.
create unique index shifts_open_request_key on shifts (restaurant_id, open_request_id);
create unique index shifts_close_request_key on shifts (restaurant_id, close_request_id)
    where close_request_id is not null;
-- The shift list, newest first, and the business-day lock's own lookup.
create index shifts_recent_idx on shifts (restaurant_id, opened_at desc);
create index shifts_business_date_idx on shifts (restaurant_id, business_date);

-- ------------------------------------------------------------------------- 2. Money into and out of the drawer

-- A paid-in or paid-out is the only drawer movement that is neither a sale nor a refund: a bank deposit, petty
-- cash, a supplier paid from the till, a float top-up or a correction. The reason set is fixed and the note rule
-- mirrors order_staff_actions exactly, so a drawer record reads the same way a void or a cancel does.
create table cash_movements (
    id                uuid         primary key,
    restaurant_id     uuid         not null references restaurants (id),
    shift_id          uuid         not null,
    kind              varchar(12)  not null,
    amount_centavos   bigint       not null,
    reason_code       varchar(30)  not null,
    note              varchar(280),
    actor_id          uuid         not null,
    client_request_id uuid         not null,
    created_at        timestamptz  not null default now(),
    constraint cash_movements_restaurant_id_id_key unique (restaurant_id, id),
    constraint cash_movements_client_request_key unique (restaurant_id, client_request_id),
    constraint cash_movements_shift_fk foreign key (restaurant_id, shift_id)
        references shifts (restaurant_id, id) on delete restrict,
    constraint cash_movements_actor_fk foreign key (restaurant_id, actor_id)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint cash_movements_kind_valid check (kind in ('PAID_IN', 'PAID_OUT')),
    -- Always positive: kind carries the direction, so a signed amount would let one movement contradict itself.
    constraint cash_movements_amount_bounded check (amount_centavos between 1 and 100000000),
    constraint cash_movements_reason_valid check (reason_code in (
        'BANK_DEPOSIT', 'PETTY_CASH', 'SUPPLIER_PAYMENT', 'FLOAT_TOP_UP', 'CORRECTION', 'OTHER')),
    constraint cash_movements_other_has_note check (
        reason_code <> 'OTHER' or (note is not null and length(btrim(note)) > 0)),
    constraint cash_movements_note_printable check (note is null or note !~ '[[:cntrl:]]')
);
-- The drawer block's own query: one shift's movements in order.
create index cash_movements_shift_idx on cash_movements (restaurant_id, shift_id, created_at);

-- ---------------------------------------------------------------------- 3. The document that closes a day

-- A Z-read is taken once, numbered, and never changed. It covers [window_start_at, cutoff_at), chained from the
-- previous read's cutoff, and every settled row it counted carries its id in z_read_id, so "every settled peso
-- belongs to exactly one Z-read" is a column a query can check rather than an inference from two timestamps.
create table z_reads (
    id                             uuid        primary key,
    restaurant_id                  uuid        not null references restaurants (id),
    z_number                       bigint      not null,
    business_date                  date        not null,
    window_start_at                timestamptz not null,
    cutoff_at                      timestamptz not null,
    taken_by                       uuid        not null,
    taken_at                       timestamptz not null,
    client_request_id              uuid        not null,
    -- The sale block.
    sale_count                     integer     not null,
    gross_centavos                 bigint      not null,
    merchant_discount_centavos     bigint      not null,
    statutory_discount_centavos    bigint      not null,
    senior_discount_centavos       bigint      not null,
    pwd_discount_centavos          bigint      not null,
    service_charge_centavos        bigint      not null,
    -- The five VAT classes, summed from the frozen receipts of the window's sales and never recomputed: the rate
    -- is national law held in StatutoryPolicy and the inclusive-price arithmetic is ReceiptAmounts', so a read
    -- that re-derived either could disagree with the receipt in a diner's hand.
    vatable_sales_centavos         bigint      not null,
    vat_amount_centavos            bigint      not null,
    vat_exempt_sales_centavos      bigint      not null,
    zero_rated_sales_centavos      bigint      not null,
    non_vat_sales_centavos         bigint      not null,
    -- Three sales figures, not one. receipted_sales_centavos is the sum of those frozen receipt totals, where
    -- every term is non-negative and no refund term exists; refunded_centavos is what settled back in the window;
    -- net_sales_centavos is their difference and is the one that may be negative, which a quiet morning after a
    -- busy night really does produce. One column carrying both meanings would either fire the class identity below
    -- on the first window with a refund or make the negative-net case unrepresentable.
    receipted_sales_centavos       bigint      not null,
    refunded_centavos              bigint      not null,
    net_sales_centavos             bigint      not null,
    refund_count                   integer     not null,
    -- The part of refunded_centavos reversing a sale settled before this window opened. Named rather than
    -- footnoted: it is what lets an owner reconcile a read whose refunds exceed its sales.
    prior_period_refunded_centavos bigint      not null,
    void_count                     integer     not null,
    -- The tender block. cash and provider are the split a drawer count cares about; the five rails are what the
    -- payments report already groups by.
    cash_sales_centavos            bigint      not null,
    provider_sales_centavos        bigint      not null,
    tender_cash_centavos           bigint      not null,
    tender_card_centavos           bigint      not null,
    tender_gcash_centavos          bigint      not null,
    tender_paymaya_centavos        bigint      not null,
    tender_qrph_centavos           bigint      not null,
    tender_cash_count              integer     not null,
    tender_card_count              integer     not null,
    tender_gcash_count             integer     not null,
    tender_paymaya_count           integer     not null,
    tender_qrph_count              integer     not null,
    -- The channel block, by the channel frozen on each order.
    channel_dine_in_qr_centavos    bigint      not null,
    channel_dine_in_staff_centavos bigint      not null,
    channel_takeout_centavos       bigint      not null,
    -- The drawer block, over the shifts the window closed.
    shift_count                    integer     not null,
    opening_float_centavos         bigint      not null,
    cash_refunded_centavos         bigint      not null,
    paid_in_centavos               bigint      not null,
    paid_out_centavos              bigint      not null,
    -- Signed: float + cash sales - cash refunds + paid-in - paid-out can be below zero on a day that handed back
    -- more cash than it took, and a document is not the place to refuse a fact.
    cash_expected_centavos         bigint      not null,
    cash_counted_centavos          bigint      not null,
    cash_variance_centavos         bigint      not null,
    -- Cash with no shift at all: the detector that replaces the check constraint this phase cannot validate. Zero
    -- on a healthy restaurant, and anything above zero is money the variance would otherwise absorb in silence.
    unattributed_cash_count        integer     not null,
    unattributed_cash_centavos     bigint      not null,
    -- The receipt block. The two numbers are stored as they were printed, prefix included: the prefix is frozen
    -- per receipt, so re-rendering a number from its sequence after a prefix change would restate the document.
    receipt_count                  integer     not null,
    first_sequence_number          bigint,
    last_sequence_number           bigint,
    first_receipt_number           varchar(20),
    last_receipt_number            varchar(20),
    unreceipted_sale_count         integer     not null,
    unreceipted_sales_centavos     bigint      not null,
    -- A memo, not revenue: tables still eating at closing time.
    open_tab_count                 integer     not null,
    open_tab_unsettled_centavos    bigint      not null,
    -- This read's figures added to every earlier read's, which is what makes a Z number and a grand total
    -- checkable against each other.
    grand_total_gross_centavos     bigint      not null,
    grand_total_net_centavos       bigint      not null,
    constraint z_reads_restaurant_id_id_key unique (restaurant_id, id),
    constraint z_reads_number_key unique (restaurant_id, z_number),
    -- One Z-read per restaurant per business date. Two reads racing past the service's gates meet here.
    constraint z_reads_business_date_key unique (restaurant_id, business_date),
    constraint z_reads_client_request_key unique (restaurant_id, client_request_id),
    constraint z_reads_taken_by_fk foreign key (restaurant_id, taken_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint z_reads_number_positive check (z_number > 0),
    constraint z_reads_window_ordered check (cutoff_at > window_start_at),
    constraint z_reads_counts_non_negative check (
        sale_count >= 0 and refund_count >= 0 and void_count >= 0 and shift_count >= 0 and receipt_count >= 0
        and unreceipted_sale_count >= 0 and unattributed_cash_count >= 0 and open_tab_count >= 0
        and tender_cash_count >= 0 and tender_card_count >= 0 and tender_gcash_count >= 0
        and tender_paymaya_count >= 0 and tender_qrph_count >= 0),
    constraint z_reads_amounts_non_negative check (
        gross_centavos >= 0 and merchant_discount_centavos >= 0 and statutory_discount_centavos >= 0
        and senior_discount_centavos >= 0 and pwd_discount_centavos >= 0 and service_charge_centavos >= 0
        and vatable_sales_centavos >= 0 and vat_amount_centavos >= 0 and vat_exempt_sales_centavos >= 0
        and zero_rated_sales_centavos >= 0 and non_vat_sales_centavos >= 0 and receipted_sales_centavos >= 0
        and refunded_centavos >= 0 and prior_period_refunded_centavos >= 0 and cash_sales_centavos >= 0
        and provider_sales_centavos >= 0 and tender_cash_centavos >= 0 and tender_card_centavos >= 0
        and tender_gcash_centavos >= 0 and tender_paymaya_centavos >= 0 and tender_qrph_centavos >= 0
        and channel_dine_in_qr_centavos >= 0 and channel_dine_in_staff_centavos >= 0
        and channel_takeout_centavos >= 0 and opening_float_centavos >= 0 and cash_refunded_centavos >= 0
        and paid_in_centavos >= 0 and paid_out_centavos >= 0 and cash_counted_centavos >= 0
        and unattributed_cash_centavos >= 0 and unreceipted_sales_centavos >= 0
        and open_tab_unsettled_centavos >= 0),
    -- The class identity, over the receipted sales only. It is the same identity receipts_amounts_reconcile states
    -- per row, so a Z-read that failed it would be disagreeing with the receipts it was summed from.
    constraint z_reads_receipted_sales_reconcile check (
        receipted_sales_centavos = vatable_sales_centavos + vat_amount_centavos + vat_exempt_sales_centavos
            + zero_rated_sales_centavos + non_vat_sales_centavos - statutory_discount_centavos),
    -- The net identity, which is the one that admits a negative result.
    constraint z_reads_net_sales_identity check (
        net_sales_centavos = receipted_sales_centavos - refunded_centavos),
    constraint z_reads_statutory_split check (
        statutory_discount_centavos = senior_discount_centavos + pwd_discount_centavos),
    constraint z_reads_tender_split check (
        cash_sales_centavos = tender_cash_centavos
        and provider_sales_centavos = tender_card_centavos + tender_gcash_centavos + tender_paymaya_centavos
            + tender_qrph_centavos),
    constraint z_reads_prior_period_within_refunds check (
        prior_period_refunded_centavos <= refunded_centavos),
    constraint z_reads_cash_variance_identity check (
        cash_variance_centavos = cash_counted_centavos - cash_expected_centavos),
    -- A window that issued no receipt has no first or last number, and one that issued any has both.
    constraint z_reads_receipt_range_present check (
        (first_sequence_number is null) = (receipt_count = 0)
        and (last_sequence_number is null) = (receipt_count = 0)
        and (first_receipt_number is null) = (receipt_count = 0)
        and (last_receipt_number is null) = (receipt_count = 0)),
    constraint z_reads_receipt_range_ordered check (
        first_sequence_number is null or last_sequence_number >= first_sequence_number)
);
-- The Z-read list and the business-day lock's own lookup: the latest read of a restaurant.
create index z_reads_business_date_idx on z_reads (restaurant_id, business_date desc);

-- One counter row per restaurant, incremented by the same insert ... on conflict do update ... returning upsert
-- the receipt numbers already use: the statement creates and increments in one go, holds the row lock to commit so
-- two readers of one restaurant serialise, and gives the number back on a rollback. Gap-freedom is that behaviour,
-- not a convention. It is a separate table from restaurant_receipt_counters on purpose: sharing that row would
-- make every sale's receipt wait behind a day close. The cascade matches it, because a counter is bookkeeping
-- rather than a record.
create table restaurant_shift_counters (
    restaurant_id uuid        primary key references restaurants (id) on delete cascade,
    last_z_number bigint      not null,
    updated_at    timestamptz not null default now(),
    constraint restaurant_shift_counters_positive check (last_z_number > 0)
);

-- -------------------------------------------------- 4. Which drawer the money moved through, and which document

-- Nullable with no cash-implies-shift check: V35 may already have taken cash on a deployed database, so a check
-- that cash carries a shift could not be validated here without failing the migration. The rule is enforced where
-- the rows are written -- PaymentStore.insertCashPayment and Refund.settledCash / settledCashForShare each take a
-- required shift reference -- and the unattributed-cash figures of z_reads are what watch for a write that slipped
-- past it.
alter table payments add column shift_id uuid;
alter table order_refunds add column shift_id uuid;
alter table payments add constraint payments_shift_fk foreign key (restaurant_id, shift_id)
    references shifts (restaurant_id, id) on delete restrict not valid;
alter table order_refunds add constraint order_refunds_shift_fk foreign key (restaurant_id, shift_id)
    references shifts (restaurant_id, id) on delete restrict not valid;
alter table payments validate constraint payments_shift_fk;
alter table order_refunds validate constraint order_refunds_shift_fk;

-- The Z-read a settled row was counted in. The read stamps it inside its own inserting transaction, over the rows
-- that are still unattributed, so a webhook that stamped paid_at before a cutoff but committed after the read's
-- queries is picked up by the next read instead of being lost to both. The key is DEFERRABLE INITIALLY DEFERRED
-- because that stamp runs before the z_reads row it names is inserted, in the same transaction.
alter table payments add column z_read_id uuid;
alter table order_refunds add column z_read_id uuid;
alter table payments add constraint payments_z_read_fk foreign key (restaurant_id, z_read_id)
    references z_reads (restaurant_id, id) on delete restrict deferrable initially deferred not valid;
alter table order_refunds add constraint order_refunds_z_read_fk foreign key (restaurant_id, z_read_id)
    references z_reads (restaurant_id, id) on delete restrict deferrable initially deferred not valid;
alter table payments validate constraint payments_z_read_fk;
alter table order_refunds validate constraint order_refunds_z_read_fk;

-- What the drawer block reads: one shift's cash in and out.
create index payments_shift_idx on payments (restaurant_id, shift_id) where shift_id is not null;
create index order_refunds_shift_idx on order_refunds (restaurant_id, shift_id) where shift_id is not null;
-- What a stored read's figures are summed over.
create index payments_z_read_idx on payments (restaurant_id, z_read_id) where z_read_id is not null;
create index order_refunds_z_read_idx on order_refunds (restaurant_id, z_read_id) where z_read_id is not null;
-- What the attribution stamp and the next window scan: settled money no Z-read has claimed yet. The predicates
-- shrink as rows are attributed, so these indexes stay small on a restaurant that closes its days.
create index payments_unattributed_idx on payments (restaurant_id, paid_at)
    where status = 'PAID' and z_read_id is null;
create index order_refunds_unattributed_idx on order_refunds (restaurant_id, settled_at)
    where status = 'SUCCEEDED' and z_read_id is null;

-- ---------------------------------------------------------------- 5. The restaurant's permit and its series

-- Structured permit fields beside the free text, not instead of it: V28's bir_permit and invoice_series may
-- already hold text a restaurant typed, which receipts froze onto issued documents, so replacing either column
-- would drop that or require parsing free text into tax fields. official() becomes "a permit number or the legacy
-- permit text is present".
alter table restaurants add column bir_permit_number        varchar(60);
alter table restaurants add column bir_permit_issued_on     date;
alter table restaurants add column bir_permit_valid_until   date;
alter table restaurants add column bir_min                  varchar(40);
alter table restaurants add column bir_serial_number        varchar(40);
alter table restaurants add column bir_accreditation_number varchar(60);
-- The series is presentation plus a one-time offset; the gap-free counter is untouched. The printed number is
-- prefix + %010d of invoice_series_start - 1 + sequence_number, so a start of 1 prints exactly what is printed
-- today. %010d is a minimum width, not a maximum, so the bound below is what keeps the number inside
-- receipts.receipt_number: eight prefix characters plus ten digits is 18, and the worst case the bound still
-- allows -- the sequence pushing the sum past 9999999999, which renders in eleven digits -- is 19.
alter table restaurants add column invoice_series_prefix    varchar(8);
alter table restaurants add column invoice_series_start     bigint not null default 1;
alter table restaurants add column invoice_series_end       bigint;
-- When the shift requirement started applying to this tenant, which is when this migration ran. Cash settled
-- before it legitimately has no shift; cash settled after it and carrying none is a bug, and that is the line the
-- unattributed-cash detector draws. now() is stable, so every existing row gets this migration's instant with no
-- table rewrite, and a restaurant created later gets its own creation instant.
alter table restaurants add column cash_shift_enforced_from timestamptz not null default now();

alter table restaurants add constraint restaurants_invoice_series_prefix_valid check (
    invoice_series_prefix is null or invoice_series_prefix ~ '^[A-Z0-9-]{1,8}$');
alter table restaurants add constraint restaurants_invoice_series_start_bounded check (
    invoice_series_start between 1 and 9999999999);
alter table restaurants add constraint restaurants_invoice_series_end_bounded check (
    invoice_series_end is null
    or (invoice_series_end >= invoice_series_start and invoice_series_end <= 9999999999));
alter table restaurants add constraint restaurants_bir_permit_dates_ordered check (
    bir_permit_valid_until is null or bir_permit_issued_on is null
    or bir_permit_valid_until >= bir_permit_issued_on);
alter table restaurants add constraint restaurants_bir_fields_printable check (
    (bir_permit_number is null or bir_permit_number !~ '[[:cntrl:]]')
    and (bir_min is null or bir_min !~ '[[:cntrl:]]')
    and (bir_serial_number is null or bir_serial_number !~ '[[:cntrl:]]')
    and (bir_accreditation_number is null or bir_accreditation_number !~ '[[:cntrl:]]'));

-- The identity a receipt prints is frozen at issue, one column per field, so a later settings edit never restates
-- a document already handed over and two receipts a prefix change apart each state the number they were printed
-- with. All nullable: a receipt issued before this step was issued under no permit at all, which is the truth
-- about it.
alter table receipts add column series_prefix            varchar(8);
alter table receipts add column bir_permit_number        varchar(60);
alter table receipts add column bir_min                  varchar(40);
alter table receipts add column bir_serial_number        varchar(40);
alter table receipts add column bir_accreditation_number varchar(60);
alter table receipts add column bir_permit_valid_until   date;
alter table receipts add constraint receipts_series_prefix_valid check (
    series_prefix is null or series_prefix ~ '^[A-Z0-9-]{1,8}$') not valid;
alter table receipts add constraint receipts_bir_fields_printable check (
    (bir_permit_number is null or bir_permit_number !~ '[[:cntrl:]]')
    and (bir_min is null or bir_min !~ '[[:cntrl:]]')
    and (bir_serial_number is null or bir_serial_number !~ '[[:cntrl:]]')
    and (bir_accreditation_number is null or bir_accreditation_number !~ '[[:cntrl:]]')) not valid;
alter table receipts validate constraint receipts_series_prefix_valid;
alter table receipts validate constraint receipts_bir_fields_printable;

-- ------------------------------------------------------------------------- 6. A drawer record cannot be edited

-- A drawer record the application can rewrite is not a record, and a Z-read that changes after it is handed over
-- is not a document. Same shape as order_staff_actions_immutable and audit_events_immutable: the guarantee is the
-- database's, not a service that exposes no update.
create function refuse_cash_movement_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Cash movements are an append-only drawer record'
        using errcode = 'integrity_constraint_violation';
end;
$$;
create trigger cash_movements_immutable
    before update or delete on cash_movements
    for each row execute function refuse_cash_movement_change();

create function refuse_z_read_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'A Z-read is taken once and never changes'
        using errcode = 'integrity_constraint_violation';
end;
$$;
create trigger z_reads_immutable
    before update or delete on z_reads
    for each row execute function refuse_z_read_change();
