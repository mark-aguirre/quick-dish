-- BIR-oriented receipts plus VAT registration and TIN settings (roadmap item 4). Additive only: every new column
-- is nullable or defaulted, and the default of vat_registration keeps every existing restaurant VAT-registered,
-- which is how every existing order was already priced. No UPDATE, no DELETE, no column drop and no type change
-- anywhere, so existing orders, calculations and amounts are untouched and the step is re-runnable against a
-- restored backup.
--
-- Safety on populated data: the one not-null column carries a constant default, which Postgres 11+ stores in the
-- catalogue (no table rewrite); the nullable columns are metadata only; the checks on restaurants validate one row
-- per tenant under a lock held for microseconds, and every existing row is trivially conforming. The check on
-- calculation_snapshots is added NOT VALID and validated as a separate statement, because that is the only table
-- here that can be large (see below). The three new tables are built empty.
alter table restaurants add column vat_registration    varchar(20) not null default 'VAT_REGISTERED';
alter table restaurants add column tax_registered_name varchar(200);
alter table restaurants add column tin                 varchar(12);
alter table restaurants add column business_address    varchar(300);
alter table restaurants add column branch_code         varchar(5);
alter table restaurants add column bir_permit          varchar(300);
alter table restaurants add column invoice_series      varchar(300);

alter table restaurants add constraint restaurants_vat_registration_valid
    check (vat_registration in ('VAT_REGISTERED', 'NON_VAT'));
-- The TIN is stored digits-only (9, or 12 with the branch suffix); formatting is a display concern, so one
-- canonical form is what the database can check. There is no check-digit rule: the BIR's 9+3 TIN publishes no
-- checksum, and inventing one would reject valid numbers.
alter table restaurants add constraint restaurants_tin_valid
    check (tin is null or tin ~ '^[0-9]{9}([0-9]{3})?$');
alter table restaurants add constraint restaurants_branch_code_valid
    check (branch_code is null or branch_code ~ '^[0-9]{3,5}$');

-- The registration in force when the order was priced, frozen with the money. Null means VAT_REGISTERED: every
-- snapshot written before this migration was priced VAT-inclusive, and no row is rewritten, so a receipt issued
-- after a restaurant switches to non-VAT still describes the sale as it was charged.
alter table calculation_snapshots add column vat_registration varchar(20);
-- NOT VALID first, then VALIDATE as a separate statement: the first takes a brief ACCESS EXCLUSIVE and does not
-- scan, the second scans under SHARE UPDATE EXCLUSIVE and blocks neither reads nor writes. The check is
-- null-permissive and the new column is null everywhere, so validation cannot fail.
alter table calculation_snapshots add constraint calculation_snapshots_vat_registration_valid
    check (vat_registration is null or vat_registration in ('VAT_REGISTERED', 'NON_VAT')) not valid;
alter table calculation_snapshots validate constraint calculation_snapshots_vat_registration_valid;

-- One counter row per restaurant. The issuer increments it with the same insert ... on conflict do update ...
-- returning upsert the order numbers already use, inside the issuing transaction: the statement both creates and
-- increments the row and holds its lock until the transaction ends, so concurrent issues of one restaurant are
-- serialized, never share a number, and a rollback returns the number. Gap-freedom is that behaviour, not a
-- convention. No backfill row is needed and different restaurants never touch each other's counter.
create table restaurant_receipt_counters (
    restaurant_id uuid        primary key references restaurants (id) on delete cascade,
    last_number   bigint      not null,
    updated_at    timestamptz not null default now(),
    constraint restaurant_receipt_counters_positive check (last_number > 0)
);

-- A receipt is a financial record: it is never deleted by a cascade. Both composite foreign keys below are NO
-- ACTION, as V5, V6 and order_refunds already are, so deleting a restaurant or an order that has a receipt is
-- refused, and a cross-tenant receipt is unrepresentable. The row is insert-only: there is no updated_at, because
-- "allocated once, immutable" is a database fact here rather than a convention.
--
-- registered_name is NOT NULL and the issuer supplies coalesce(restaurants.tax_registered_name, restaurants.name),
-- so a restaurant that has never opened the Tax and BIR card can still be issued a receipt. restaurants.name is
-- varchar(120) and not null, and registered_name is varchar(200), so the fallback always fits.
create table receipts (
    id                          uuid         primary key,
    restaurant_id               uuid         not null references restaurants (id),
    order_id                    uuid         not null,
    -- NOT NULL: the issuer refuses to issue without a CHARGE snapshot, so a receipt without one cannot exist.
    calculation_snapshot_id     uuid         not null,
    sequence_number             bigint       not null,
    receipt_number              varchar(20)  not null,
    issued_at                   timestamptz  not null default now(),
    official                    boolean      not null,
    vat_registration            varchar(20)  not null,
    registered_name             varchar(200) not null,
    trade_name                  varchar(120) not null,
    tin                         varchar(12),
    business_address            varchar(300),
    branch_code                 varchar(5),
    bir_permit                  varchar(300),
    invoice_series              varchar(300),
    payment_method              varchar(20),
    gross_centavos              bigint       not null,
    merchant_discount_centavos  bigint       not null,
    vatable_sales_centavos      bigint       not null,
    vat_amount_centavos         bigint       not null,
    vat_exempt_sales_centavos   bigint       not null,
    zero_rated_sales_centavos   bigint       not null,
    non_vat_sales_centavos      bigint       not null,
    statutory_discount_centavos bigint       not null,
    total_due_centavos          bigint       not null,
    constraint receipts_restaurant_id_id_key unique (restaurant_id, id),
    -- One receipt per order: two concurrent first reads race on this key, and the loser re-reads the winner's row.
    constraint receipts_order_key unique (restaurant_id, order_id),
    constraint receipts_sequence_key unique (restaurant_id, sequence_number),
    constraint receipts_number_key unique (restaurant_id, receipt_number),
    constraint receipts_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint receipts_snapshot_fk foreign key (restaurant_id, calculation_snapshot_id)
        references calculation_snapshots (restaurant_id, id),
    constraint receipts_payment_method_valid check (
        payment_method is null or payment_method in ('card', 'gcash', 'paymaya', 'qrph')),
    constraint receipts_vat_registration_valid check (vat_registration in ('VAT_REGISTERED', 'NON_VAT')),
    constraint receipts_amounts_non_negative check (
        gross_centavos >= 0 and merchant_discount_centavos >= 0 and vatable_sales_centavos >= 0
        and vat_amount_centavos >= 0 and vat_exempt_sales_centavos >= 0 and zero_rated_sales_centavos >= 0
        and non_vat_sales_centavos >= 0 and statutory_discount_centavos >= 0 and total_due_centavos >= 0),
    -- The amount block reconciles to what was charged. It is an identity of the frozen calculation, not an
    -- approximation, so it is stated where a future writer that computes the amounts another way cannot bypass it.
    constraint receipts_amounts_reconcile check (
        total_due_centavos = vatable_sales_centavos + vat_amount_centavos + vat_exempt_sales_centavos
            + zero_rated_sales_centavos + non_vat_sales_centavos - statutory_discount_centavos),
    -- Non-VAT and the VAT classes are mutually exclusive: a structural property of the document, not formatting.
    constraint receipts_non_vat_exclusive check (
        (vat_registration = 'NON_VAT'
             and vatable_sales_centavos = 0 and vat_amount_centavos = 0
             and vat_exempt_sales_centavos = 0 and zero_rated_sales_centavos = 0)
        or (vat_registration = 'VAT_REGISTERED' and non_vat_sales_centavos = 0))
);
create index receipts_restaurant_issued_idx on receipts (restaurant_id, issued_at desc);

-- The print trail hangs off the receipt and cascades with it only, never with the tenant: the restaurant key is NO
-- ACTION like receipts, and the receipt key cascades because it is the audit of a row that itself cannot be
-- deleted. printed_by_name is denormalized at print time because the staff display name is the one render input
-- that is genuinely mutable, and a reprint must state who made the original.
create table receipt_prints (
    id              uuid         primary key,
    restaurant_id   uuid         not null references restaurants (id),
    receipt_id      uuid         not null,
    printed_by      uuid,
    printed_by_name varchar(120),
    reprint         boolean      not null,
    printed_at      timestamptz  not null default now(),
    constraint receipt_prints_restaurant_id_id_key unique (restaurant_id, id),
    constraint receipt_prints_receipt_fk foreign key (restaurant_id, receipt_id)
        references receipts (restaurant_id, id) on delete cascade,
    constraint receipt_prints_staff_fk foreign key (restaurant_id, printed_by)
        references staff_users (restaurant_id, id) on delete set null (printed_by)
);
create index receipt_prints_receipt_idx on receipt_prints (restaurant_id, receipt_id, printed_at desc);
