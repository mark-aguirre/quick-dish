-- The public read-only demo visitor role (the "Explore demo" feature).
--
-- Additive only: three CHECK constraints are dropped and re-added over a strictly larger set of role names. No
-- INSERT, no UPDATE, no DELETE, no column drop, no type change and no new table, so every existing restaurant,
-- staff user, order, payment, receipt, refund and audit row is untouched and the step is re-runnable against a
-- restored backup. It is reversed by restoring the three checks over
-- array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN'] — which is safe only once no staff_users row holds 'DEMO'.
--
-- Why nothing is backfilled: no existing account becomes a demo visitor. The role exists only once the
-- operator-only PUT /api/internal/v1/restaurants/{id}/demo-visitor route creates the one seeded account in the
-- demo tenant, and a restaurant's own administrators cannot assign it at all (StaffDirectoryService refuses it on
-- invite and on a role change, and StaffRoleName in the published contract deliberately does not list it).
--
-- Safety on an already-populated database:
--   * Each widened check accepts a superset of what it accepted before, so every stored row satisfies the new
--     check and the validation scan rejects nothing.
--   * staff_users and staff_change_events hold a handful of rows per restaurant, so the brief ACCESS EXCLUSIVE
--     lock each swap takes is held for microseconds. audit_events can be large, which is why its swap is NOT
--     VALID first and validated second, exactly as V37 does it: the ACCESS EXCLUSIVE lock is then held only for
--     the catalog change and the scan runs under SHARE UPDATE EXCLUSIVE.
--   * Production runs one API replica and Flyway runs with the API stopped, so no running code sees a
--     half-applied state.

-- ------------------------------------------------------------------ 1. A fifth legal role name
alter table staff_users drop constraint staff_users_roles_valid;
alter table staff_users add constraint staff_users_roles_valid check (
    cardinality(roles) > 0 and roles <@ array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN', 'DEMO']::text[]);

-- The access-change trail records the role sets it moved between, so it has to accept the same five names. A
-- tenant cannot assign DEMO, but the operator route's upsert and any future correction still write here.
alter table staff_change_events drop constraint staff_change_events_roles_valid;
alter table staff_change_events add constraint staff_change_events_roles_valid check (
    (previous_roles is null or previous_roles <@ array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN', 'DEMO']::text[])
    and (new_roles is null or new_roles <@ array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN', 'DEMO']::text[]));

-- ------------------------------------------------- 2. The audit trail may name a demo visitor as the actor
-- Decision, stated rather than left to chance: this check is widened rather than left narrow. DEMO holds
-- AUDIT_READ and REPORT_EXPORT, and AuditTrail commits to writing a row before the first byte of a report
-- export, so the alternative is a 500 the first time a visitor downloads a CSV once that caller exists. A demo
-- session can write nothing else, and an audit row names only the actor, their roles and the request, so
-- accepting 'DEMO' here records a read that happened instead of refusing to record it.
alter table audit_events drop constraint audit_events_actor_roles_valid;
alter table audit_events add constraint audit_events_actor_roles_valid check (
    actor_roles <@ array['ADMIN', 'MANAGER', 'CASHIER', 'KITCHEN', 'DEMO']::text[]
    and (cardinality(actor_roles) > 0 or source = 'SYSTEM')) not valid;
alter table audit_events validate constraint audit_events_actor_roles_valid;
