-- Restaurant-defined kitchen stations and the category assignment that routes a ticket to one (roadmap item 5).
-- Additive only: one new table, two new indexes and one nullable column on categories. No INSERT, no UPDATE, no
-- DELETE, no column drop and no type change, so every existing restaurant, category, order and ticket is untouched
-- and the step is re-runnable against a restored backup. It is reversed by dropping the constraint, the column and
-- the table.
--
-- Safety on an already-populated database: the table and its indexes are built empty; the column is nullable with
-- no default, which is metadata only and rewrites nothing; and the foreign key is added NOT VALID and validated as
-- a separate statement, because the NOT VALID add takes a brief ACCESS EXCLUSIVE and scans nothing while VALIDATE
-- CONSTRAINT scans under SHARE UPDATE EXCLUSIVE and blocks neither reads nor writes. Every existing row is null,
-- which a foreign key permits, so validation cannot fail.
--
-- The default station is null, not a seeded row: a restaurant that never adds a station writes nothing here, every
-- existing category keeps its meaning, and an unassigned category prints on the one default kitchen ticket, which
-- is exactly today's behaviour.
create table kitchen_stations (
    id               uuid        primary key,
    restaurant_id    uuid        not null references restaurants (id) on delete cascade,
    name             varchar(40) not null,
    display_position integer     not null,
    deleted_at       timestamptz,
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    -- What categories_station_fk points at, so a cross-tenant assignment is unrepresentable.
    constraint kitchen_stations_restaurant_id_id_key unique (restaurant_id, id),
    constraint kitchen_stations_name_not_blank check (char_length(btrim(name)) > 0),
    constraint kitchen_stations_position_valid check (display_position between 0 and 10000)
);
-- Unique per restaurant ignoring case and surrounding spaces, and only among live stations: a removed station's
-- name is free again.
create unique index kitchen_stations_name_key
    on kitchen_stations (restaurant_id, lower(btrim(name))) where deleted_at is null;
create index kitchen_stations_order_idx
    on kitchen_stations (restaurant_id, display_position, created_at, id) where deleted_at is null;

-- Null means the restaurant's default station; no row is written for any existing tenant.
alter table categories add column station_id uuid;
-- The composite key is what makes a category pointing at another restaurant's station impossible. A soft-deleted
-- station is still a row, so "live" is the service's and the read path's job, not this constraint's.
alter table categories add constraint categories_station_fk
    foreign key (restaurant_id, station_id) references kitchen_stations (restaurant_id, id) not valid;
alter table categories validate constraint categories_station_fk;
