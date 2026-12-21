-- Configurable order routing by kitchen station: a station becomes a routing destination, a product may override
-- its category's station, and an order is worked as one ticket per destination its lines belong to.
--
-- Additive throughout: no column drop, no type change and no DELETE, so the step is re-runnable against a restored
-- backup and reversed by dropping the new table, the constraints and the columns.
--
-- Safety on an already-populated database: every added column is either nullable with no default or NOT NULL with a
-- constant default, which PostgreSQL 11+ records as metadata and which rewrites no row; each check is verified
-- against rows that all carry that default, so it cannot fail; the new table and its indexes are built empty; and
-- the products foreign key is added NOT VALID and validated as a separate statement (the V29 pattern), where the
-- NOT VALID add takes a brief ACCESS EXCLUSIVE and scans nothing while VALIDATE CONSTRAINT scans under SHARE UPDATE
-- EXCLUSIVE and blocks neither reads nor writes.
--
-- Backward compatibility: every existing station defaults to KITCHEN_BOARD and every historical order line to the
-- general kitchen ticket, which is where it actually went, so a deploy changes nothing until an administrator edits
-- a station.

-- 1. Where a station's work is acknowledged. KITCHEN_BOARD is today's behaviour: the station is only a grouping
--    label on the one kitchen board. SEPARATE_BOARD gives the station its own board with the same two-tap flow.
--    NO_TICKET means the line is ready the moment the order is released and appears on no board.
alter table kitchen_stations add column destination varchar(20) not null default 'KITCHEN_BOARD';
alter table kitchen_stations add constraint kitchen_stations_destination_valid
    check (destination in ('KITCHEN_BOARD', 'SEPARATE_BOARD', 'NO_TICKET'));

-- 2. A product may send its item somewhere else than its category. Two columns rather than one, because "inherit the
--    category" and "override to the general kitchen ticket" are different answers and a single nullable column
--    cannot say the second: station_override true with station_id null is the Milkshake-in-Beverages case.
alter table products add column station_override boolean not null default false;
alter table products add column station_id uuid;
alter table products add constraint products_station_override_pair
    check (station_id is null or station_override);
-- The composite key is what makes a product pointing at another restaurant's station impossible, mirroring
-- categories_station_fk. A soft-deleted station is still a row, so "live" stays the service's job.
alter table products add constraint products_station_fk
    foreign key (restaurant_id, station_id) references kitchen_stations (restaurant_id, id) not valid;
alter table products validate constraint products_station_fk;

-- 3. The routing snapshot, frozen on the line at checkout so a later configuration change never rewrites an order
--    already being cooked. station_id carries no foreign key on purpose: a station may be removed later and the
--    snapshot must survive it, and tenant safety comes from the resolution path, which reads only this
--    restaurant's stations.
alter table order_items add column destination varchar(20) not null default 'KITCHEN_BOARD';
alter table order_items add column station_id uuid;
alter table order_items add column station_name varchar(40);
alter table order_items add constraint order_items_destination_valid
    check (destination in ('KITCHEN_BOARD', 'SEPARATE_BOARD', 'NO_TICKET'));
alter table order_items add constraint order_items_separate_board_station
    check (destination <> 'SEPARATE_BOARD' or station_id is not null);

-- 4. One row per order per destination, with its own NEW -> PREPARING -> COMPLETED state. orders.status becomes the
--    aggregate of these rows. Mutable by design, which is why it is a table of its own and not more columns on the
--    immutable order_items. No version column: every ticket change bumps orders.version in the same transaction, so
--    the existing optimistic lock keeps serialising concurrent taps.
create table order_destination_tickets (
    id            uuid        primary key,
    restaurant_id uuid        not null references restaurants (id),
    order_id      uuid        not null,
    -- Null is the order's kitchen-board ticket: all of its KITCHEN_BOARD lines share one, whatever station they
    -- name, because that destination means today's behaviour.
    station_id    uuid,
    -- The station's name as it stood at checkout, so a reprint never shows a name the restaurant has since changed.
    station_name  varchar(40),
    status        varchar(20) not null,
    started_at    timestamptz,
    completed_at  timestamptz,
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now(),
    constraint order_destination_tickets_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint order_destination_tickets_status_valid check (status in (
        'NEW', 'PREPARING', 'COMPLETED', 'CANCELLED'))
);
-- "One ticket per destination per order" as a database fact rather than a service convention, which is what makes
-- opening tickets idempotent through ON CONFLICT DO NOTHING. NULLS NOT DISTINCT needs PostgreSQL 15+; we run 17.
create unique index order_destination_tickets_key
    on order_destination_tickets (restaurant_id, order_id, station_id) nulls not distinct;
create index order_destination_tickets_board_idx
    on order_destination_tickets (restaurant_id, station_id, status);

-- 5. Backfill, for in-flight orders only: a cook's board must look identical across the deploy, station filter
--    included, and those orders must complete with the one tap-pair they would have taken anyway. Completed,
--    cancelled and unpaid orders get nothing, because no path reads this table for them.
insert into order_destination_tickets (id, restaurant_id, order_id, station_id, station_name, status, started_at)
select gen_random_uuid(),
       o.restaurant_id,
       o.id,
       null,
       null,
       case when o.status = 'NEW' then 'NEW' else 'PREPARING' end,
       case when o.status = 'NEW' then null
            else (select min(e.occurred_at) from order_status_events e
                   where e.restaurant_id = o.restaurant_id and e.order_id = o.id and e.status = 'PREPARING')
       end
  from orders o
 where o.status in ('NEW', 'ACCEPTED', 'PREPARING', 'READY')
    on conflict (restaurant_id, order_id, station_id) do nothing;

-- The one UPDATE of this migration, and it targets order_items, whose immutability trigger fires BEFORE UPDATE.
-- The trigger protects the values the item was sold at (name, price, quantity); this writes a routing label those
-- rows never had and nothing else. Flyway runs as the owner inside a transaction, so no application statement slips
-- through the window. Leaving in-flight lines unlabelled was the alternative, and it would silently empty a station
-- filter on a live board.
alter table order_items disable trigger order_items_immutable;
update order_items oi
   set station_id = s.id,
       station_name = s.name
  from orders o, products p, categories c, kitchen_stations s
 where oi.restaurant_id = o.restaurant_id
   and oi.order_id = o.id
   and o.status in ('NEW', 'ACCEPTED', 'PREPARING', 'READY')
   and p.restaurant_id = oi.restaurant_id
   and p.id = oi.product_id
   and c.restaurant_id = p.restaurant_id
   and c.id = p.category_id
   and s.restaurant_id = c.restaurant_id
   and s.id = c.station_id
   and s.deleted_at is null
   and oi.station_id is null;
alter table order_items enable trigger order_items_immutable;
