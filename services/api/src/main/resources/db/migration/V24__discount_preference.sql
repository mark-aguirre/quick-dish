-- What the claimant asked the selection to do, stated once at checkout. The preference belongs to the claim, not
-- to a calculation: both the checkout snapshot and the later staff decision read this same value. The default
-- exists only so this migration runs against existing rows; from release 2 every insert supplies the value, and
-- the entity's updatable = false plus enforce_statutory_claim_transition keep it written once and never changed.
alter table statutory_claims
    add column customer_preference varchar(20) not null default 'BEST';

alter table statutory_claims
    add constraint statutory_claims_preference_valid check (
        customer_preference in ('BEST', 'STATUTORY', 'MERCHANT'));
