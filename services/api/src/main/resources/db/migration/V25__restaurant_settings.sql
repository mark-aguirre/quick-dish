-- Restaurant self-service settings (roadmap item 1). The scalar settings live on the tenant row because the
-- ordering path already reads and share-locks it; opening hours are a list, so they get their own tenant-owned
-- table. Everything here is additive and nullable or defaulted, so an existing populated database keeps working:
-- every restaurant stays open for orders, with no logo, no published hours, and the payment methods its PayMongo
-- credentials already enable.
--
-- Safety on populated data: the one not-null column carries a default, which Postgres 11+ stores in the catalogue
-- (no table rewrite); the four nullable columns are metadata only; each check and the foreign key validate the
-- existing rows, which are all trivially conforming (accepting_orders true, both pause fields null,
-- enabled_payment_methods null, logo_image_id null). restaurants holds one row per tenant, so every lock below is
-- held for microseconds. NOT VALID plus a later VALIDATE CONSTRAINT would be the right tool at a million rows and
-- is unnecessary here.
alter table restaurants add column accepting_orders    boolean not null default true;
alter table restaurants add column ordering_paused_at  timestamptz;
alter table restaurants add column ordering_pause_note varchar(140);
alter table restaurants add column logo_image_id       uuid;
alter table restaurants add column enabled_payment_methods text[];

alter table restaurants add constraint restaurants_pause_state_consistent check (
    (accepting_orders and ordering_paused_at is null and ordering_pause_note is null)
    or (not accepting_orders and ordering_paused_at is not null));
alter table restaurants add constraint restaurants_pause_note_not_blank check (
    ordering_pause_note is null or char_length(btrim(ordering_pause_note)) > 0);
alter table restaurants add constraint restaurants_payment_methods_valid check (
    enabled_payment_methods is null
    or (cardinality(enabled_payment_methods) > 0
        and enabled_payment_methods <@ array['card', 'gcash', 'paymaya', 'qrph']::text[]));
-- The logo can only be an image this same restaurant uploaded: the composite reference makes a cross-tenant logo
-- unrepresentable, exactly as products.image_id does. Releasing an image clears the logo instead of failing.
alter table restaurants add constraint restaurants_logo_image_fk
    foreign key (id, logo_image_id) references product_images (restaurant_id, id)
    on delete set null (logo_image_id);

create table restaurant_opening_hours (
    id            uuid primary key,
    restaurant_id uuid        not null references restaurants (id) on delete cascade,
    day_of_week   smallint    not null,
    opens_minute  smallint    not null,
    closes_minute smallint    not null,
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now(),
    constraint restaurant_opening_hours_restaurant_id_id_key unique (restaurant_id, id),
    -- One window may not start twice on the same day; the service also forbids overlap and more than two a day.
    constraint restaurant_opening_hours_day_start_key unique (restaurant_id, day_of_week, opens_minute),
    constraint restaurant_opening_hours_day_valid check (day_of_week between 1 and 7),
    constraint restaurant_opening_hours_opens_valid check (opens_minute between 0 and 1439),
    -- 1440 is midnight at the end of the day; no row crosses midnight.
    constraint restaurant_opening_hours_closes_valid check (closes_minute between 1 and 1440),
    constraint restaurant_opening_hours_order_valid check (closes_minute > opens_minute)
);
create index restaurant_opening_hours_lookup_idx
    on restaurant_opening_hours (restaurant_id, day_of_week, opens_minute);
