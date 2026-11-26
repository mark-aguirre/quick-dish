# PayMongo webhooks

## Endpoints
- TEST: `/api/webhooks/paymongo/test`
- LIVE: `/api/webhooks/paymongo/live`

Caddy exposes only these API paths, preserves `Host`, caps request bodies at 256 KiB, and rate-limits each IPv4 address or IPv6 /64 to 60 requests per minute. Monitor shared-NAT false positives before tightening it.

## Launch checks
1. In PayMongo test mode, verify one `checkout_session.payment.paid` event releases one order.
2. Deliver the same event twice and verify one inbox row and one order transition.
3. Force a provider 4xx and confirm retrying the same order/idempotency key does not create a second checkout. This is a launch-blocking check because PayMongo may change idempotency behavior.
4. Verify TEST events cannot settle while LIVE is active, and vice versa.

## Backlog recovery
Alert when pending inbox rows exceed 20 for 5 minutes, the oldest pending event exceeds 10 minutes, or failed rows are nonzero. Inspect event IDs, stable failure codes, attempt counts, and environment only; never print provider bodies or secrets. Fix the cause, then reset only the selected inactive/failed inbox row's due time and state in a transaction. Inactive-environment rows stay manual: switch back only in a controlled window, replay selected events, verify payment/order state, and restore the intended environment. Never mark an order paid with SQL.
