-- Bind every new payment to the exact frozen calculation it charges.
-- Existing historical payments remain nullable because they predate calculation snapshots.
alter table payments
    add column calculation_snapshot_id uuid,
    add constraint payments_calculation_snapshot_fk
        foreign key (restaurant_id, calculation_snapshot_id)
        references calculation_snapshots (restaurant_id, id);
