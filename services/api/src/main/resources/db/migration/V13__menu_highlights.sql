-- Daily merchant-selected menu highlights. A date, rather than a permanent boolean, makes stale recommendations
-- disappear automatically at the next Asia/Manila calendar day.
alter table products add column chef_recommended_on date;
