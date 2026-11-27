-- The payment rail confirmed by a verified provider event. It is nullable because checkout does not reveal the
-- chosen rail before payment and existing rows predate capture. The inbox keeps the allowlisted value so settlement
-- can persist it in the same transaction that marks the payment paid.
alter table payments add column payment_method varchar(20);
alter table payments add constraint payments_method_valid
    check (payment_method is null or payment_method in ('card', 'gcash', 'paymaya', 'qrph'));

alter table payment_webhook_events add column payment_method varchar(20);
alter table payment_webhook_events add constraint payment_webhook_events_method_valid
    check (payment_method is null or payment_method in ('card', 'gcash', 'paymaya', 'qrph'));
