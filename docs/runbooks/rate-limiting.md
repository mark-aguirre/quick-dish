# API rate limiting

## What is limited
`RateLimitFilter` runs inside the API's security chain, just after the bearer token is verified, and sheds load in five categories. Each category keeps its own budget and its own key table, so a flood of one kind of request cannot spend another kind's allowance. A budget is `limit` requests per `window`, refilled continuously, and the limit is also the burst one key may spend at once.

| Category | Default | Covers | Key | Why this number |
| --- | --- | --- | --- | --- |
| `public-read` | 600/min | `GET` and `HEAD` under `/api/public/**` | client address | One menu page fetches many dish photos, and a whole venue can sit behind one NAT address, so this budget must hold every diner in the room at once. Photos are served `public,max-age=31536000,immutable`, so a browser fetches each one once and a returning diner spends almost nothing. |
| `public-write` | 300/min | every other method under `/api/public/**` | client address | Quote, checkout and payment start. Keyed on the address exactly like `public-read`, so it is sized the same way: one NAT address is a whole venue, and a diner repricing a cart while they edit it spends ten or more of these in a busy minute, so the budget has to hold a room of them ordering at once. It stays well under the read budget because each of these does real work, and a sustained 300 writes a minute from one address is no longer a room of diners. |
| `auth` | 20/min | `/api/staff/v1/auth/**` | client address | The credential-guessing routes, so the tightest budget. Sign-in, sign-up, refresh and sign-out all count here, including an authenticated refresh. |
| `staff` | 300/min | an authenticated request under `/api/staff/**` | restaurant + staff subject | The console polls the kitchen board, so it needs room. Keying on the verified token means one restaurant's staff can never spend another's budget. |
| `other` | 60/min | everything else the filter sees, including an unauthenticated request to a staff path | client address | A catch-all for probing. |

## What is deliberately not limited
`shouldNotFilter` excludes four prefixes, matched as the exact path or the prefix followed by `/`:

- `/actuator` — health and Prometheus scraping is paced by the platform, not by a client, and a throttled probe would read as an outage.
- `/api/internal` — operator provisioning, already behind `X-Operator-Key` and never publicly routed.
- `/api/webhooks` — refusing a PayMongo delivery would cost a payment confirmation.
- `/api/test` — local fixtures, which exist only under the `local-e2e` profile.

The PayMongo webhook routes are limited instead at the edge: `infra/caddy/Caddyfile` applies the `paymongo_webhooks` zone to `/api/webhooks/paymongo/test` and `/api/webhooks/paymongo/live`, 60 events per minute keyed on `{remote_host}` with an IPv6 /64 prefix, plus a 256 KiB body cap. That zone is the only rate limit on webhook traffic and must stay that way. Watch for shared-NAT false positives before tightening it; see [the webhook runbook](paymongo-webhooks.md).

## Configuration
Every variable below is read in `services/api/src/main/resources/application.yml` under `quickdish.rate-limit`. A value outside its bounds stops the boot with an `IllegalArgumentException` naming the full property, so a typo fails loudly instead of silently removing a limit.

| Variable | Default | Effect |
| --- | --- | --- |
| `QUICKDISH_RATE_LIMIT_ENABLED` | `true` | `false` removes the filter from the chain entirely. The existing failure budgets below keep working. |
| `QUICKDISH_RATE_LIMIT_MAX_KEYS` | `10000` | Keys tracked per category, so the memory ceiling is five times this. Bounded 100..1000000. |
| `QUICKDISH_RATE_LIMIT_PUBLIC_READ` | `600` | `public-read` requests per minute. |
| `QUICKDISH_RATE_LIMIT_PUBLIC_WRITE` | `300` | `public-write` requests per minute. |
| `QUICKDISH_RATE_LIMIT_AUTH` | `20` | `auth` requests per minute. |
| `QUICKDISH_RATE_LIMIT_STAFF` | `300` | `staff` requests per minute. |
| `QUICKDISH_RATE_LIMIT_OTHER` | `60` | `other` requests per minute. |
| `QUICKDISH_TRUSTED_PROXY_CIDRS` | `172.16.0.0/12` in Compose, empty in `.env.example` | Proxies whose `X-Forwarded-For` is believed. Empty means use the socket address. |

Each limit is bounded 1..1000000 and each window 1s..1h. The windows are fixed at `1m` in `application.yml` and are not exposed as variables.

A window can still be changed by editing the category's block in `application.yml` or by passing `quickdish.rate-limit.<category>.window` directly. A block does not have to name both keys: an unnamed `limit` keeps that category's own default from the table above, and an unnamed `window` stays `1m`. Changing only the window therefore changes the rate — `public-read.window: 30s` leaves the limit at 600 and so halves the per-minute budget. Decide both numbers together.

## How a client is identified
A diner's request reaches the API through four hops, and each one has a job:

1. Caddy terminates TLS and **sets** `X-Forwarded-For` to `{remote_host}` on the two web upstreams, so what the BFF reads is exactly one address, the real peer, with no client-supplied prefix.
2. The BFF (`apps/customer-web` or `apps/staff-web`) validates that header with `clientAddressFromForwardedFor` and forwards it as the `clientIp` option of a declared `packages/api-client` operation. A value with a comma, a port, brackets or anything that is not a single IP literal degrades to forwarding nothing rather than passing a hop it cannot vouch for.
3. The API believes that header only because `QUICKDISH_TRUSTED_PROXY_CIDRS` covers the Compose network the BFFs run on. Trusting it is safe because only Caddy publishes a port, so nothing outside that network can reach `api:8080`.
4. `ClientIpResolver` walks the chain from the right and takes the first address that is not a trusted proxy. Entries to the left of that address are never used, and no hostname is ever resolved.

If any hop is misconfigured, every diner collapses into one bucket and the venue throttles itself. Confirm the whole chain end to end against a running stack:

```bash
# Exhaust the auth budget from one address and watch the response code flip to 429.
for i in $(seq 1 25); do
  curl -sk -o /dev/null -w '%{http_code} ' \
    -X POST https://app.localtest.me:8443/api/auth/login \
    -H 'content-type: application/json' \
    --data '{"restaurantSlug":"demo","email":"nobody@example.com","password":"wrong-on-purpose"}'
done; echo
```

Then confirm the API saw real client addresses rather than the BFF container: the rendered environment must carry the CIDR, and the tracked-key gauge must exceed 1 once two different clients have been refused.

```bash
docker compose --profile production config | grep QUICKDISH_TRUSTED_PROXY_CIDRS
docker compose exec api curl -s localhost:8080/actuator/prometheus | grep quickdish_ratelimit
```

A gauge that stays at `1` while several distinct clients are being refused means the forwarded address is not arriving: check the Caddy `header_up` lines first, then the CIDR.

## What a 429 looks like
`TooManyRequestsResponse` writes the refusal directly from the filter, so it never reaches a controller:

```http
HTTP/1.1 429 Too Many Requests
Retry-After: 3
Cache-Control: no-store
X-Request-ID: 7f2c1d94a3
RateLimit-Limit: 20
RateLimit-Remaining: 0
RateLimit-Reset: 3
Content-Type: application/problem+json

{"type":"urn:quickdish:problem:too-many-requests","title":"Too Many Requests","status":429,
 "detail":"Too many requests. Try again later.","instance":"/api/staff/v1/auth/login","requestId":"7f2c1d94a3"}
```

`Retry-After` is the whole seconds until one token accrues, never below 1, and `RateLimit-Reset` carries the same value. The body is identical for every category and every caller: it never says which category applied, how much budget is left, or that another caller exists. Nothing was stored or changed, so the request is safe to repeat.

## Observability
Three meters, all low cardinality and none carrying an address, tenant, token or path:

- `quickdish.ratelimit.rejected` — counter, tagged `category` from the fixed allow-list `public-read`, `public-write`, `auth`, `staff`, `other`.
- `quickdish.ratelimit.untracked` — counter, untagged. Incremented when a category's key table was full and nothing could be evicted, so the request was admitted **without** being counted.
- `quickdish.ratelimit.tracked.keys` — gauge of keys held across all five categories. It is refreshed only when a request is refused, by design, so that no per-request work is added; it stands still while nothing is being throttled.

Queries to watch on the private Prometheus scrape:

```promql
sum by (category) (rate(quickdish_ratelimit_rejected_total[5m]))
rate(quickdish_ratelimit_untracked_total[5m])
quickdish_ratelimit_tracked_keys
```

A steady `public-read` or `staff` rejection rate during normal service means the budget is too tight for a real venue; raise that one limit rather than the kill switch. A rejection rate that appears only on `auth` or `other` is the control doing its job.

**`quickdish.ratelimit.untracked` above zero means the limit is not being enforced for some callers.** The key table is full and every bucket in it still holds state, so new keys go uncounted; a bucket is only evicted when it is back at full capacity, because evicting a partly spent bucket would hand a throttled client a fresh budget. Treat a nonzero rate as a capacity signal: either an address-spraying flood or a venue count that has outgrown `QUICKDISH_RATE_LIMIT_MAX_KEYS`. Raise `QUICKDISH_RATE_LIMIT_MAX_KEYS` and restart the API.

## Incident handling
Raise one limit when a legitimate venue is being refused:

```bash
# In the deployment's .env, then restart only the API.
QUICKDISH_RATE_LIMIT_PUBLIC_READ=1200
```

Only as a last resort, set `QUICKDISH_RATE_LIMIT_ENABLED=false` and restart the API. That gives up all five budgets at once: a single address can then drive the API as hard as it can open connections, and the only remaining pacing is Caddy's webhook zone and the failure budgets below. Record it, restore it in the same window, and never leave it off between deployments. Restarting the API also clears every counter, so a restart alone already forgives whatever is currently throttled.

## Relation to the existing failure budgets
The new filter counts **every** request. The three older controls count only **failures**, are much stricter, and stay in place:

| Control | Counts | Budget | Key |
| --- | --- | --- | --- |
| `LoginThrottle` | failed sign-ins | 5 per 15 min | client address, restaurant and email |
| `SignupThrottle` | sign-up attempts | 5 per hour | client address |
| `PublicRateLimitFilter` | failed scene lookups | 5 per token, 30 per client, per 5 min | client address, scene token |

A credential-guessing run therefore meets `LoginThrottle` long before the `auth` budget. The filter's job is the opposite case: traffic that is individually valid but arrives far too fast. Both answer `429` with `Retry-After`; only the filter adds the `RateLimit-*` headers.

## Single-replica constraint
The counters live in one JVM's memory, bounded by `QUICKDISH_RATE_LIMIT_MAX_KEYS` per category and lost on restart. With N API replicas behind a round-robin proxy, each replica would see roughly 1/N of a client's traffic and the effective limit would be N times the configured one. This is the same constraint as the process-local SSE fan-out in `TenantOrderEventBroker` and the staff session-refresh singleflight, and it is why V1 runs exactly one API replica (`compose.yaml`, `deploy: {replicas: 1}`).

Before a second API replica, the bucket state must move to a store both replicas share, with the same bounding and eviction contract. Raising the replica count without that change silently multiplies every budget. See [the deployment runbook](deployment.md) for the full replica constraints.
