-- The Data Privacy Act (RA 10173) program: the privacy notice, the consent record, the retention policy and its
-- purge, the data-subject request register and the correction annotation (gap #6 of the restaurant-standards
-- audit, phase 4 of four, and the last).
--
-- What it adds: the restaurant's own privacy configuration (notice state, DPO contact, NPC registration number,
-- three retention periods and the consent cutoff), the four columns a claim needs to record that its evidence was
-- destroyed, corrected or annotated, and four tables this feature owns -- the consent given with each claim, the
-- request register, the claims a request is about, and the corrections recorded against a claim.
--
-- Additive except for two statements that are not: enforce_statutory_claim_transition is replaced, because V15's
-- trigger refuses every change to a terminal claim and both of this phase's write paths are therefore impossible
-- at the database; and audit_events_actor_roles_valid is widened, because a scheduled purge writes an audit row
-- that held no roles at all. Both replacements accept a superset of what they accepted before. No INSERT, no
-- UPDATE, no DELETE, no column drop, no type change and no index rebuild, so every existing restaurant, staff
-- user, order, payment, claim, snapshot, receipt and refund keeps the row it has. It is reversed by dropping the
-- new tables, columns, constraints, indexes and trigger functions, restoring V15's trigger body and restoring the
-- role check over cardinality(actor_roles) > 0.
--
-- The one thing this migration is for, in a sentence: a purge destroys the identity and keeps the transaction.
-- The six evidence columns of statutory_claims go null and evidence_purged_at is stamped; claim_type, id_type,
-- id_reference_masked, status, decided_by, decided_at and every calculation_snapshots row stay untouched for
-- ever, because they are the register a BIR examiner reads to test a claimed deduction. Nothing here deletes or
-- rewrites a receipt, a payment, a refund, an order, a calculation snapshot or an audit row, and no table in this
-- file can reach one.
--
-- Safety on an already-populated database:
--   * Of the four defaulted non-null columns on restaurants, three carry constant defaults and the fourth,
--     consent_required_from, defaults to now() + interval '7 days', which is stable rather than volatile. All four
--     are therefore evaluated once and stored as the catalogue's missing value, with no table rewrite, exactly as
--     V36 did for cash_shift_enforced_from. Seven days is the grace the consent gate needs: the three claim
--     request bodies declare additionalProperties false, so neither deploy order avoids a broken window, and a 400
--     in the middle of a senior citizen's checkout is the one failure this phase must not cause.
--   * Every other new column is nullable and null on every existing row, so every new check passes trivially.
--   * Dropping NOT NULL from six statutory_claims columns is a catalogue change that rewrites nothing. The six
--     rewritten length checks are strictly more permissive than the ones they replace, so the validation scan
--     refuses nothing; each is added NOT VALID and validated in a second statement (V28's precedent), because that
--     table grows with sales. The same for the widened check on audit_events, which grows with use.
--   * The checks on restaurants are added plainly: that table holds one row per tenant, so the scan is
--     microseconds.
--   * Replacing a trigger function takes no table lock, and the four new tables are created empty.
--   * Production runs one API replica with Flyway run while the API is stopped, so no running code sees a
--     half-applied state.
--
-- What is deliberately not backfilled: existing claims get evidence_purged_at = null, which is the truth, and no
-- claim_consents row at all, which is also the truth -- nobody was asked. consent_required_from is what separates
-- those claims from a bug, and the settings screen reports how many there are so the restaurant can see the size
-- of its pre-program history. No notice is published on anyone's behalf: publishing is an administrator's act and
-- inventing it would misstate what a diner was shown.

-- ------------------------------------------------------------------- 1. The restaurant's privacy configuration
-- The notice text itself is shipped and versioned in code, so what a restaurant stores is which version it
-- publishes, the controller contact the notice interpolates, and the periods its retention policy runs on. The
-- periods are bounded here as well as in the service because a statutory minimum should not be enforceable and
-- editable by the same person: a direct "update restaurants set claim_evidence_retention_days = 30" walks past a
-- settings screen and does not walk past this.
alter table restaurants
    add column privacy_notice_version      varchar(40),
    add column privacy_notice_published_at timestamptz,
    add column privacy_notice_published_by uuid,
    add column dpo_name                    varchar(120),
    add column dpo_email                   varchar(254),
    add column dpo_phone                   varchar(32),
    add column npc_registration_number     varchar(60),
    add column claim_evidence_retention_days integer not null default 1825,
    add column staff_change_retention_days   integer not null default 1095,
    add column dsr_record_retention_days     integer not null default 1095,
    add column consent_required_from         timestamptz not null default (now() + interval '7 days');

-- 1216 days is the floor rather than three years. Retention is counted from the end of the Manila calendar year
-- the claim was submitted in, and the NIRC section 203 assessment window on that taxable year closes on 15 April
-- of year + 4; 1 January of year + 1 to that date is at most 1201 days, so 1095 would destroy evidence the BIR
-- can still ask for and 1216 clears it in every year. The ceiling of ten years is the longest preservation period
-- Philippine tax regulation asks for.
alter table restaurants
    add constraint restaurants_claim_evidence_retention_valid
        check (claim_evidence_retention_days between 1216 and 3650),
    add constraint restaurants_staff_change_retention_valid
        check (staff_change_retention_days between 365 and 3650),
    add constraint restaurants_dsr_record_retention_valid
        check (dsr_record_retention_days between 365 and 3650),
    -- Same normalisation staff_users.email has carried since V1, so one rule covers every address this product
    -- stores and the notice can never publish an unreachable contact that only looks like one.
    add constraint restaurants_dpo_email_normalized check (
        dpo_email is null or (dpo_email = lower(btrim(dpo_email)) and position('@' in dpo_email) > 1)),
    add constraint restaurants_privacy_text_printable check (
        (dpo_name is null or dpo_name !~ '[[:cntrl:]]')
        and (dpo_phone is null or dpo_phone !~ '[[:cntrl:]]')
        and (npc_registration_number is null or npc_registration_number !~ '[[:cntrl:]]')),
    -- A version a build can reproduce, so the version a consent row names can always be rendered again.
    add constraint restaurants_privacy_notice_version_valid check (
        privacy_notice_version is null or privacy_notice_version ~ '^[A-Z0-9_.]+$'),
    -- Published is one fact, not three: a version with no instant, or an instant with no publisher, would leave
    -- the console unable to say who published what.
    add constraint restaurants_privacy_notice_published_together check (
        (privacy_notice_version is null) = (privacy_notice_published_at is null)
        and (privacy_notice_version is null) = (privacy_notice_published_by is null));

-- Composite, so a restaurant can never name another tenant's administrator as its publisher. Deliberately NO
-- ACTION rather than RESTRICT: staff_users cascades from restaurants, and a RESTRICT here would be checked in the
-- middle of that cascade and refuse a deletion the end of the statement makes lawful.
alter table restaurants
    add constraint restaurants_privacy_notice_published_by_fk
        foreign key (id, privacy_notice_published_by) references staff_users (restaurant_id, id);

-- ----------------------------------------------------------------- 2. What a claim records about its evidence
-- The claim row is the BIR register, so nothing is removed from it. These four columns state what happened to the
-- two encrypted columns that are not register data: the name and the full identification number, which were
-- collected to check a card at the counter and serve no purpose once the assessment window has closed.
alter table statutory_claims
    add column evidence_purged_at    timestamptz,
    add column evidence_purge_reason varchar(24),
    add column evidence_corrected_at timestamptz,
    add column evidence_annotated_at timestamptz;

alter table statutory_claims alter column customer_name_key_version drop not null;
alter table statutory_claims alter column customer_name_nonce drop not null;
alter table statutory_claims alter column customer_name_ciphertext drop not null;
alter table statutory_claims alter column id_reference_key_version drop not null;
alter table statutory_claims alter column id_reference_nonce drop not null;
alter table statutory_claims alter column id_reference_ciphertext drop not null;

-- The six length checks of V15 said "this is sealed correctly". They now have to say "this is sealed correctly or
-- it is gone", which is strictly more permissive, so the validation scan refuses nothing.
alter table statutory_claims drop constraint statutory_claims_name_key_positive;
alter table statutory_claims drop constraint statutory_claims_name_nonce_length;
alter table statutory_claims drop constraint statutory_claims_name_ciphertext_present;
alter table statutory_claims drop constraint statutory_claims_id_key_positive;
alter table statutory_claims drop constraint statutory_claims_id_nonce_length;
alter table statutory_claims drop constraint statutory_claims_id_ciphertext_present;
alter table statutory_claims add constraint statutory_claims_name_key_positive check (
    customer_name_key_version is null or customer_name_key_version > 0) not valid;
alter table statutory_claims add constraint statutory_claims_name_nonce_length check (
    customer_name_nonce is null or octet_length(customer_name_nonce) = 12) not valid;
alter table statutory_claims add constraint statutory_claims_name_ciphertext_present check (
    customer_name_ciphertext is null or octet_length(customer_name_ciphertext) >= 17) not valid;
alter table statutory_claims add constraint statutory_claims_id_key_positive check (
    id_reference_key_version is null or id_reference_key_version > 0) not valid;
alter table statutory_claims add constraint statutory_claims_id_nonce_length check (
    id_reference_nonce is null or octet_length(id_reference_nonce) = 12) not valid;
alter table statutory_claims add constraint statutory_claims_id_ciphertext_present check (
    id_reference_ciphertext is null or octet_length(id_reference_ciphertext) >= 17) not valid;

-- A half-purged claim is a decryptable name with no identification number beside it, which is the worst of both
-- states: still personal data, no longer evidence. All six go together or none does, and a purge always says why.
alter table statutory_claims add constraint statutory_claims_purge_reason_valid check (
    evidence_purge_reason is null
    or evidence_purge_reason in ('RETENTION', 'REQUEST', 'CONSENT_WITHDRAWN')) not valid;
alter table statutory_claims add constraint statutory_claims_evidence_purge_shape check (
    (evidence_purged_at is null
        and evidence_purge_reason is null
        and customer_name_key_version is not null
        and customer_name_nonce is not null
        and customer_name_ciphertext is not null
        and id_reference_key_version is not null
        and id_reference_nonce is not null
        and id_reference_ciphertext is not null)
    or (evidence_purged_at is not null
        and evidence_purge_reason is not null
        and customer_name_key_version is null
        and customer_name_nonce is null
        and customer_name_ciphertext is null
        and id_reference_key_version is null
        and id_reference_nonce is null
        and id_reference_ciphertext is null)) not valid;
alter table statutory_claims add constraint statutory_claims_evidence_stamps_after_submission check (
    (evidence_purged_at is null or evidence_purged_at >= submitted_at)
    and (evidence_corrected_at is null or evidence_corrected_at >= submitted_at)
    and (evidence_annotated_at is null or evidence_annotated_at >= submitted_at)) not valid;

alter table statutory_claims validate constraint statutory_claims_name_key_positive;
alter table statutory_claims validate constraint statutory_claims_name_nonce_length;
alter table statutory_claims validate constraint statutory_claims_name_ciphertext_present;
alter table statutory_claims validate constraint statutory_claims_id_key_positive;
alter table statutory_claims validate constraint statutory_claims_id_nonce_length;
alter table statutory_claims validate constraint statutory_claims_id_ciphertext_present;
alter table statutory_claims validate constraint statutory_claims_purge_reason_valid;
alter table statutory_claims validate constraint statutory_claims_evidence_purge_shape;
alter table statutory_claims validate constraint statutory_claims_evidence_stamps_after_submission;

-- The one index the retention job scans: per tenant, by status, oldest first, and only what is not yet purged, so
-- a pass with nothing eligible is one index scan and no writes.
create index statutory_claims_retention_idx
    on statutory_claims (restaurant_id, status, submitted_at)
    where evidence_purged_at is null;

-- ---------------------------------------------------------------- 3. The consent given with each claim's evidence
-- One row per claim, written in the claim's own transaction, so a claim with no consent record cannot exist after
-- the cutoff. It records the notice version actually displayed rather than the one the server would render now:
-- this is a record of what a person was shown, and a later publication must not restate it.
create table claim_consents (
    id              uuid         primary key,
    restaurant_id   uuid         not null references restaurants (id),
    claim_id        uuid         not null,
    notice_version  varchar(40)  not null,
    acknowledged    boolean      not null,
    -- DINER_DEVICE is the diner's own tick. COUNTER_STAFF is a cashier attesting that they showed the notice to
    -- the person whose card they were already checking. LEGACY_PRE_CONSENT is a claim taken before this
    -- restaurant's cutoff, which is never acknowledged and is what makes the pre-program history countable.
    channel         varchar(24)  not null,
    recorded_by     uuid,
    given_at        timestamptz  not null,
    withdrawn_at    timestamptz,
    withdrawal_note varchar(280),
    constraint claim_consents_restaurant_id_id_key unique (restaurant_id, id),
    constraint claim_consents_claim_key unique (restaurant_id, claim_id),
    constraint claim_consents_claim_fk foreign key (restaurant_id, claim_id)
        references statutory_claims (restaurant_id, id) on delete restrict,
    constraint claim_consents_recorded_by_fk foreign key (restaurant_id, recorded_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint claim_consents_channel_valid check (
        channel in ('DINER_DEVICE', 'COUNTER_STAFF', 'LEGACY_PRE_CONSENT')),
    constraint claim_consents_notice_version_valid check (notice_version ~ '^[A-Z0-9_.]+$'),
    -- An attestation names the person who made it; a diner's own tick names nobody.
    constraint claim_consents_counter_names_staff check (
        channel <> 'COUNTER_STAFF' or recorded_by is not null),
    constraint claim_consents_diner_names_nobody check (
        channel <> 'DINER_DEVICE' or recorded_by is null),
    -- Acknowledged is the whole point of the row for a real consent, and is exactly what a pre-program claim
    -- cannot have: nobody was asked.
    constraint claim_consents_acknowledgement_matches_channel check (
        (channel = 'LEGACY_PRE_CONSENT') = (acknowledged = false)),
    constraint claim_consents_withdrawal_after_consent check (
        withdrawn_at is null or withdrawn_at >= given_at),
    constraint claim_consents_withdrawal_note_printable check (
        withdrawal_note is null or withdrawal_note !~ '[[:cntrl:]]')
);

-- ---------------------------------------------------------------------- 4. The data-subject request register
-- A request is created by staff on behalf of the requester: a diner has no identity in QuickDish by design, so a
-- self-service portal would have to invent an account system to protect data an anonymous product deliberately
-- does not link to a person. Identity is verified the way the ID was verified in the first place.
create table data_subject_requests (
    id                             uuid         primary key,
    restaurant_id                  uuid         not null references restaurants (id),
    subject_kind                   varchar(8)   not null,
    request_kind                   varchar(12)  not null,
    channel                        varchar(12)  not null,
    state                          varchar(20)  not null,
    requester_name                 varchar(120) not null,
    -- The register itself creates personal data, so it gets the same protection as the data it is about: the
    -- contact is sealed with the shipped envelope and read back only as a mask the server derives.
    requester_contact_masked       varchar(64),
    requester_contact_key_version  integer,
    requester_contact_nonce        bytea,
    requester_contact_ciphertext   bytea,
    contact_purged_at              timestamptz,
    subject_user_id                uuid,
    received_by                    uuid         not null,
    received_at                    timestamptz  not null,
    -- Fifteen days is QuickDish's stated service level, not a statutory deadline: the Act requires action within a
    -- reasonable period. Both the screen and the runbook say so.
    due_at                         timestamptz  not null,
    verification_method            varchar(32),
    verified_by                    uuid,
    verified_at                    timestamptz,
    fulfilment_action              varchar(32),
    closed_by                      uuid,
    closed_at                      timestamptz,
    reason_code                    varchar(32),
    -- The date the evidence a refused deletion asked about is destroyed automatically. A lawful refusal that does
    -- not say when the data will go is indistinguishable from "no".
    eligible_at                    timestamptz,
    note                           varchar(1000),
    client_request_id              uuid         not null,
    constraint data_subject_requests_restaurant_id_id_key unique (restaurant_id, id),
    constraint data_subject_requests_client_request_key unique (restaurant_id, client_request_id),
    constraint data_subject_requests_received_by_fk foreign key (restaurant_id, received_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint data_subject_requests_verified_by_fk foreign key (restaurant_id, verified_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint data_subject_requests_closed_by_fk foreign key (restaurant_id, closed_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint data_subject_requests_subject_user_fk foreign key (restaurant_id, subject_user_id)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint data_subject_requests_subject_kind_valid check (subject_kind in ('DINER', 'STAFF')),
    constraint data_subject_requests_request_kind_valid check (
        request_kind in ('ACCESS', 'CORRECTION', 'DELETION')),
    constraint data_subject_requests_channel_valid check (
        channel in ('IN_PERSON', 'EMAIL', 'PHONE', 'LETTER')),
    constraint data_subject_requests_state_valid check (
        state in ('RECEIVED', 'IDENTITY_VERIFIED', 'FULFILLED', 'REFUSED', 'WITHDRAWN')),
    constraint data_subject_requests_verification_method_valid check (
        verification_method is null
        or verification_method in ('ID_PRESENTED', 'ID_ON_FILE_MATCHED', 'STAFF_ACCOUNT_AUTHENTICATED')),
    constraint data_subject_requests_fulfilment_action_valid check (
        fulfilment_action is null or fulfilment_action in (
            'DINER_ACCESS_PACK', 'DINER_NAME_CORRECTION', 'DINER_ID_REFERENCE_ANNOTATION',
            'DINER_EVIDENCE_PURGE', 'STAFF_ACCESS_PACK', 'STAFF_ERASURE')),
    constraint data_subject_requests_reason_code_valid check (
        reason_code is null or reason_code in (
            'STATUTORY_RETENTION', 'IDENTITY_UNVERIFIED', 'WITHDRAWN_BY_REQUESTER', 'NOT_THE_DATA_SUBJECT',
            'NO_RECORDS_HELD', 'MANIFESTLY_UNFOUNDED')),
    constraint data_subject_requests_staff_names_subject check (
        subject_kind <> 'STAFF' or subject_user_id is not null),
    constraint data_subject_requests_requester_name_printable check (
        char_length(btrim(requester_name)) between 1 and 120 and requester_name !~ '[[:cntrl:]]'),
    constraint data_subject_requests_note_printable check (note is null or note !~ '[[:cntrl:]]'),
    constraint data_subject_requests_due_after_receipt check (due_at > received_at),
    -- Verification is one fact: how, by whom, when.
    constraint data_subject_requests_verification_together check (
        (verification_method is null and verified_by is null and verified_at is null)
        or (verification_method is not null and verified_by is not null and verified_at is not null)),
    -- The control whose failure is itself the breach, stated below the service: a request cannot reach
    -- IDENTITY_VERIFIED or FULFILLED without one.
    constraint data_subject_requests_verified_before_fulfilment check (
        state not in ('IDENTITY_VERIFIED', 'FULFILLED') or verification_method is not null),
    constraint data_subject_requests_closure_together check (
        (state in ('FULFILLED', 'REFUSED', 'WITHDRAWN')) = (closed_at is not null)
        and (closed_at is null) = (closed_by is null)),
    constraint data_subject_requests_fulfilment_named check (
        (state = 'FULFILLED') = (fulfilment_action is not null)),
    constraint data_subject_requests_refusal_has_reason check (
        state <> 'REFUSED' or reason_code is not null),
    constraint data_subject_requests_withdrawal_reason check (
        state <> 'WITHDRAWN' or reason_code = 'WITHDRAWN_BY_REQUESTER'),
    constraint data_subject_requests_contact_shape check (
        (contact_purged_at is null
            and requester_contact_masked is not null
            and requester_contact_key_version is not null
            and requester_contact_nonce is not null
            and requester_contact_ciphertext is not null)
        or (contact_purged_at is not null
            and requester_contact_masked is null
            and requester_contact_key_version is null
            and requester_contact_nonce is null
            and requester_contact_ciphertext is null)),
    constraint data_subject_requests_contact_key_positive check (
        requester_contact_key_version is null or requester_contact_key_version > 0),
    constraint data_subject_requests_contact_nonce_length check (
        requester_contact_nonce is null or octet_length(requester_contact_nonce) = 12),
    constraint data_subject_requests_contact_ciphertext_present check (
        requester_contact_ciphertext is null or octet_length(requester_contact_ciphertext) >= 17)
);
-- The queue the register is worked from: overdue first, then by due date.
create index data_subject_requests_queue_idx on data_subject_requests (restaurant_id, state, due_at);
-- The register's own listing, newest first and stable while new rows arrive.
create index data_subject_requests_recent_idx
    on data_subject_requests (restaurant_id, received_at desc, id desc);
-- Scanned by the contact purge: closed longer ago than the register's retention period.
create index data_subject_requests_closed_idx on data_subject_requests (restaurant_id, closed_at)
    where contact_purged_at is null;

-- ------------------------------------------------------- 5. Which records a request about a person is about
-- A request is about a person; a claim is about a transaction. This is the only thing that binds the two, and it
-- is appended by a staff member who had the requester in front of them.
create table dsr_claim_links (
    restaurant_id uuid        not null references restaurants (id),
    request_id    uuid        not null,
    claim_id      uuid        not null,
    linked_by     uuid        not null,
    linked_at     timestamptz not null,
    constraint dsr_claim_links_pkey primary key (restaurant_id, request_id, claim_id),
    constraint dsr_claim_links_request_fk foreign key (restaurant_id, request_id)
        references data_subject_requests (restaurant_id, id) on delete restrict,
    constraint dsr_claim_links_claim_fk foreign key (restaurant_id, claim_id)
        references statutory_claims (restaurant_id, id) on delete restrict,
    constraint dsr_claim_links_linked_by_fk foreign key (restaurant_id, linked_by)
        references staff_users (restaurant_id, id) on delete restrict
);

-- ----------------------------------------------------------- 6. Corrections recorded against a claim's evidence
-- A name correction is applied in place: no receipt, report or amount reads the name, and the staff receipt copy
-- reads it live. An identification number is never rewritten -- it is the evidence that the discount was lawfully
-- granted, and restating it would restate the basis of a filed deduction -- so the corrected value is recorded
-- here against the row instead, which is the standard resolution of rectification against an immutable record and
-- is an honest answer to the data subject: the dispute is on the record.
create table claim_evidence_corrections (
    id                uuid        primary key,
    restaurant_id     uuid        not null references restaurants (id),
    claim_id          uuid        not null,
    request_id        uuid        not null,
    field             varchar(16) not null,
    value_key_version integer     not null,
    value_nonce       bytea       not null,
    value_ciphertext  bytea       not null,
    -- True for a name rewrite, false for an identification-number annotation. The whole of that decision, as data.
    applied           boolean     not null,
    corrected_by      uuid        not null,
    created_at        timestamptz not null,
    constraint claim_evidence_corrections_restaurant_id_id_key unique (restaurant_id, id),
    constraint claim_evidence_corrections_claim_fk foreign key (restaurant_id, claim_id)
        references statutory_claims (restaurant_id, id) on delete restrict,
    constraint claim_evidence_corrections_request_fk foreign key (restaurant_id, request_id)
        references data_subject_requests (restaurant_id, id) on delete restrict,
    constraint claim_evidence_corrections_corrected_by_fk foreign key (restaurant_id, corrected_by)
        references staff_users (restaurant_id, id) on delete restrict,
    constraint claim_evidence_corrections_field_valid check (field in ('CUSTOMER_NAME', 'ID_REFERENCE')),
    constraint claim_evidence_corrections_applied_matches_field check (
        applied = (field = 'CUSTOMER_NAME')),
    constraint claim_evidence_corrections_key_positive check (value_key_version > 0),
    constraint claim_evidence_corrections_nonce_length check (octet_length(value_nonce) = 12),
    constraint claim_evidence_corrections_ciphertext_present check (octet_length(value_ciphertext) >= 17)
);
create index claim_evidence_corrections_claim_idx
    on claim_evidence_corrections (restaurant_id, claim_id, created_at);

-- --------------------------------------------- 7. What a terminal claim may still change, stated column by column
-- V15 refused every change to a non-PENDING claim, which is the guarantee that an amount, a status, a decision or
-- an identification number can never move. Relaxing that to "terminal rows are editable" would hand the guarantee
-- back for two operations, so the two lawful shapes are named instead and everything else still raises. The
-- comparison is written column by column rather than with "new is distinct from old", so a column a later
-- migration adds to this table is refused by default rather than silently permitted.
create or replace function enforce_statutory_claim_transition() returns trigger
    language plpgsql as
$$
declare
    register_unchanged  boolean;
    name_unchanged      boolean;
    reference_unchanged boolean;
begin
    if old.status <> 'PENDING' and new is distinct from old then
        -- Everything a terminal claim is: its subject, its type, its mask, its decision and its version. No
        -- lawful change to a terminal claim touches any of it.
        register_unchanged :=
            new.id = old.id
            and new.restaurant_id = old.restaurant_id
            and new.order_id is not distinct from old.order_id
            and new.tab_share_id is not distinct from old.tab_share_id
            and new.claim_type = old.claim_type
            and new.status = old.status
            and new.version = old.version
            and new.id_type = old.id_type
            and new.id_reference_masked = old.id_reference_masked
            and new.customer_preference = old.customer_preference
            and new.submitted_at = old.submitted_at
            and new.decided_at is not distinct from old.decided_at
            and new.decided_by is not distinct from old.decided_by
            and new.rejection_reason is not distinct from old.rejection_reason;
        if not register_unchanged then
            raise exception 'A terminal statutory claim cannot change'
                using errcode = 'integrity_constraint_violation';
        end if;

        name_unchanged :=
            new.customer_name_key_version is not distinct from old.customer_name_key_version
            and new.customer_name_nonce is not distinct from old.customer_name_nonce
            and new.customer_name_ciphertext is not distinct from old.customer_name_ciphertext;
        reference_unchanged :=
            new.id_reference_key_version is not distinct from old.id_reference_key_version
            and new.id_reference_nonce is not distinct from old.id_reference_nonce
            and new.id_reference_ciphertext is not distinct from old.id_reference_ciphertext;

        -- Shape 1, an evidence purge: all six evidence columns go null together and the purge is stamped with a
        -- reason. The identity is destroyed; the transaction is untouched.
        if old.evidence_purged_at is null
            and new.evidence_purged_at is not null
            and new.evidence_purge_reason is not null
            and new.customer_name_key_version is null
            and new.customer_name_nonce is null
            and new.customer_name_ciphertext is null
            and new.id_reference_key_version is null
            and new.id_reference_nonce is null
            and new.id_reference_ciphertext is null
            and new.evidence_corrected_at is not distinct from old.evidence_corrected_at
            and new.evidence_annotated_at is not distinct from old.evidence_annotated_at then
            return new;
        end if;

        -- Shape 2, a name correction: the three customer_name_* columns are re-sealed in place and the correction
        -- is stamped. The identification number and the purge columns stay exactly as they were.
        if reference_unchanged
            and new.customer_name_key_version is not null
            and new.customer_name_nonce is not null
            and new.customer_name_ciphertext is not null
            and new.evidence_corrected_at is not null
            and new.evidence_purged_at is not distinct from old.evidence_purged_at
            and new.evidence_purge_reason is not distinct from old.evidence_purge_reason
            and new.evidence_annotated_at is not distinct from old.evidence_annotated_at then
            return new;
        end if;

        -- Shape 3, an identification-number annotation: the claim records only that one was made. The number the
        -- counter accepted is still the number on the claim.
        if name_unchanged
            and reference_unchanged
            and new.evidence_annotated_at is not null
            and new.evidence_purged_at is not distinct from old.evidence_purged_at
            and new.evidence_purge_reason is not distinct from old.evidence_purge_reason
            and new.evidence_corrected_at is not distinct from old.evidence_corrected_at then
            return new;
        end if;

        raise exception 'A terminal statutory claim cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.status = 'PENDING' and new.status not in ('PENDING', 'VERIFIED', 'REJECTED', 'CANCELLED') then
        raise exception 'Invalid statutory claim status transition'
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;

-- --------------------------------------------------------------------------- 8. The registers' own immutability
-- A consent record states what a person was shown and agreed to at one instant. The only thing that can happen to
-- it afterwards is a withdrawal, so that is the only thing an update may change.
create function enforce_claim_consent_change() returns trigger
    language plpgsql as
$$
begin
    if new.id <> old.id
        or new.restaurant_id <> old.restaurant_id
        or new.claim_id <> old.claim_id
        or new.notice_version <> old.notice_version
        or new.acknowledged <> old.acknowledged
        or new.channel <> old.channel
        or new.recorded_by is distinct from old.recorded_by
        or new.given_at <> old.given_at then
        raise exception 'A consent record states what was shown and agreed; only a withdrawal may be added'
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;
create trigger claim_consents_withdrawal_only
    before update on claim_consents
    for each row execute function enforce_claim_consent_change();

-- A closed request was answered, and a register whose closed rows can be tidied up afterwards is not a register.
-- The one exception is the register's own retention: the requester's contact is destroyed while the dates, the
-- kind, the state and the outcome stay, because those are what prove the request was handled.
create function enforce_data_subject_request_change() returns trigger
    language plpgsql as
$$
begin
    if tg_op = 'DELETE' then
        raise exception 'A data-subject request is a permanent record'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.state in ('FULFILLED', 'REFUSED', 'WITHDRAWN') then
        if old.contact_purged_at is null
            and new.contact_purged_at is not null
            and new.requester_contact_masked is null
            and new.requester_contact_key_version is null
            and new.requester_contact_nonce is null
            and new.requester_contact_ciphertext is null
            and new.id = old.id
            and new.restaurant_id = old.restaurant_id
            and new.subject_kind = old.subject_kind
            and new.request_kind = old.request_kind
            and new.channel = old.channel
            and new.state = old.state
            and new.requester_name = old.requester_name
            and new.subject_user_id is not distinct from old.subject_user_id
            and new.received_by = old.received_by
            and new.received_at = old.received_at
            and new.due_at = old.due_at
            and new.verification_method is not distinct from old.verification_method
            and new.verified_by is not distinct from old.verified_by
            and new.verified_at is not distinct from old.verified_at
            and new.fulfilment_action is not distinct from old.fulfilment_action
            and new.closed_by is not distinct from old.closed_by
            and new.closed_at is not distinct from old.closed_at
            and new.reason_code is not distinct from old.reason_code
            and new.eligible_at is not distinct from old.eligible_at
            and new.note is not distinct from old.note
            and new.client_request_id = old.client_request_id then
            return new;
        end if;
        raise exception 'A closed data-subject request cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;
create trigger data_subject_requests_closed_immutable
    before update or delete on data_subject_requests
    for each row execute function enforce_data_subject_request_change();

-- A link says a staff member bound this request to this record, and a correction says what was recorded against a
-- claim and when. Neither is a working document. Same shape as audit_events_immutable.
create function refuse_privacy_record_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Privacy register records are an append-only account of what was done'
        using errcode = 'integrity_constraint_violation';
end;
$$;
create trigger dsr_claim_links_immutable
    before update or delete on dsr_claim_links
    for each row execute function refuse_privacy_record_change();
create trigger claim_evidence_corrections_immutable
    before update or delete on claim_evidence_corrections
    for each row execute function refuse_privacy_record_change();

-- ------------------------------------------------------------------- 9. The one audit row that has no actor
-- The retention purge is the first act in this product that a scheduler performs on a subject, so it writes an
-- audit row with source = 'SYSTEM', no actor and no roles -- it held none, and writing a placeholder role would
-- make the trail state something that was not true. V34's check demanded at least one role of every row, so it is
-- widened by exactly that much: the four legal role names are unchanged, and an empty array is legal only for a
-- SYSTEM row. This is not the audit_events_event_valid constraint the catalog is frozen in; the catalog already
-- carries CLAIM_EVIDENCE_PURGED and no name is added here.
alter table audit_events drop constraint audit_events_actor_roles_valid;
alter table audit_events add constraint audit_events_actor_roles_valid check (
    actor_roles <@ array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN']::text[]
    and (cardinality(actor_roles) > 0 or source = 'SYSTEM')) not valid;
alter table audit_events validate constraint audit_events_actor_roles_valid;
