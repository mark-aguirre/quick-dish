-- Mixed tender: many payments against one order or one tab share, with the arithmetic held in one place
-- (recommendation #5 of the cashier feature-gap audit, phase 2 of five in the cashier program).
--
-- What it adds: `subject_settlements`, one row per thing that is owed money -- an order or a tab share -- holding
-- the amount frozen when the subject was created, how much of it has been settled so far, and the row lock that
-- serialises two cashiers tendering against the same bill. It also narrows the two partial unique indexes that
-- enforce "one payment per subject" so that they enforce "one *live* payment per subject" instead.
--
-- Why a table rather than a sum over `payments`: the ceiling has to be enforceable. `settled_centavos between 0
-- and amount_due_centavos` makes overpayment unrepresentable -- not refused by a service that could be raced, but
-- impossible to store -- and the row lock makes two concurrent partial tenders serialise on the subject rather
-- than on a count of rows that changes under them. The amount due is frozen on the row for the same reason a
-- receipt freezes its figures: re-deriving it from a menu that moved would let a bill change after a diner has
-- paid half of it.
--
-- What the index change makes possible, and what it still forbids. `V35` narrowed
-- `payments_restaurant_order_key` and `payments_restaurant_share_key` to
-- `status in ('CREATING', 'PENDING', 'PAID')`, which allows at most one paid payment per subject -- exactly the
-- rule mixed tender has to lift, because PHP 500 in cash plus PHP 300 on a card is two PAID rows against one
-- order. They are narrowed again to `status in ('CREATING', 'PENDING')`, so many PAID allocations per subject
-- become representable while at most one live provider session per subject is still enforced: a second hosted
-- checkout for the same bill while one is already open stays impossible, which is the invariant the expiry job,
-- the reconciliation job and the webhook settler all depend on. The ceiling that PAID rows used to imply is now
-- the CHECK above, which is a stronger statement than the index ever made.
--
-- Additive: no column is dropped, no type is changed and no row is inserted, updated or deleted. It is reversed by
-- dropping the new table and restoring the two indexes over the three-status predicate, which is safe only once no
-- subject holds more than one PAID payment.
--
-- Safety on an already-populated database:
--   * `subject_settlements` is built empty. No existing order or share gets a row here: this migration states no
--     fact about a bill that was already settled under the one-payment rule, and the services of the next phase
--     create a settlement row when a subject is created and read the payments of a subject that has none.
--   * The two index swaps drop a partial unique index and create another over a strictly wider accepted set, so
--     every stored payment satisfies the new index and the build rejects nothing. `create unique index` takes a
--     SHARE lock that blocks writes to `payments` for the duration of the build; on a restaurant-sized payments
--     table that is milliseconds, and Flyway runs with the API stopped in any case.
--   * Between each drop and its create, the one-live-payment rule is briefly unenforced. As in `V41`, production
--     runs one API replica with the API stopped while Flyway runs, so no running code sees the window.
--
-- Money is whole PHP centavos as bigint throughout.

-- --------------------------------------------------------- 1. What a subject owes, and what it has paid

create table subject_settlements (
    id                   uuid        primary key,
    restaurant_id        uuid        not null references restaurants (id),
    -- Exactly one of these two names the subject. A settlement that named both would be two bills, and one that
    -- named neither would be money owed by nobody.
    order_id             uuid,
    tab_share_id         uuid,
    -- Frozen when the subject was created, from the server's own calculation. Zero is a real answer: a fully
    -- discounted order owes nothing and is released with no payment at all.
    amount_due_centavos  bigint      not null,
    settled_centavos     bigint      not null default 0,
    status               varchar(12) not null,
    -- The optimistic-lock counter the application carries, beside the pessimistic row lock the ledger takes.
    version              bigint      not null default 0,
    created_at           timestamptz not null default now(),
    updated_at           timestamptz not null default now(),
    constraint subject_settlements_restaurant_id_id_key unique (restaurant_id, id),
    constraint subject_settlements_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id) on delete restrict,
    constraint subject_settlements_share_fk foreign key (restaurant_id, tab_share_id)
        references tab_shares (restaurant_id, id) on delete restrict,
    -- Exactly one subject, stated as a biconditional so neither "both" nor "neither" is storable.
    constraint subject_settlements_one_subject check ((order_id is not null) <> (tab_share_id is not null)),
    constraint subject_settlements_amount_bounded check (amount_due_centavos between 0 and 1000000000),
    -- The constraint this whole table exists for: a subject can never be settled for more than it owes, and never
    -- for a negative amount. Overpayment is not refused by a service, it is unrepresentable.
    constraint subject_settlements_settled_bounded check (settled_centavos between 0 and amount_due_centavos),
    constraint subject_settlements_status_valid check (status in ('OPEN', 'SETTLED')),
    -- Settled means paid in full, always. The two can never disagree, so no reader has to compare them to find
    -- out which one is true.
    constraint subject_settlements_status_consistent check (
        (status = 'SETTLED') = (settled_centavos = amount_due_centavos)),
    constraint subject_settlements_updated_after_created check (updated_at >= created_at)
);
-- One settlement per subject. Partial, because exactly one of the two columns is set on any row.
create unique index subject_settlements_order_key on subject_settlements (restaurant_id, order_id)
    where order_id is not null;
create unique index subject_settlements_share_key on subject_settlements (restaurant_id, tab_share_id)
    where tab_share_id is not null;
-- What the counter screen reads: the bills of this restaurant that still owe something.
create index subject_settlements_open_idx on subject_settlements (restaurant_id, updated_at desc)
    where status = 'OPEN';

-- ------------------------------------------------- 2. One live payment per subject, not one payment

drop index payments_restaurant_order_key;
create unique index payments_restaurant_order_key on payments (restaurant_id, order_id)
    where order_id is not null and status in ('CREATING', 'PENDING');
drop index payments_restaurant_share_key;
create unique index payments_restaurant_share_key on payments (restaurant_id, tab_share_id)
    where tab_share_id is not null and status in ('CREATING', 'PENDING');

-- What an allocation list and the receipt's tender block read: every payment of one subject, oldest first, PAID
-- rows included. The narrowed keys above no longer index them, and a receipt that prints its tenders has to find
-- them all.
create index payments_order_allocations_idx on payments (restaurant_id, order_id, created_at)
    where order_id is not null;
create index payments_share_allocations_idx on payments (restaurant_id, tab_share_id, created_at)
    where tab_share_id is not null;
