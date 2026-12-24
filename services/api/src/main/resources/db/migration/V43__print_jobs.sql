-- Direct thermal printing: which printer each register has, and what was actually sent to it (recommendation #4
-- of the cashier feature-gap audit, phase 3 of five in the cashier program).
--
-- What it adds: `register_printers`, the receipt printer and the optional kitchen printers paired to one register,
-- with the paper width and transport each was paired on; and `print_jobs`, the queue-and-outcome record of every
-- document this product asked a printer to produce.
--
-- Why the outcome is stored at all. `receipt_prints` (V28) already records that a receipt was printed, which is
-- the fact a reprint is counted against. It does not record that a print was *attempted* and failed, so today a
-- receipt that never left the printer looks exactly like one that was never asked for, and the cashier is the only
-- record that anything went wrong. A print job is the attempt: it carries its state, how many times it was tried
-- and the stable code of the last failure, so "the printer was offline for the 7pm rush" is a query rather than a
-- memory. The two tables stay separate and keep their existing order -- the print is recorded first, then printed,
-- so an unrecorded print never happened -- and a job points at the receipt it was raised for.
--
-- Additive: two new tables, built empty. No existing table is altered, no column is dropped, no type is changed and
-- no row is inserted, updated or deleted. Nothing is backfilled and nothing could be: this product has never
-- attempted a device print, so there is no outcome in any existing row to carry forward. It is reversed by
-- dropping the two tables.
--
-- Safety on an already-populated database: both tables are created empty with their constraints in place, so no
-- validation scan runs and no existing row is read. Every foreign key is composite and tenant-scoped, so a job can
-- only ever name a register, a receipt, an order, a station and a staff member of its own restaurant.
--
-- This migration adds no money column.

-- ------------------------------------------------------- 1. The printers paired to a register

-- A printer is a pairing, not a device record: the browser holds the WebSerial or WebUSB handle, and this row
-- holds what the pairing means -- which register it belongs to, whether it prints receipts or kitchen tickets,
-- how wide its paper is and, for a kitchen printer, which station's tickets it takes. `device_label` is the name
-- a person reads on the settings screen ("Counter 1 - Epson"), never a serial number or a device path.
create table register_printers (
    id            uuid        primary key,
    restaurant_id uuid        not null references restaurants (id),
    register_id   uuid        not null,
    role          varchar(10) not null,
    paper         varchar(4)  not null,
    transport     varchar(10) not null,
    -- Only a kitchen printer names a station, and it may still name none: a single kitchen printer takes every
    -- station's tickets, which is what a restaurant with one pass does.
    station_id    uuid,
    device_label  varchar(60) not null,
    active        boolean     not null default true,
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now(),
    constraint register_printers_restaurant_id_id_key unique (restaurant_id, id),
    constraint register_printers_register_fk foreign key (restaurant_id, register_id)
        references registers (restaurant_id, id) on delete restrict,
    constraint register_printers_station_fk foreign key (restaurant_id, station_id)
        references kitchen_stations (restaurant_id, id) on delete restrict,
    constraint register_printers_role_valid check (role in ('RECEIPT', 'KITCHEN')),
    constraint register_printers_paper_valid check (paper in ('58MM', '80MM')),
    -- WEBSERIAL and WEBUSB are the device transports; BROWSER is the hidden-iframe window.print() fallback the
    -- kitchen board already uses, declared here so a register that has no paired device is still configurable.
    constraint register_printers_transport_valid check (transport in ('WEBSERIAL', 'WEBUSB', 'BROWSER')),
    constraint register_printers_station_only_kitchen check (role = 'KITCHEN' or station_id is null),
    constraint register_printers_label_present check (char_length(btrim(device_label)) > 0),
    constraint register_printers_label_printable check (device_label !~ '[[:cntrl:]]'),
    constraint register_printers_updated_after_created check (updated_at >= created_at)
);
-- One live receipt printer per register: a sale cannot print its receipt on two devices at once.
create unique index register_printers_receipt_key on register_printers (restaurant_id, register_id)
    where role = 'RECEIPT' and active;
-- One live kitchen printer per register per station, counting "every station" as its own slot. Two rows with a
-- null station are the same slot, which `coalesce` is what states: nulls would otherwise be distinct and a
-- register could hold two catch-all kitchen printers.
create unique index register_printers_kitchen_key on register_printers
    (restaurant_id, register_id, coalesce(station_id, '00000000-0000-0000-0000-000000000000'::uuid))
    where role = 'KITCHEN' and active;
-- The settings screen's own query: one register's live printers.
create index register_printers_register_idx on register_printers (restaurant_id, register_id) where active;

-- --------------------------------------------------------------- 2. What was sent to a printer

-- One attempt to produce one document. `QUEUED` is accepted and not yet reported on, `PRINTED` is the browser
-- confirming the bytes went out, `FAILED` is a device that answered an error, and `OFFLINE` is a register with no
-- reachable printer at all -- which is a different fact from a failure, because the job is still printable once
-- the device returns.
create table print_jobs (
    id                uuid        primary key,
    restaurant_id     uuid        not null references restaurants (id),
    register_id       uuid        not null,
    -- The receipt a RECEIPT job prints, and the order a KITCHEN_TICKET job prints. Exactly one is required by
    -- kind, which the check below states.
    receipt_id        uuid,
    order_id          uuid,
    kind              varchar(16) not null,
    state             varchar(8)  not null,
    attempts          integer     not null default 0,
    -- A stable code such as DEVICE_NOT_FOUND or WRITE_TIMEOUT; never a device message and never a document.
    last_error_code   varchar(40),
    requested_by      uuid        not null,
    client_request_id uuid        not null,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    constraint print_jobs_restaurant_id_id_key unique (restaurant_id, id),
    -- A double-tapped Print replays the job it already queued rather than queueing a second one.
    constraint print_jobs_client_request_key unique (restaurant_id, client_request_id),
    constraint print_jobs_register_fk foreign key (restaurant_id, register_id)
        references registers (restaurant_id, id) on delete restrict,
    constraint print_jobs_receipt_fk foreign key (restaurant_id, receipt_id)
        references receipts (restaurant_id, id) on delete restrict,
    constraint print_jobs_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id) on delete restrict,
    constraint print_jobs_requested_by_fk foreign key (restaurant_id, requested_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint print_jobs_kind_valid check (kind in ('RECEIPT', 'KITCHEN_TICKET')),
    constraint print_jobs_state_valid check (state in ('QUEUED', 'PRINTED', 'FAILED', 'OFFLINE')),
    -- A receipt job names a receipt and a ticket job names an order, so no job can be raised with nothing to
    -- print or with two different documents in it.
    constraint print_jobs_subject_matches_kind check (
        (kind = 'RECEIPT') = (receipt_id is not null) and (kind = 'KITCHEN_TICKET') = (order_id is not null)),
    constraint print_jobs_attempts_bounded check (attempts between 0 and 1000),
    -- Only a failed job carries a code, and every failed job carries one.
    constraint print_jobs_error_matches_state check ((state = 'FAILED') = (last_error_code is not null)),
    constraint print_jobs_updated_after_created check (updated_at >= created_at)
);
-- What the printing panel reads: one register's jobs still waiting or needing a retry.
create index print_jobs_pending_idx on print_jobs (restaurant_id, register_id, created_at)
    where state in ('QUEUED', 'FAILED', 'OFFLINE');
-- The print history of one receipt, beside its receipt_prints rows.
create index print_jobs_receipt_idx on print_jobs (restaurant_id, receipt_id, created_at desc)
    where receipt_id is not null;
-- The print history of one order's kitchen tickets.
create index print_jobs_order_idx on print_jobs (restaurant_id, order_id, created_at desc)
    where order_id is not null;
