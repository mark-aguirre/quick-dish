# Explore demo — the public read-only demo sessions

> Never put passwords, keys or tokens in this document, in chat, or in git. The demo accounts' passwords live
> only in the secret store (Infisical in production) and in the server's `.env`.

The staff sign-in page can offer up to **three demo choices**: *Admin dashboard*, *Cashier terminal* and
*Kitchen display*. A visitor who picks one gets a real signed-in session in the demo restaurant — the admin
choice under `DEMO` alone, the cashier under `DEMO` plus `CASHIER`, the kitchen choice under `DEMO` plus
`KITCHEN` — and can open the areas that role set covers while changing nothing. The block is off unless an
operator turns it on, and each choice appears only when its own pair of variables resolves, so an operator can
offer one, two or all three.

This runbook covers enabling them, the variables, the secrets, rotation, and how to verify that read-only
really holds. Seeding the accounts and the data they browse is [`seed-demo-data.md`](seed-demo-data.md).

## What read-only actually means

Three independent layers, innermost first. Only the first is a guarantee; the other two are there so a visitor
is told what is happening instead of being shown an error.

1. **The API refuses the method, not the route.** A `DEMO` access token may use `GET`, `HEAD` and `OPTIONS`.
   Every `POST`, `PUT`, `PATCH` and `DELETE` under any path is answered `403`
   `urn:quickdish:problem:demo-read-only` by `DemoReadOnlyFilter`, before authorization is even consulted.
   `DemoReadOnlyFilter` matches **any role set that contains `DEMO`**, so the cashier and kitchen demo
   accounts, which carry a station role beside it, are refused on exactly the same terms. There is no
   allowlist of paths, so a write endpoint added next month is refused on the day it is written with nobody
   having to remember this feature. Signing out and refreshing still work: both are public operations that
   carry their token in the body rather than in an `Authorization` header, so they never reach a `DEMO`
   principal at all.
2. **The permission matrix decides what it may even read.** `StaffPermissions.DEMO_GRANTED` lists it, and
   `StaffPermissions.of(...)` **clamps any role set containing `DEMO` to `DEMO_GRANTED`**: a `DEMO` + `CASHIER`
   account gains the cashier screens' reads but never a permission outside that list. Three reads are
   deliberately refused because they are credentials rather than views: a table's or chair's QR code and a
   chair's ordering link all carry a live scene token, and the public ordering routes accept one with no staff
   token at all — so a visitor who could read them could place real diner orders. They need
   `TABLE_SCENE_READ`, which `CASHIER` does hold and the clamp therefore removes. The privacy access pack and
   the claim-evidence reads need `CLAIM_EVIDENCE_READ`, which no demo set holds either, which is also what
   keeps the decrypted claim holder's name out of reach.
3. **The console disables the controls** and maps a `demo-read-only` refusal to one sentence.

Two further facts worth knowing:

- **`DEMO` is not an assignable role.** A restaurant's own administrator naming it in an invitation or a role
  change is answered `400`, and it is absent from `StaffRoleName` in the published contract so no role picker
  offers it. The only way a `DEMO` account exists is the operator-only route the seed tool calls, and that
  route derives the role set from a fixed `experience` value server-side; the role names are never a field of
  the request.
- **The tenant is chosen on the server.** Each sign-in route sends the slug from server configuration, never
  from the request body, so a browser cannot ask for a demo session in a live tenant. Which experience a route
  signs in as is a constant of the route file, so no body, query or header can choose it either.

## Variables

All eight are read by **staff-web**, on the server, at request time. None is `NEXT_PUBLIC_`. The block appears
only when the flag is on and at least one choice resolves, and each individual choice appears only when both
of its own variables resolve, so a half-configured deployment hides that one choice rather than failing at the
click.

| Variable | Required | Value | If it is wrong |
| --- | --- | --- | --- |
| `QUICKDISH_DEMO_LOGIN_ENABLED` | no, default off | exactly `true` enables it | anything else leaves the whole block off |
| `QUICKDISH_DEMO_SLUG` | no, default `demo` | the demo restaurant's login slug | every choice is hidden |
| `QUICKDISH_DEMO_VISITOR_EMAIL` | for the Admin dashboard choice | the visitor account's email | that one choice is hidden |
| `QUICKDISH_DEMO_VISITOR_PASSWORD` | for the Admin dashboard choice | that account's password, 12–128 characters | that one choice is hidden |
| `QUICKDISH_DEMO_CASHIER_EMAIL` | for the Cashier terminal choice | the demo cashier's email | that one choice is hidden |
| `QUICKDISH_DEMO_CASHIER_PASSWORD` | for the Cashier terminal choice | that account's password, 12–128 characters | that one choice is hidden |
| `QUICKDISH_DEMO_KITCHEN_EMAIL` | for the Kitchen display choice | the demo kitchen account's email | that one choice is hidden |
| `QUICKDISH_DEMO_KITCHEN_PASSWORD` | for the Kitchen display choice | that account's password, 12–128 characters | that one choice is hidden |

A deployment that sets only the flag, the slug and the two visitor variables behaves exactly as it did before
the chooser existed: one choice, the admin one.

### Do not confuse these with the demo administrator's

`QUICKDISH_DEMO_EMAIL` and `QUICKDISH_DEMO_ADMIN_PASSWORD` already exist and belong to the demo
**administrator** — the owner account `scripts/seed-demo-data-playwright.mjs` signs in as to write the demo
data. They are a different account and a different secret. Setting `QUICKDISH_DEMO_VISITOR_EMAIL` to the
administrator's address would hand visitors an `ADMIN` session; each sign-in route checks that the role set it
received is exactly the one that experience expects and refuses with `503` if it is not, so the result is a
dead choice with a confusing error rather than a breach — but it is still wrong. `QUICKDISH_DEMO_SLUG` is
shared on purpose: it is the same restaurant.

## Enabling it

1. **Seed the demo accounts and the data.** See [`seed-demo-data.md`](seed-demo-data.md). In short, on the
   deployment host with the maintenance path open:

   ```powershell
   $env:QUICKDISH_OPERATOR_KEY = '<operator key>'
   $env:QUICKDISH_DEMO_ADMIN_PASSWORD = '<demo admin password>'
   $env:QUICKDISH_DEMO_VISITOR_PASSWORD = '<demo visitor password>'
   $env:QUICKDISH_DEMO_CASHIER_PASSWORD = '<demo cashier password>'
   $env:QUICKDISH_DEMO_KITCHEN_PASSWORD = '<demo kitchen password>'
   ./scripts/seed-demo-data.ps1 `
     -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp -WithActivity
   ```

   The summary names each account it created or updated and says "skipped" for every password it was not
   given, so leave out the accounts you do not want to offer.

2. **Put the same passwords in the secret store.** In production each demo password is an Infisical secret
   named exactly as the variable above — `QUICKDISH_DEMO_VISITOR_PASSWORD`,
   `QUICKDISH_DEMO_CASHIER_PASSWORD`, `QUICKDISH_DEMO_KITCHEN_PASSWORD` — in the same project and environment
   as the rest of the QuickDish server secrets, injected into the server's `.env` by the existing flow. The
   seed tool and staff-web read the same names, so there is one secret per account and one place to rotate it.

3. **Set the variables** in the server's `.env` and recreate staff-web so it picks them up:

   ```bash
   nano .env     # QUICKDISH_DEMO_LOGIN_ENABLED=true, the slug, and the email of each choice you offer;
                 # the passwords come from Infisical
   docker compose up -d --no-deps --force-recreate staff-web
   ```

4. **Verify.** Open the sign-in page: the choices are under the form, one per configured experience. Pick each
   one, confirm the banner says the session is read-only, and walk what it offers — the admin choice lands on
   the launcher, the cashier choice on the cashier terminal, the kitchen choice on the kitchen display. Then
   confirm the API really refuses a write: the browser's network tab should show `403` with
   `type: urn:quickdish:problem:demo-read-only` for any write the console lets through.

## Turning it off

Set `QUICKDISH_DEMO_LOGIN_ENABLED` to anything but `true` (or remove it) and recreate staff-web. Every choice
and all of its markup disappears; a disabled feature ships no hint that it exists. To drop a single choice,
clear that experience's own email and password instead: the choice is hidden and its route answers `404`. The
demo accounts stay in the demo tenant and can be left there — they can read only that tenant and write
nothing — or deactivated from the demo restaurant's own Staff screen.

## Rotating a demo password

There are now three secrets, one per account, and each rotates on its own. Rotation is two writes of the same
new value, in this order, because the window between them is a window where that choice does not work:

1. update the Infisical secret and re-run the seed tool's step for that account with the new value, which
   rewrites the account's password (here, the visitor's):
   ```powershell
   $env:QUICKDISH_DEMO_VISITOR_PASSWORD = '<new password>'
   ./scripts/seed-demo-data.ps1 -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp
   ```
   Use `QUICKDISH_DEMO_CASHIER_PASSWORD` or `QUICKDISH_DEMO_KITCHEN_PASSWORD` for the other two; a password the
   run is not given leaves that account untouched.
2. recreate staff-web so it reads the new value.

Between the two, that one choice answers `503` "The demo isn't available right now." and the API logs an
`ERROR` saying the demo account cannot sign in. The other choices and every existing demo session are
unaffected until their refresh token is used.

## Troubleshooting

| Symptom | Cause | Fix |
| --- | --- | --- |
| No choices at all on the sign-in page | the flag is not exactly `true`, the slug does not resolve, or no experience is fully configured | check the flag and the slug, then at least one email/password pair; the server logs a `WARN` naming the variable, never its value |
| One choice missing, the others present | that experience's own email or password does not resolve, so it is hidden and its route answers `404` | set both variables of that pair and recreate staff-web |
| A choice disappears when clicked | its route answered `404`: staff-web no longer has that pair, usually because the `.env` changed under a stale page | reload the sign-in page; if it stays away, check that pair |
| `503` "The demo isn't available right now." | that account cannot sign in: the seed never ran here for it, or the password was rotated on one side only | re-run the seeder for that account, then recreate staff-web |
| `503` and an `ERROR` that the configured demo account is not read-only | that experience's email points at an account whose roles are not the expected set — usually the administrator, or the visitor behind the cashier variables | point each variable at its own account and re-seed with the matching experience |
| `429` with a `Retry-After` | the per-IP sign-in window (10 per 15 minutes), shared across the choices | wait it out; it is per address, not global |
| A console screen shows "Demo is read-only." | working as designed: a write slipped past a disabled control | nothing to fix |
| A console screen shows a bare error instead | that screen does not map `demo-read-only` yet | report it; the mapping is one line per screen |
| The demo's data looks thin or stale | the activity stage has not been run here, or a day's orders have aged out of the default report range | re-run with `-WithActivity` |

## Related

- [`seed-demo-data.md`](seed-demo-data.md) — the demo accounts and the demo data
- [`tenant-onboarding.md`](tenant-onboarding.md) — opening and closing the operator maintenance path
- [`self-hosted-ubuntu-deployment.md`](self-hosted-ubuntu-deployment.md) — the server `.env` and recreating a service
