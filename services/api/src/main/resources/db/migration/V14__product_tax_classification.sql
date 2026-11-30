-- Product-level tax and statutory-discount classification, copied into immutable order snapshots.
-- Existing products and historical order lines keep the launch defaults until restaurant staff review them.
alter table products
    add column tax_treatment varchar(20) not null default 'VATABLE',
    add column statutory_discount_eligible boolean not null default true,
    add constraint products_tax_treatment_valid
        check (tax_treatment in ('VATABLE', 'VAT_EXEMPT', 'ZERO_RATED'));

alter table order_items
    add column tax_treatment varchar(20) not null default 'VATABLE',
    add column statutory_discount_eligible boolean not null default true,
    add constraint order_items_tax_treatment_valid
        check (tax_treatment in ('VATABLE', 'VAT_EXEMPT', 'ZERO_RATED'));
