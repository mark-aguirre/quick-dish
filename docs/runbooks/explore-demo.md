# Explore demo — the public read-only demo session

> Never put passwords, keys or tokens in this document, in chat, or in git. The demo visitor's password lives
> only in the secret store (Infisical in production) and in the server's `.env`.

The staff sign-in page can offer an **Explore demo** button. A visitor who clicks it gets a real signed-in
session in the demo restaurant under the `DEMO` role: they can open every area of the console and change
nothing. It is off unless an operator turns it on.

This runbook covers enabling it, the variables, the secret, rotation, and how to verify that read-only really
holds. Seeding the account and the data it browses is [`seed-demo-data.md`](seed-demo-data.md).

## What read-only actually means

Three independent layers, innermost first. Only the first is a guarantee; the other two are there so a visitor
is told what is happening instead of being shown an error.

1. **The API refuses the method, not the route.** A `DEMO` access token may use `GET`, `HEAD` and `OPTIONS`.
   Every `POST`, `PUT`, `PATCH` and `DELETE` under any path is answered `403`
   `urn:quickdish:problem:demo-read-only` by `DemoReadOnlyFilter`, before authorization is even consulted.
   There is no allowlist of paths, so a write endpoint added next month is refused on the day it is written
   with nobody having to remember this feature. Signing out and refreshing still work: both are public
   operations that carry their token in the body rather than in an `Authorization` header, so they never reach
   a `DEMO` principal at all.
2. **The permission matrix decides what it may even read.** `StaffPermissions.DEMO_GRANTED` lists it. Three
   reads are deliberately refused because they are credentials rather than views: a table's or chair's QR code
   and a chair's ordering link all carry a live scene token, and the public ordering routes accept one with no
   staff token at all — so a visitor who could read them could place real diner orders. They need
   `TABLE_SCENE_READ`, which `DEMO` does not hold. The privacy access pack and the claim-evidence reads need
   `CLAIM_EVIDENCE_READ`, which it does not hold either, which is also what keeps the decrypted claim holder's
   name out of reach.
3. **The console disables the controls** and maps a `demo-read-only` refusal to one sentence.

Two further facts worth knowing:

- **`DEMO` is not an assignable role.** A restaurant's own administrator naming it in an invitation or a role
  change is answered `400`, and it is absent from `StaffRoleName` in the published contract so no role picker
  offers it. The only way a `DEMO` account exists is the operator-only route the seed tool calls.
- **The tenant is chosen on the server.** The sign-in route sends the slug from server configuration, never
  from the request body, so a browser cannot ask for a demo session in a live tenant.

## Variables

All four are read by **staff-web**, on the server, at request time. None is `NEXT_PUBLIC_`. The button appears
only when every one of them resolves, so a half-configured deployment hides the feature rather than failing at
the click.

| Variable | Required | Value | If it is wrong |
| --- | --- | --- | --- |
| `QUICKDISH_DEMO_LOGIN_ENABLED` | no, default off | exactly `true` enables it | anything else leaves it off |
| `QUICKDISH_DEMO_SLUG` | no, default `demo` | the demo restaurant's login slug | the button is hidden |
| `QUICKDISH_DEMO_VISITOR_EMAIL` | yes, when enabled | the visitor account's email | the button is hidden |
| `QUICKDISH_DEMO_VISITOR_PASSWORD` | yes, when enabled | that account's password, 12–128 characters | the button is hidden |

### Do not confuse these with the demo administrator's

`QUICKDISH_DEMO_EMAIL` and `QUICKDISH_DEMO_ADMIN_PASSWORD` already exist and belong to the demo
**administrator** — the owner account `scripts/seed-demo-data-playwright.mjs` signs in as to write the demo
data. They are a different account and a different secret. Setting `QUICKDISH_DEMO_VISITOR_EMAIL` to the
administrator's address would hand visitors an `ADMIN` session; the sign-in route checks that the session it
received really is a `DEMO` one and refuses with `503` if it is not, so the result is a dead button with a
confusing error rather than a breach — but it is still wrong. `QUICKDISH_DEMO_SLUG` is shared on purpose: it is
the same restaurant.

## Enabling it

1. **Seed the visitor account and the data.** See [`seed-demo-data.md`](seed-demo-data.md). In short, on the
   deployment host with the maintenance path open:

   ```powershell
   $env:QUICKDISH_OPERATOR_KEY = '<operator key>'
   $env:QUICKDISH_DEMO_ADMIN_PASSWORD = '<demo admin password>'
   $env:QUICKDISH_DEMO_VISITOR_PASSWORD = '<demo visitor password>'
   ./scripts/seed-demo-data.ps1 `
     -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp -WithActivity
   ```

   The summary names the visitor account it created or updated.

2. **Put the same password in the secret store.** In production the demo visitor's password is an Infisical
   secret named `QUICKDISH_DEMO_VISITOR_PASSWORD`, in the same project and environment as the rest of the
   QuickDish server secrets, injected into the server's `.env` by the existing flow. The seed tool and
   staff-web read the same name, so there is one secret and one place to rotate it.

3. **Set the four variables** in the server's `.env` and recreate staff-web so it picks them up:

   ```bash
   nano .env     # QUICKDISH_DEMO_LOGIN_ENABLED=true, the slug, the visitor email; the password comes from Infisical
   docker compose up -d --no-deps --force-recreate staff-web
   ```

4. **Verify.** Open the sign-in page: the button is under the form. Click it, confirm the banner says the
   session is read-only, and walk the sidebar. Then confirm the API really refuses a write — the browser's
   network tab should show `403` with `type: urn:quickdish:problem:demo-read-only` for any write the console
   lets through.

## Turning it off

Set `QUICKDISH_DEMO_LOGIN_ENABLED` to anything but `true` (or remove it) and recreate staff-web. The button and
its markup disappear; a disabled feature ships no hint that it exists. The visitor account stays in the demo
tenant and can be left there — it can read only that tenant and write nothing — or deactivated from the demo
restaurant's own Staff screen.

## Rotating the visitor's password

Rotation is two writes of the same new value, in this order, because the window between them is a window where
the button does not work:

1. update the Infisical secret and re-run the seed tool's visitor step with the new value, which rewrites the
   account's password:
   ```powershell
   $env:QUICKDISH_DEMO_VISITOR_PASSWORD = '<new password>'
   ./scripts/seed-demo-data.ps1 -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp
   ```
2. recreate staff-web so it reads the new value.

Between the two, clicking the button answers `503` "The demo isn't available right now." and the API logs an
`ERROR` saying the demo account cannot sign in. Existing demo sessions are unaffected until their refresh
token is used.

## Troubleshooting

| Symptom | Cause | Fix |
| --- | --- | --- |
| No button on the sign-in page | one of the four variables does not resolve | check all four; the server logs a `WARN` naming the variable, never its value |
| `503` "The demo isn't available right now." | the visitor account cannot sign in: the seed never ran here, or the password was rotated on one side only | re-run the visitor step, then recreate staff-web |
| `503` and an `ERROR` that the configured demo account is not read-only | `QUICKDISH_DEMO_VISITOR_EMAIL` points at an account that is not `DEMO` — usually the administrator | point it at the visitor's address |
| `429` with a `Retry-After` | the per-IP sign-in window (10 per 15 minutes) | wait it out; it is per address, not global |
| A console screen shows "Demo is read-only." | working as designed: a write slipped past a disabled control | nothing to fix |
| A console screen shows a bare error instead | that screen does not map `demo-read-only` yet | report it; the mapping is one line per screen |
| The demo's data looks thin or stale | the activity stage has not been run here, or a day's orders have aged out of the default report range | re-run with `-WithActivity` |

## Related

- [`seed-demo-data.md`](seed-demo-data.md) — the visitor account and the demo data
- [`tenant-onboarding.md`](tenant-onboarding.md) — opening and closing the operator maintenance path
- [`self-hosted-ubuntu-deployment.md`](self-hosted-ubuntu-deployment.md) — the server `.env` and recreating a service
