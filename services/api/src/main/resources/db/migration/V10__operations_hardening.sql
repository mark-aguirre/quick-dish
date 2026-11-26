-- Bounded, durable maintenance for product-image objects and cleanup indexes.
create table object_deletion_jobs (
    id uuid primary key,
    restaurant_id uuid not null,
    image_id uuid not null,
    object_key varchar(200) not null,
    attempt_count integer not null default 0,
    next_attempt_at timestamptz not null default now(),
    last_error_code varchar(80),
    created_at timestamptz not null default now(),
    constraint object_deletion_jobs_object_key_key unique (object_key),
    constraint object_deletion_jobs_attempt_non_negative check (attempt_count >= 0),
    constraint object_deletion_jobs_key_scope check (
        object_key like 'restaurants/' || restaurant_id::text || '/products/%')
);
create index object_deletion_jobs_due_idx on object_deletion_jobs (next_attempt_at, created_at);
create index product_images_unattached_cleanup_idx on product_images (created_at, restaurant_id, id);
create index staff_refresh_tokens_cleanup_idx on staff_refresh_tokens (expires_at, revoked_at);
