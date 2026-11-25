-- Payment checkout URLs are validated per provider, so a PayMongo row can never hold anything but PayMongo's hosted
-- checkout, whatever a bug or a misconfiguration tries to store.
--
-- V6 only required https for every provider. That also made the FAKE provider (test and local end-to-end runs) unable
-- to point at a local checkout page. The one rule is replaced by two, keyed on the row's provider:
--   PAYMONGO  https on exactly checkout.paymongo.com (optional :443, no user info), nothing else. Never plain http,
--             never a loopback or any other host.
--   FAKE      https on any host, or http on a loopback host (localhost, 127.0.0.1, [::1]) only; no user info.
-- Both: printable ASCII only, no whitespace. Existing rows already satisfy this (the application validated the same
-- rules before storing them, and the only FAKE URLs ever written were https://checkout.paymongo.com/...). Nothing is
-- copied or rewritten; V6 is left as it was applied.
alter table payments drop constraint payments_checkout_url_https;

alter table payments add constraint payments_checkout_url_by_provider check (
    checkout_url is null
    or (provider = 'PAYMONGO'
        and checkout_url ~* '^https://checkout\.paymongo\.com(:443)?([/?#][!-~]*)?$')
    or (provider = 'FAKE'
        and (checkout_url ~* '^https://([a-z0-9.-]+|\[[0-9a-f:.]+\])(:[0-9]{1,5})?([/?#][!-~]*)?$'
             or checkout_url ~* '^http://(localhost|127\.0\.0\.1|\[::1\])(:[0-9]{1,5})?([/?#][!-~]*)?$')));