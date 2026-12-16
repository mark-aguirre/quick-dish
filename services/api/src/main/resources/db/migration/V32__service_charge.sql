-- Dine-in service charge (roadmap item 9, gap #3). Additive only: one column on restaurants, two on orders, one on
-- receipts, one on order_refunds, plus checks. No INSERT, no UPDATE, no DELETE, no column drop and no type change,
-- so every existing restaurant, order, receipt and refund is untouched and the step is re-runnable against a
-- restored backup. It is reversed by dropping the constraints and the five columns.
--
-- Why zero is the default: zero means "this restaurant charges no service charge", which is exactly how every
-- restaurant behaved before this step existed. A populated database therefore reads as it did yesterday: every
-- existing order keeps a zero service charge and every existing receipt and refund reconciles unchanged.
--
-- Safety on an already-populated database: a NOT NULL column with a constant DEFAULT is a catalogue-only change in
-- Postgres 11 and later, so none of these rewrites a row. Every check is added NOT VALID and validated as a
-- separate statement, so the validation pass takes SHARE UPDATE EXCLUSIVE (concurrent reads and writes continue)
-- instead of the ACCESS EXCLUSIVE lock a plain ADD CONSTRAINT holds for its scan. Every existing row holds zero, so
-- each check is trivially satisfied and the validation finds nothing to reject.

-- The rate a restaurant charges, in basis points: 0 is off, 1000 is 10 percent. Basis points rather than a decimal
-- percentage, because a rate with two decimal places is then an exact integer and the whole money path stays free
-- of floating point. The ceiling is 20 percent, which is far above the 10 percent Philippine restaurants charge.
alter table restaurants add column service_charge_rate_bp integer not null default 0;
alter table restaurants add constraint restaurants_service_charge_rate_valid
    check (service_charge_rate_bp between 0 and 2000) not valid;
alter table restaurants validate constraint restaurants_service_charge_rate_valid;

-- The rate in force when the order was created, snapshotted so a later settings change never moves a stored order,
-- and the amount it came to. The amount is a derived value kept on the row because the receipt, the sales report
-- and the payment amount all read it in SQL; the one writer recomputes it from this rate whenever the order's
-- calculation moves, and the calculation can only move while the order is unfrozen.
alter table orders add column service_charge_rate_bp  integer not null default 0;
alter table orders add column service_charge_centavos bigint  not null default 0;
alter table orders add constraint orders_service_charge_rate_valid
    check (service_charge_rate_bp between 0 and 2000) not valid;
alter table orders add constraint orders_service_charge_centavos_valid
    check (service_charge_centavos >= 0) not valid;
-- A restaurant that charges nothing has no service charge on any of its orders. The converse is deliberately not
-- stated: a rate of 10 percent on a fully discounted order is a legitimate zero.
alter table orders add constraint orders_service_charge_needs_a_rate
    check (service_charge_rate_bp > 0 or service_charge_centavos = 0) not valid;
alter table orders validate constraint orders_service_charge_rate_valid;
alter table orders validate constraint orders_service_charge_centavos_valid;
alter table orders validate constraint orders_service_charge_needs_a_rate;

-- The service charge the receipt prints. It is stated for the document's own line and is already inside the sale
-- classes below it: a VAT-registered restaurant reports it under VATable sales and its VAT, because a service
-- charge is part of gross receipts, and a non-VAT restaurant reports it under non-VAT sales. That is why
-- receipts_amounts_reconcile is left exactly as it was: the identity already holds.
alter table receipts add column service_charge_centavos bigint not null default 0;
alter table receipts add constraint receipts_service_charge_centavos_valid
    check (service_charge_centavos >= 0 and service_charge_centavos <= total_due_centavos) not valid;
alter table receipts validate constraint receipts_service_charge_centavos_valid;

-- The service charge that went back with one refund. The components identity gains it as a fourth term, because a
-- refund's amount is the food and drink it gave back plus the service charge on it.
alter table order_refunds add column service_charge_centavos bigint not null default 0;
alter table order_refunds add constraint order_refunds_service_charge_centavos_valid
    check (service_charge_centavos >= 0 and service_charge_centavos <= amount_centavos) not valid;
alter table order_refunds validate constraint order_refunds_service_charge_centavos_valid;

-- The amount identity, restated with the service charge. Every existing row holds zero in the new column, so the
-- new check accepts exactly the rows the old one did and the replacement is safe on populated data. It is dropped
-- and re-added rather than left alongside a second check, so there is one statement of the identity and not two
-- that could drift apart.
alter table order_refunds drop constraint order_refunds_components_reconcile;
alter table order_refunds add constraint order_refunds_components_reconcile
    check (amount_centavos = gross_centavos - merchant_discount_centavos - vat_exempt_centavos
        - statutory_discount_centavos + service_charge_centavos) not valid;
alter table order_refunds validate constraint order_refunds_components_reconcile;
