# Kitchen alerts, ticket printing and station routing — implementation summary

Branch `feat/kitchen-alerts`, base `aeb43fe912f469733e1748b46aca13b1dafb68a0`. Design:
`docs/kitchen-alerts-design.md`. Review: `.agents/tasks/kitchen-alerts/code-review.md`.

## 1. What shipped

- **New-order and cancellation alerts** on the kitchen board: a synthesized two-note chime, a card flash, a
  count badge on the "New" column, a `document.title` counter and an `aria-live` announcement.
- **Printed kitchen tickets** at `/kitchen/tickets/[orderId]`, filtered to one station, sized for a 58 mm or
  80 mm thermal roll or A4, marked `NEW TICKET` or `REPRINT`, carrying no money.
- **Station routing**: stations managed in Settings (`StationsCard`), one station per category, a board filter
  and a per-station ticket. Backed by `kitchen_stations` (migration `V29`) and `categories.station_id`.
- **New API surface**: `GET/POST/PUT/DELETE /api/staff/v1/kitchen/stations` and
  `GET /api/staff/v1/kitchen/orders/{orderId}`, contract-first with a regenerated client.

## 2. Decisions and why

The full decision log with rejected alternatives is §2 of the design (D1–D23). The ones that shape what a user
sees or an operator must configure:

| Decision | Reason |
|---|---|
| The chime is synthesized with Web Audio, not a bundled audio file (D1). | The board already holds an `AudioContext`; zero bundle bytes on a restaurant's phone network, and a `GainNode` gives the volume control for free. |
| Cancellation uses a distinct descending tone (D2). | A cook must tell "make this" from "stop making this" without looking up. |
| Device preferences live in `localStorage` under `qd.kitchen.prefs.v1` (D3). | Sound, volume, auto-print, paper size and the station filter are facts about one tablet, not about the restaurant. A server-side preference would give the wrong answer for one account on two devices. |
| Sound defaults to off, with an "Enable sound" prompt until a gesture resumes the context (D4), and a visible "Alerts muted"/"Alerts blocked" chip (D5). | Browsers suspend an `AudioContext` created without a gesture, so a stored "on" is a promise the browser has not yet allowed us to keep. Silence is indistinguishable from "no orders", so the muted state is stated on screen. |
| One alert per snapshot batch, not per order (D7). | A reconnect's catch-up snapshot can carry many missed orders; twenty chimes in a row is the thing a kitchen turns off. The badge keeps the count. |
| The cancellation alert fires on a cancelled-quantity increase, not a `CANCELLED` status (D22). | A refund never moves a paid order to `CANCELLED`; the quantity diff is the only signal that reaches both the refund and the staff-cancellation case. |
| The ticket is a dedicated route, not a dialog (D9), with paper size as a `?paper=` parameter rendered into `@page` (D10) and the station as a client-side `?station=` filter (D23). | `@page size` cannot be chosen by a media query and a thermal roll is not a media type. A route is also what auto-print loads in a hidden iframe and what a cold-tab reprint can reach. |
| "New" versus "Reprint" is a per-device capped list in `localStorage` (`qd.kitchen.printed.v1`), not a database audit row (D12). | A kitchen ticket is an operational note, not a financial document; the printing device is the only thing that knows a sheet came out. A print audit is backlogged. |
| The print is recorded *before* the dialog opens, so a cancelled dialog counts as printed. | The browser never tells a page whether a sheet came out. A second copy that claims to be new is worse for a cook holding two of them than one marked a reprint. |
| Station routing is cut to one station per category — no per-product station, no per-station queue (D14). | It covers the real case (a bar station is the drinks categories) with one assignment point and no precedence rule, and leaves `products.station_id` available as a purely additive follow-up. |
| The default station is `null`, called "Kitchen (default)" in the UI (D18). | The migration inserts nothing into any tenant, every existing category keeps its meaning, and there is no undeletable product-created row. |
| Deleting a station soft-deletes it and clears `categories.station_id` in the same transaction (D17). | A category must never reference a deleted station, and the default station is always a safe destination. |
| Station writes are `ADMIN`, reads are `ADMIN_OR_KITCHEN` (D16). | The board filter and the ticket header need the names; editing a station re-routes every order, which is catalog-grade authority. |
| The station join lives in `kitchen.StationQuery`, called as a port from `ordering` (D21). | `ordering` must not name another module's tables in hand-written SQL — the rule `ModuleBoundaryTest` exists to enforce, widened here to `kitchen_stations` and `categories`. |
| `localStorage` is allowed for this one file, by an explicit allow-list in `src/lib/server-boundary.test.ts`. | The repo-wide guardrail stays in force for every other file; the exception is one path with a comment stating why device preferences are not session data. |
| The ticket distinguishes a 404 from a recoverable failure, and only the recoverable branch gets a Retry button. | A 404 is final (cancelled, unpaid, another tenant); telling a cook to try again with nothing to press is worse than saying the ticket is gone. |

## 3. Environment variables

**None.** This work adds no environment variable, no feature flag and no configuration key. Everything new is
either per-device (`localStorage`) or per-restaurant data in the database.

## 4. Printing limitations

These are platform limits, not bugs, and the UI states them where a user would otherwise be misled.

- **The browser print dialog always appears.** A web page cannot send a document to a printer; it can only
  call `window.print()`, which opens the operating system dialog. Every ticket — manual or auto-printed —
  therefore needs one confirmation per sheet unless the browser is launched in kiosk-printing mode.
- **Auto-print needs Chrome's `--kiosk-printing` flag.** With the flag, Chrome prints to the default printer
  without a dialog, which is what makes the auto-print toggle useful on a kitchen tablet. Without it the
  toggle still works, but each arrival opens a dialog. The flag is per-browser-launch and per-device: it
  cannot be set from the application, so it is a deployment step for whoever sets up the tablet. The toggle's
  hint text says so rather than promising silent printing.
- **The print is recorded before the dialog resolves.** The browser does not report whether a sheet came out,
  so a cancelled dialog still marks the order printed and the next visit reads `REPRINT`.
- **Paper size is handled by writing a separate `@page` rule per size** (`58mm auto`, `80mm auto`, `A4`), chosen
  by the `?paper=` parameter, because `@page size` cannot be selected by a media query and a thermal roll is
  not a media type the browser knows. The on-screen width matches (58 mm / 80 mm / 210 mm) so the preview is
  the sheet.
- **The printer's own paper setting still wins.** If the driver is set to A4 and the ticket asks for 58 mm,
  the driver's size is what comes out; the roll width must be set once in the printer's own configuration.
- **No network or ESC/POS printing.** A truly silent ticket needs a local print agent, which is backlogged.

## 5. Residual gaps

### Review findings not fixed in this pass

The four HIGH/MEDIUM findings are fixed. The five NITs from the review are open:

- The ticket header prints `session.restaurantSlug` (`lola-rosas`) rather than the trade name, because
  `getRestaurantSettings` is `ADMIN`-only and a kitchen user cannot read the name today. Fixing it needs
  either a `KITCHEN`-readable name or the slug documented as intentional.
- `KitchenTicket` still reads `localStorage` and `Date.now()` in `useState` initialisers, so the ticket route
  hydrates with a server/client mismatch on those two values. The fix is to move `reprint` and `printedAt`
  into the mount effect.
- `KitchenBoard` never clears `printSrc`, so re-queuing the same ticket URL cannot fire `onLoad` and leaves
  the print slot held. The fix is to clear the src in `releasePrintSlot`.
- The contract declares `404 KitchenStationNotFound` on `listKitchenStations` and `409
  KitchenStationConflict` on `deleteKitchenStation`, neither of which the handlers can produce.
- `styles/kitchen-ticket.css` is imported by `globals.css`, so its `@media print` shell-hiding rules apply to
  every printed console page, not only the ticket route. They should be scoped the way `receipt-print.css`
  scopes its own.

### Known pre-existing failure, out of scope

`e2e/staff-management.spec.ts:57` fails on an axe colour-contrast violation against `--color-text-muted`, in
both browsers. It predates this branch, is tracked from the staff-management work, and no CSS added here
references that token.

### The e2e fixture token expires inside a long suite run

`e2e/global-setup.ts` logs in once and hands every spec the same access token, which the API issues for 15
minutes. A full `pnpm e2e` run now takes longer than that, so the specs that run last — `tenant-isolation` and
parts of `security` under WebKit — can answer `401` instead of their expected status. The cause is the fixture,
not the endpoints under test: the same specs pass when they run earlier in the order. The fix is for the
fixture to refresh the token (or re-login per spec file) and belongs to the e2e harness rather than to this
feature.

### The e2e web images must be rebuilt before the suite is believed

The `e2e` compose profile serves `apps/staff-web` and `apps/customer-web` from built images, not from source.
A suite run against containers built before a change reports failures that the code does not have. Run
`docker compose -p quickdish --profile e2e up -d --build staff-e2e customer-e2e` after any web change, before
`pnpm e2e`.

### Backlog carried from the design (§9)

Server-side ticket print audit; per-product station override; a real per-station queue; network/ESC-POS
printing through a local print agent; a per-station SSE subscription; cross-tab alert coordination; a
database-level station cap (a race can currently produce a thirteenth station); `Category.stationName` on the
category list.
