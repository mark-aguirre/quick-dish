-- Chair-specific ordering identities.
-- Existing table QR material is copied to Chair 01 with chair id = table id. Scene tokens are sealed with
-- associated data containing that id, so keeping the id preserves every already printed QR without decrypting it.
create table dining_chairs (
    id                      uuid primary key,
    restaurant_id           uuid         not null references restaurants (id),
    table_id                uuid         not null,
    label                   varchar(40)  not null,
    display_order           integer      not null,
    ordering_enabled        boolean      not null default true,
    internal_note           varchar(500),
    archived_at             timestamptz,
    scene_token_hash        bytea        not null,
    scene_token_key_version integer      not null,
    scene_token_nonce       bytea        not null,
    scene_token_ciphertext  bytea        not null,
    scene_token_issued_at   timestamptz  not null default now(),
    scene_token_expires_at  timestamptz,
    created_at              timestamptz  not null default now(),
    updated_at              timestamptz  not null default now(),
    constraint dining_chairs_restaurant_table_id_key unique (restaurant_id, table_id, id),
    constraint dining_chairs_table_fk foreign key (restaurant_id, table_id)
        references dining_tables (restaurant_id, id),
    constraint dining_chairs_label_valid check (
        label = btrim(label) and char_length(label) between 1 and 40 and label !~ '[[:cntrl:]]'),
    constraint dining_chairs_display_order_valid check (display_order >= 0),
    constraint dining_chairs_internal_note_valid check (
        internal_note is null or (internal_note = btrim(internal_note) and char_length(internal_note) between 1 and 500
            and internal_note !~ '[[:cntrl:]]')),
    constraint dining_chairs_scene_token_hash_length check (octet_length(scene_token_hash) = 32),
    constraint dining_chairs_scene_token_key_version_positive check (scene_token_key_version > 0),
    constraint dining_chairs_scene_token_nonce_length check (octet_length(scene_token_nonce) = 12),
    constraint dining_chairs_scene_token_expiry_after_issue check (
        scene_token_expires_at is null or scene_token_expires_at > scene_token_issued_at)
);

create unique index dining_chairs_table_label_key
    on dining_chairs (restaurant_id, table_id, lower(label));
create unique index dining_chairs_scene_token_hash_key
    on dining_chairs (scene_token_hash);
create index dining_chairs_table_order_idx
    on dining_chairs (restaurant_id, table_id, archived_at, display_order, id);

insert into dining_chairs (
    id, restaurant_id, table_id, label, display_order, ordering_enabled,
    scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext,
    scene_token_issued_at, scene_token_expires_at, created_at, updated_at)
select id, restaurant_id, id, 'Chair 01', 0, active,
       scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext,
       scene_token_issued_at, scene_token_expires_at, created_at, updated_at
from dining_tables;

-- Keep the legacy columns nullable for one compatibility release. New tables no longer write them; all live token
-- operations use dining_chairs. Retaining the columns avoids breaking older fixture/import tooling while the migration
-- is rolling out, and a later cleanup migration can remove them once no previous application version is supported.
alter table dining_tables alter column scene_token_hash drop not null;
alter table dining_tables alter column scene_token_key_version drop not null;
alter table dining_tables alter column scene_token_nonce drop not null;
alter table dining_tables alter column scene_token_ciphertext drop not null;
alter table dining_tables alter column scene_token_issued_at drop not null;

-- Null/null means an order predates chair-specific ordering. New application writes always provide both fields.
alter table orders add column chair_id uuid;
alter table orders add column chair_label varchar(40);
alter table orders add constraint orders_chair_snapshot_pair check (
    (chair_id is null and chair_label is null)
    or (chair_id is not null and chair_label is not null));
alter table orders add constraint orders_chair_label_valid check (
    chair_label is null
    or (chair_label = btrim(chair_label) and char_length(chair_label) between 1 and 40
        and chair_label !~ '[[:cntrl:]]'));
alter table orders add constraint orders_chair_fk foreign key (restaurant_id, table_id, chair_id)
    references dining_chairs (restaurant_id, table_id, id);
create index orders_restaurant_chair_status_idx
    on orders (restaurant_id, chair_id, status, created_at) where chair_id is not null;
