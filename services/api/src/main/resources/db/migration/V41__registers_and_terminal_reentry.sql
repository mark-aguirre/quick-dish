-- Named registers, and the quick re-entry credential a terminal is unlocked with (recommendation #6 of the
-- cashier feature-gap audit, phase 1 of five in the cashier program).
--
-- What it adds: `registers`, the named drawer a shift and a printer belong to; `staff_terminal_credentials`, one
-- active PIN or badge digest per staff member with its failed-attempt counter and lockout; and
-- `shifts.register_id`, which names the drawer a trading period was opened on. The one-open-shift rule moves from
-- "one per restaurant" to "one per register", which is the same rule on a product that has one register.
--
-- What is backfilled, and why this migration departs from the house rule that nothing is backfilled: every earlier
-- migration in this repository rewrites no row, because the fact a new column states did not exist before it. This
-- one does, and the reason is that the fact already exists. `ShiftService` opens "the restaurant's one drawer"
-- (ShiftService.java:91) and `shifts_one_open_key` enforced exactly one open shift per restaurant, so every
-- restaurant genuinely has one drawer and every existing shift genuinely belongs to it. The migration therefore
-- inserts one register named 'Main register' per existing restaurant and points every existing shift at it, which
-- states what is already true rather than inventing an attribution. Leaving `register_id` null instead would have
-- been the usual "that was the truth about it" answer, but it is not available here: a null column cannot carry the
-- one-open-shift rule, because two null register ids are distinct in a unique index and a restaurant could then
-- hold two open drawers, which is a guarantee this migration must not weaken. No other table is rewritten: no
-- payment, receipt, refund, Z-read or audit row is touched.
--
-- Additive otherwise. No column is dropped, no type is changed and no row is deleted. It is reversed by dropping
-- the two new tables, the new column and its constraints, and restoring `shifts_one_open_key` over
-- `(restaurant_id) where status = 'OPEN'`, which is safe only while each restaurant holds at most one register.
--
-- Safety on an already-populated database:
--   * `registers` and `staff_terminal_credentials` are built empty, then `registers` receives one row per
--     restaurant -- a table with one row per tenant, so the insert is microseconds.
--   * `shifts.register_id` is added nullable, backfilled by a single UPDATE and only then set NOT NULL. The
--     UPDATE rewrites every shift row; `shifts` holds one row per drawer per trading period, which is tens of rows
--     per restaurant per month, so the ACCESS EXCLUSIVE lock the SET NOT NULL scan takes is held for
--     milliseconds. Splitting it into add-backfill-constrain rather than adding a NOT NULL column with a default
--     is what keeps the composite foreign key below verifiable: every row names a register that exists.
--   * The foreign key is added plainly rather than NOT VALID, for the same reason: the table is small and the
--     backfill immediately before it is what the scan confirms.
--   * The index swap drops a partial unique index and creates another over a strictly narrower key. Between the
--     two statements no open-shift rule is enforced, which is safe because Flyway runs with the API stopped and
--     production runs one API replica, so no running code can open a shift inside that window.
--
-- PHP money stays whole centavos as bigint; this migration adds no money column.

-- ----------------------------------------------------------------------------- 1. The named drawer

-- A register is a drawer with a name, not a device: the terminal, the printer and the person are all attached to
-- it elsewhere. `active` retires one without deleting it, because a retired register still names the shifts,
-- payments and Z-reads it took, and a deleted one would orphan them.
create table registers (
    id            uuid        primary key,
    restaurant_id uuid        not null references restaurants (id),
    name          varchar(60) not null,
    active        boolean     not null default true,
    created_at    timestamptz not null default now(),
    constraint registers_restaurant_id_id_key unique (restaurant_id, id),
    -- One name per restaurant, so "Register 2" on a report means exactly one drawer. Retired registers keep
    -- their name reserved on purpose: reusing it would make two different drawers read as one.
    constraint registers_name_key unique (restaurant_id, name),
    constraint registers_name_present check (char_length(btrim(name)) > 0),
    constraint registers_name_printable check (name !~ '[[:cntrl:]]')
);
-- The register chooser's own query: this restaurant's live drawers, by name.
create index registers_active_idx on registers (restaurant_id, name) where active;

-- --------------------------------------------------------- 2. The code a terminal is unlocked with

-- One active credential per staff member, holding a digest of the PIN or badge code and never the code itself, in
-- the same column shape `staff_users.password_hash` uses. It is quick re-entry for an already identified member,
-- not a second way to sign in: it widens no permission and names no role, which is why it carries neither.
--
-- `set_by` is who set it, which is not always its owner -- a manager may issue a cashier's first PIN -- and is
-- restricted rather than cascaded, so a trail of who issued a credential survives the member being removed. The
-- credential itself cascades with its owner: a removed member has no terminal to unlock.
create table staff_terminal_credentials (
    id              uuid         primary key,
    restaurant_id   uuid         not null references restaurants (id),
    staff_user_id   uuid         not null,
    code_digest     varchar(255) not null,
    failed_attempts integer      not null default 0,
    locked_until    timestamptz,
    set_by          uuid         not null,
    set_at          timestamptz  not null default now(),
    updated_at      timestamptz  not null default now(),
    constraint staff_terminal_credentials_restaurant_id_id_key unique (restaurant_id, id),
    -- One active digest per member. Setting a new PIN replaces this row rather than appending a second one, so
    -- "the member's code" is never two values at once.
    constraint staff_terminal_credentials_staff_key unique (restaurant_id, staff_user_id),
    constraint staff_terminal_credentials_staff_fk foreign key (restaurant_id, staff_user_id)
        references staff_users (restaurant_id, id) on delete cascade,
    constraint staff_terminal_credentials_set_by_fk foreign key (restaurant_id, set_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint staff_terminal_credentials_digest_present check (char_length(btrim(code_digest)) > 0),
    constraint staff_terminal_credentials_attempts_bounded check (failed_attempts between 0 and 1000)
);
-- What the unlock throttle reads: the credentials still inside a lockout window.
create index staff_terminal_credentials_locked_idx on staff_terminal_credentials (restaurant_id, locked_until)
    where locked_until is not null;

-- ------------------------------------------------- 3. Which drawer a trading period was opened on

alter table shifts add column register_id uuid;

-- The backfill this migration's header explains: one register per existing restaurant, named 'Main register',
-- and every existing shift pointed at its restaurant's one register.
insert into registers (id, restaurant_id, name, active, created_at)
select gen_random_uuid(), r.id, 'Main register', true, now()
from restaurants r;

update shifts s
set register_id = (select g.id from registers g where g.restaurant_id = s.restaurant_id)
where s.register_id is null;

alter table shifts alter column register_id set not null;
alter table shifts add constraint shifts_register_fk foreign key (restaurant_id, register_id)
    references registers (restaurant_id, id) on delete restrict;

-- At most one open shift per register, which on a one-register restaurant is the rule V36 wrote and on a
-- multi-register one is what lets two counters trade at once. The name is kept so the refusal
-- ShiftService logs ("refused by the one-open-shift key") still names the index that refused it.
drop index shifts_one_open_key;
create unique index shifts_one_open_key on shifts (restaurant_id, register_id) where status = 'OPEN';
-- One register's shifts, newest first: the per-register drawer history the shift screen reads.
create index shifts_register_idx on shifts (restaurant_id, register_id, opened_at desc);
