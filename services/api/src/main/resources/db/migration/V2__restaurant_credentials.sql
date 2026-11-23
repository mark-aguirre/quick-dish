-- Operator provisioning and encrypted per-restaurant payment credentials.

-- Defence in depth for the application's email rules: stored staff emails are printable ASCII
-- only (no whitespace, control or invisible characters). Nothing has shipped, so no data to repair.
alter table staff_users
    add constraint staff_users_email_printable check (email ~ '^[!-~]+$');

-- PayMongo credentials per restaurant and environment. Secrets are AES-256-GCM ciphertext with a
-- 96-bit nonce and the master key version that produced them. The associated data (purpose,
-- restaurant, environment) is not stored; it is recomputed on read, so a ciphertext copied to another
-- row, restaurant or environment cannot be decrypted.
create table restaurant_payment_credentials (
    id                                uuid primary key,
    restaurant_id                     uuid         not null references restaurants (id) on delete cascade,
    environment                       varchar(4)   not null,
    secret_key_ciphertext             bytea        not null,
    secret_key_nonce                  bytea        not null,
    secret_key_master_key_version     smallint     not null,
    webhook_endpoint_id               varchar(64)  not null,
    webhook_secret_ciphertext         bytea        not null,
    webhook_secret_nonce              bytea        not null,
    webhook_secret_master_key_version smallint     not null,
    enabled_methods                   text[]       not null,
    created_at                        timestamptz  not null default now(),
    updated_at                        timestamptz  not null default now(),
    constraint restaurant_payment_credentials_restaurant_id_id_key unique (restaurant_id, id),
    -- TEST and LIVE are independent rows; one row per restaurant and environment.
    constraint restaurant_payment_credentials_environment_key unique (restaurant_id, environment),
    constraint restaurant_payment_credentials_environment_valid check (environment in ('TEST', 'LIVE')),
    constraint restaurant_payment_credentials_methods_valid check (
        cardinality(enabled_methods) > 0
        and enabled_methods <@ array['card', 'gcash', 'paymaya', 'qrph']::text[]),
    constraint restaurant_payment_credentials_secret_nonce_length check (octet_length(secret_key_nonce) = 12),
    constraint restaurant_payment_credentials_webhook_nonce_length check (octet_length(webhook_secret_nonce) = 12),
    constraint restaurant_payment_credentials_secret_ciphertext_length check (
        octet_length(secret_key_ciphertext) >= 16),
    constraint restaurant_payment_credentials_webhook_ciphertext_length check (
        octet_length(webhook_secret_ciphertext) >= 16),
    constraint restaurant_payment_credentials_versions_positive check (
        secret_key_master_key_version > 0 and webhook_secret_master_key_version > 0),
    constraint restaurant_payment_credentials_endpoint_not_blank check (char_length(btrim(webhook_endpoint_id)) > 0)
);

-- Operator-level idempotency ledger for restaurant provisioning (not tenant data: it exists before
-- the tenant does). The request fingerprint holds only non-secret, normalized fields; the password
-- is compared against the created admin's Argon2id hash and is never stored here.
create table restaurant_provisioning_requests (
    idempotency_key     varchar(128) primary key,
    request_fingerprint char(64)     not null,
    restaurant_id       uuid references restaurants (id) on delete cascade,
    created_at          timestamptz  not null default now(),
    constraint restaurant_provisioning_requests_restaurant_key unique (restaurant_id)
);
