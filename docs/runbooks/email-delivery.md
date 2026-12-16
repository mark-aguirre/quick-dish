# Staff email delivery

## Overview
QuickDish sends exactly two kinds of mail, both to one member of one restaurant: a staff invitation ("set your
password") and a password reset ("choose a new password"). Each carries a single-use link that expires. Nothing
else in the product sends mail, so this runbook covers the whole of it.

## Purpose
Configure delivery, tell a working setup from a broken one, and recover when invitations are not arriving.

## Prerequisites
- An account with a mail provider: either a Resend account with an API key, or an SMTP submission account. Either
  way, a sender address on a domain verified with that provider.
- The deployment's secret store, for the Resend API key or the SMTP password.
- `docs/runbooks/deployment.md` for where these values go in a release.

## Configuration

`QUICKDISH_MAIL_SENDER` is required and has no default. The API refuses to start without it, so a deployment can
never accept invitations and deliver nothing by omission.

| Sender | Where it may run | What it does |
|---|---|---|
| `resend` | Anywhere, production included. | Sends through Resend's HTTP API (`POST /emails`) with the API key below. Needs no SMTP host, port or TLS setting. |
| `smtp` | Anywhere, production included. | Sends through the SMTP server below. |
| `log` | Not under `prod` or `production`. | Writes the whole message, link included, to the application log. For local development: the link is the point. |
| `capture` | Only under `test` or `local-e2e`. | Keeps the last 50 messages in memory for assertions and for `GET /api/test/v1/mail`. |

A production profile accepts `resend` and `smtp` and nothing else, because they are the only two that hand a
message to a provider. `log` and `capture` are each gated twice, by the property and by a profile expression, and
`scripts/deploy.sh` refuses them before a container is even started. A link in a log file is a usable credential,
which is why.

| Variable | Required | Notes |
|---|---|---|
| `QUICKDISH_MAIL_SENDER` | yes | `resend`, `smtp`, `log` or `capture`. |
| `QUICKDISH_MAIL_FROM` | with `resend` and `smtp` | The sender address, on a domain verified with the provider. With `resend` that is `update.quickdishhub.app`, for example `noreply@update.quickdishhub.app`. |
| `QUICKDISH_MAIL_FROM_NAME` | no | Display name beside the address. Defaults to `QuickDish`. |
| `QUICKDISH_MAIL_REPLY_TO` | no | Where a reply goes, for example a support mailbox. Sent to Resend as `reply_to`. |
| `QUICKDISH_MAIL_RESEND_API_KEY` | with `resend` | A secret, prefixed `re_`. Keep it in the secret store, never in an image or a commit. |
| `QUICKDISH_MAIL_RESEND_BASE_URL` | no | `https://api.resend.com` by default. Only set to point a test at a stub; https, or http on localhost. |
| `QUICKDISH_MAIL_HOST` | with `smtp` | Submission host, for example `smtp.provider.example`. |
| `QUICKDISH_MAIL_PORT` | no | `587` by default (STARTTLS). Use `465` with `QUICKDISH_MAIL_SSL=true`. |
| `QUICKDISH_MAIL_USERNAME` | no | Omit for a relay that needs no credential. |
| `QUICKDISH_MAIL_PASSWORD` | with a username | A secret. Keep it in the secret store, never in an image or a commit. |
| `QUICKDISH_MAIL_STARTTLS` | no | `true` by default, and then also required: a server that does not offer TLS fails instead of sending in the clear. |
| `QUICKDISH_MAIL_SSL` | no | `false` by default. One of STARTTLS and SSL is always on. |
| `QUICKDISH_STAFF_BASE_URL` | yes | The console origin the links point at: `<base>/invite` and `<base>/reset-password`. https, with no credentials, query or fragment. |

Each mode validates only its own settings: with `resend` the SMTP host, port and TLS flags are neither required
nor read, and with `smtp` the API key is not read. The API builds its own senders from these values and does not
read Spring Boot's `spring.mail.*` keys, so a missing host fails the boot with the name of the property rather
than a message about a missing bean.

Both senders put the same message on the wire: one recipient, the configured sender and display name, the
optional reply address, and both the plain-text and the HTML body, so every mail client can show the link. The
connect and read timeouts (`quickdish.mail.connect-timeout`, `quickdish.mail.read-timeout`, 10 seconds each)
apply to both; the write timeout is SMTP only.

### Pointing the stack at Resend

The verified sending domain is `update.quickdishhub.app`. **The `from` address must sit on it**: Resend answers a
`from` whose domain is not verified on the account with `403 validation_error`, and until a domain is verified an
account can only send to its own address at all.

1. Confirm `update.quickdishhub.app` shows as verified at <https://resend.com/domains>, or add the domain and
   publish the DNS records it asks for (SPF and DKIM) and wait for it.
2. Create an API key (prefixed `re_`) and put it in the deployment's secret store as
   `QUICKDISH_MAIL_RESEND_API_KEY`.
3. Set `QUICKDISH_MAIL_SENDER=resend` and `QUICKDISH_MAIL_FROM=noreply@update.quickdishhub.app`.
   `QUICKDISH_MAIL_FROM_NAME` stays `QuickDish`, so the header reads
   `QuickDish <noreply@update.quickdishhub.app>`.
4. Deploy. `scripts/deploy.sh` refuses production unless `QUICKDISH_MAIL_FROM` is set, the sender is `smtp` or
   `resend`, the chosen sender's own requirement is met, and `QUICKDISH_STAFF_BASE_URL` is https.
5. Invite yourself from the Staff screen and check the mail arrives with a working link.

For a smoke test without touching the verified domain, Resend's sandbox accepts `onboarding@resend.dev` as the
`from` and always delivers to `delivered@resend.dev`.

Resend allows 10 requests per second per team across all keys. One mail is one request and the dispatcher sends
each message once, so the limit is not a design concern here; a `429` is simply logged as a refusal and resent by
hand.

### Pointing the stack at an SMTP provider

1. Create a submission account with the provider and verify the sending domain.
2. Put the four required values and the password in the deployment's `.env` or secret store.
3. Deploy. `scripts/deploy.sh` refuses production unless `QUICKDISH_MAIL_SENDER=smtp`, `QUICKDISH_MAIL_FROM` and
   `QUICKDISH_MAIL_HOST` are set and `QUICKDISH_STAFF_BASE_URL` is https.
4. Invite yourself from the Staff screen and check the mail arrives with a working link.

### Link lifetimes

| Variable | Default | Bounds | Why |
|---|---|---|---|
| `QUICKDISH_INVITE_TTL` | `P7D` | 1 hour to 30 days | A cook hired on Monday may start on Friday. |
| `QUICKDISH_PASSWORD_RESET_TTL` | `PT1H` | 5 minutes to 24 hours | A reset answers "I am locked out right now". |

A member holds at most one live link per purpose: issuing a new one revokes the previous one in the same
transaction, so "resend invite" really does stop the older mail from working.

## Expected flow

1. An administrator invites someone, or asks for a reset, or a person uses "forgot password".
2. The member row and the link are stored in one transaction.
3. Only after that transaction commits is the message queued, so a mail is never sent about a change that rolled
   back.
4. Two in-process workers drain a bounded queue and hand each message to the sender.
5. A delivery failure never fails the API call: the member is listed as invited and the mail can be resent.

## Validation

| Check | Expectation |
|---|---|
| `quickdish.email.sent` (Prometheus, tagged by kind) | Rises by one per invitation or reset. |
| `quickdish.email.failures` | Stays at zero. Any increase means mail is not arriving. |
| `quickdish.email.rejected` | Stays at zero. An increase means the queue filled: the mail server is not keeping up. |
| Application log | `Email sent kind=STAFF_INVITE to=a***@example.com` per message. No subject, body, token, SMTP password or Resend API key is ever logged. |
| Readiness probe | Unaffected by mail. Ordering and payment do not depend on it, so a provider outage must never take the API out of the load balancer. |

## Troubleshooting

| Symptom | Cause | What to do |
|---|---|---|
| Boot fails with `quickdish.mail.sender is required` | The variable is unset. | Set it. In production it must be `resend` or `smtp`. |
| Boot fails with `quickdish.mail.sender must be smtp or resend under a production profile` | `log` or `capture` in production. | Set `resend` or `smtp`. The other two deliver nothing. |
| Boot fails with `quickdish.mail.host is required` | `smtp` with no host. | Set the submission host. |
| Boot fails with `quickdish.mail.resend-api-key is required` | `resend` with no key. | Put the key in the secret store and redeploy. |
| `ERROR Email delivery failed kind=... to=a***@...` | The provider refused or timed out. | Check the provider's status and the credentials, then resend from the Staff screen. The member is still listed as invited. |
| `WARN Resend refused a message kind=... to=a***@... status=403 error=validation_error` | The `from` is not on `update.quickdishhub.app`, or the domain is not verified. | Set `QUICKDISH_MAIL_FROM` to an address on the verified domain, or finish verification at <https://resend.com/domains>. |
| The same line with `status=401` or `status=403 error=restricted_api_key` | The API key is missing, revoked or scoped too narrowly. | Issue a new key in the Resend dashboard and update the secret store. |
| The same line with `status=429` or `status=5xx` | Resend's own rate limit or a provider outage. | Transient. Check <https://resend-status.com>, then resend from the Staff screen. |
| `ERROR Email dropped because the delivery queue is full` | 200 messages were already waiting. | The mail server is unreachable or very slow. Fix delivery, then resend. |
| A person says the link does not work | It is single use and expiring, and a resend revokes the previous one. | Send a new one. Every refusal is the same message on purpose: it reveals nothing about which accounts exist. |
| Mail arrives but the link points at the wrong host | `QUICKDISH_STAFF_BASE_URL` is wrong. | Set it to the console's own origin. It is never taken from a request header, so only this value can be wrong. |

Of a Resend refusal only the status and the provider's own error code are logged. The human message beside them
quotes the recipient's address back, so read the detail in the Resend dashboard rather than in our logs.

### Reading who changed whose access

The staff change log is written in the same transaction as the change, so it cannot disagree with what happened.
It has no screen in this release; read it with SQL:

```sql
select e.created_at, e.action, subject.email as subject, actor.email as actor,
       e.previous_roles, e.new_roles
from staff_change_events e
join staff_users subject on subject.restaurant_id = e.restaurant_id and subject.id = e.subject_user_id
left join staff_users actor on actor.restaurant_id = e.restaurant_id and actor.id = e.actor_user_id
where e.restaurant_id = (select id from restaurants where slug = 'casa-verde')
order by e.created_at desc
limit 50;
```

A null actor means the member acted for themselves: accepting an invitation, or asking for and completing a reset.

## Known issues / limitations
- Delivery is in-process and best effort. There is no durable outbox and no automatic retry: a failure is an
  `ERROR`, a counter, and a resend button. That is the right trade for two message kinds a human can resend.
- The queue and the capture buffer live in one API process's memory, which matches the V1 single-replica
  deployment.
- The link travels in the query string, so it would appear in an access log. Caddy is configured with no access
  log and the API never receives the link (the browser posts the token in a body). **If an access log is ever
  enabled, exclude `/invite` and `/reset-password`.**

## References
- `docs/staff-management-design.md` sections 5.2, 5.3 and 7
- `docs/runbooks/deployment.md`
- `docs/runbooks/rate-limiting.md` for the budgets the credential routes spend

## Change history
| Date | Change |
|---|---|
| 2026-12-07 | First version, with staff management and password reset. |
| 2026-12-16 | Added the `resend` sender: Resend's HTTP API as a second production-ready delivery mode beside `smtp`. |
