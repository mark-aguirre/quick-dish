# QuickDish Staff Sign-in Redesign Implementation Plan

> **For agentic workers:** Steps use checkbox (`- [ ]`) syntax for tracking. Implement in order; each task leaves the app buildable.

**Goal:** Re-present `apps/staff-web/src/app/login` as a two-column brand/sign-in split with the supplied artwork, without touching authentication behavior.

**Architecture:** Presentation only. `page.tsx` keeps its session redirect, `searchParams` handling and demo gating; `LoginForm.tsx` keeps its state, validation and `POST /api/auth/login`; `ExploreDemoButton.tsx` is not modified at all and is restyled from CSS. New styling lives in a new `src/styles/login.css` scoped under a new `.qs-signin` root, so the `.qs-login` rules shared by `/forgot-password`, `/invite`, `/reset-password` and `/signup` keep working unchanged.

**Tech stack:** Next 16 App Router, React 19, plain BEM-ish CSS in `apps/staff-web/src/styles/*` imported from `src/app/globals.css`, tokens from `@quickdish/ui/tokens.css`, `next/image`, `lucide-react` (already a dependency), Vitest + Testing Library, Playwright for the browser checks.

## Preserved contracts (do not change)

- `POST /api/auth/login` with body `{ restaurantSlug, email, password }`, `credentials: "same-origin"`, success -> `router.replace("/")` + `router.refresh()`; status-to-message map in `LoginForm.tsx` (`400/401`, `403`, `429`, default).
- Field `name` attributes `restaurantSlug`, `email`, `password`; `required`; `type="email"` / `type="password"`; `autoComplete` `username` / `current-password`; `autoCapitalize="none"`, `spellCheck={false}`; `<form method="post" noValidate>`.
- Client validation: empty-trim check before fetch, per-field messages from `REQUIRED_MESSAGES`, focus the first missing field, clear a field error on change.
- `initialValues` prefill from `staffLoginDefaults()`/`?code=`, the `?session=ended` and `?welcome=1`/`?reset=1` notices, the signed-in redirect via `getStaffSession()` + `homePathFor()`, and `demoLoginEnabled()` gating the demo button server-side.
- Accessible names used by E2E: button `Sign in`, labels `Restaurant code` / `Email` / `Password`, button `Explore demo`, link `Create a restaurant account` -> `/signup`, forgot link href `/forgot-password[?code=…]`, failure surfaced as `role="alert"`.
- `@quickdish/ui` `Button`/`Field` and `packages/ui/src/styles/tokens.css` stay untouched (the ui package has its own contrast tests); the brief's colors are added as local custom properties inside `.qs-signin`.

**Deliberate copy/selector changes** (presentation, so the matching assertions move with them): H1 `Sign in to QuickDish Staff` -> `Sign in to QuickDish`; forgot link `Forgot your password?` -> `Forgot password?`; busy button label `Signing in` -> `Signing in...`; brand image `quickdish-mascot.webp` -> `/auth/quickdish-icon.png`. The busy button keeps `aria-busy`/`aria-disabled` (the shared `Button` deliberately avoids `disabled` to keep focus) — that is the "disabled loading state" as implemented here.

**Asset mapping** (`.data/Login`, all 1024x1024 PNG) into `apps/staff-web/public/auth/` (the app's Next `public/` root; URL stays `/auth/...`):

| Source | Destination | Use | Alt |
| --- | --- | --- | --- |
| `Designer (4).png` | `quickdish-icon.png` | wordmark mark | `alt=""` (decorative, next to the word "QuickDish") |
| `Designer (5).png` | `hero-counter.png` | left-panel hero | informative, e.g. "QuickDish mascot at the pass counter" |
| `Designer (6).png` | `pattern-butter.png` | left-panel tile | CSS `background-image` on a decorative layer |

---

- [x] 1. Copy the three supplied PNGs into `apps/staff-web/public/auth/` under their mapped names (binary copy, no re-encoding).
      Files: `apps/staff-web/public/auth/quickdish-icon.png`, `apps/staff-web/public/auth/hero-counter.png`, `apps/staff-web/public/auth/pattern-butter.png`
      Verify: `pnpm --filter @quickdish/staff-web build` still succeeds and the three files are 1024x1024 PNGs at the paths above.

- [x] 2. Create `apps/staff-web/src/styles/login.css` and add one `@import "../styles/login.css";` line to `globals.css` after the existing style imports.
      Scope everything under a new `.qs-signin` root: local custom properties (`#0F4D3A`, `#F9D96A`, `#FFF4C9`, `#DDF2E3`, `#FFFDF8`, peach `#F9B49A`, orange `#F57C1F`), the >=1024px `46% / 54%` grid with `100dvh` and ~16px inset, the pale-yellow panel (24-28px radius, `pattern-butter.png` as a low-opacity decorative layer), the cream right pane with a 380px max-width centered column, the mint `STAFF PORTAL` pill, 48px / 12px-radius / 1.5px mint-border inputs with a 2px dark-green focus ring plus offset, the butter-yellow primary and mint secondary button overrides (`.qs-signin .qd-button--primary` / `--secondary`), the `OR` divider (uppercase the existing `.qs-demo-start__divider` text with `text-transform`), the password-toggle button (>=44px target), a below-1024px single column with 20-24px side padding and the panel collapsed to a slim header, and a `@media (prefers-reduced-motion: reduce)` block for any transition added here. Do not edit the `.qs-login` rules in `staff.css`.
      Files: `apps/staff-web/src/styles/login.css`, `apps/staff-web/src/app/globals.css`
      Verify: `pnpm --filter @quickdish/staff-web lint` and `pnpm --filter @quickdish/staff-web build` pass.

- [x] 3. Rewrite the markup of `LoginPage` (its server logic above the `return` stays byte-identical): a `.qs-signin` main holding the left brand panel (wordmark with `next/image` `quickdish-icon.png` 40x40 `alt=""` + "QuickDish", centered `hero-counter.png` with explicit width/height and informative alt, headline "Ready for service?" and "Orders, tables, and kitchen updates in one place.") and the right column in order: mint `STAFF PORTAL` pill, `<h1>Sign in to QuickDish</h1>`, subheading "Enter your details to open your restaurant workspace.", `<LoginForm …>` with the same props, the `demoLoginEnabled()`-gated `<ExploreDemoButton />`, and the footer "New to QuickDish? Create a restaurant account" linking to `/signup`. Drop the `no-img-element` eslint-disable with the old `<img>`.
      Files: `apps/staff-web/src/app/login/page.tsx`
      Verify: `pnpm --filter @quickdish/staff-web typecheck` and `pnpm --filter @quickdish/staff-web lint` pass.

- [x] 4. Update `LoginForm` presentation only: add the three placeholders ("e.g. casa-verde", "you@restaurant.com", "Enter your password"), wrap the password `Field` in a relative container with a `type="button"` toggle carrying `aria-label` ("Show password" / "Hide password") and `aria-pressed`, switching the input between `password` and `text` via local state and rendering `Eye`/`EyeOff` from `lucide-react` with `aria-hidden="true" focusable="false"` (the `DemoBanner.tsx` pattern); move the "Forgot password?" link above the submit button, right-aligned; change the busy label to "Signing in...". Keep `values`, `fieldErrors`, `failure`, `submitting`, the fetch call, the focus handling and the `forgotHref` computation exactly as they are.
      Files: `apps/staff-web/src/components/LoginForm.tsx`
      Verify: `pnpm --filter @quickdish/staff-web test -- src/components/LoginForm.test.tsx` — the unchanged behavior tests still pass except the two renamed-copy assertions fixed in task 5.

- [x] 5. Move the presentation assertions and add the new interaction coverage: in `LoginForm.test.tsx` update the busy-state name to "Signing in..." and the forgot link name to "Forgot password?", and add tests for the password toggle (initial `type="password"` and `aria-pressed="false"`, after click `type="text"` and `aria-pressed="true"`, accessible label present) and for the three placeholders; in `page.test.tsx` expect `img[src*="quickdish-icon"]`, heading `Sign in to QuickDish`, the "STAFF PORTAL" pill and the subheading, keeping the redirect, prefill, notice and no-credentials tests untouched.
      Files: `apps/staff-web/src/components/LoginForm.test.tsx`, `apps/staff-web/src/app/login/page.test.tsx`
      Verify: `pnpm --filter @quickdish/staff-web test` — whole staff-web suite green.

- [x] 6. Update the one E2E selector that names the old link copy: `page.getByRole("link", { name: "Forgot your password?" })` becomes "Forgot password?".
      Files: `e2e/staff-management.spec.ts` (line 140)
      Verify: `npx tsc --noEmit -p tsconfig.json` is not wired for `e2e/`; instead confirm no other occurrence remains — `Select-String -Path e2e\*.ts,e2e-live\*.ts -Pattern 'Forgot your password'` returns nothing — then run task 7's E2E check.

- [x] 7. Run the repository gate and the browser checks, then write the changed-file summary.
      Files: none (verification only)
      Verify, in order: `pnpm --filter @quickdish/staff-web lint`; `pnpm --filter @quickdish/staff-web typecheck`; `pnpm --filter @quickdish/staff-web test`; `pnpm --filter @quickdish/staff-web build`; `pnpm scan:secrets`. Then start the app (`pnpm --filter @quickdish/staff-web dev`, or the Compose E2E stack per README "Development") and open `/login` with Playwright at 1440x900, 1366x768, 1024x768 and 390x844: at >=1024px assert the two-column split with no vertical scrolling at 1366x768, at 390px assert a single centered column with the panel collapsed and every control >=44px tall, and in both assert visible focus walking the tab order (code -> email -> password -> toggle -> forgot -> Sign in -> Explore demo -> create account), the toggle flipping the field type, the submit showing "Signing in..." with `aria-busy="true"`, and an empty submit producing the three inline `aria-describedby` errors. If the Compose stack is available, also run `pnpm e2e -- e2e/staff-management.spec.ts --project=chromium` (it exercises `/login` and runs axe); if it is not, record that as a limitation rather than skipping the manual viewport pass.

## Digest

| File | Block to change | Covered by | Verified today |
| --- | --- | --- | --- |
| `apps/staff-web/src/app/login/page.tsx` (57 lines) | `export default async function LoginPage({ searchParams })` — keep lines 14-29 (session redirect, `searchParams`, `staffLoginDefaults`, `initialValues`, `confirmation`), replace the JSX at lines 30-56 | `src/app/login/page.test.tsx` | read in full; suite commands below |
| `apps/staff-web/src/components/LoginForm.tsx` (169 lines) | JSX `return` at lines 97-168 (`<Field>` x3, `<Button type="submit" loading={submitting}>`, `.qs-auth-switch` forgot link) plus one `useState` for password visibility; lines 1-96 (constants, `messageFor`, state, `update`, `submit`, `forgotHref`) unchanged | `src/components/LoginForm.test.tsx` | read in full |
| `apps/staff-web/src/components/ExploreDemoButton.tsx` | not modified — restyled through `.qs-demo-start`, `.qs-demo-start__divider` (aria-hidden "or", uppercased in CSS), `.qs-demo-start__note` | no test file today | read in full |
| `apps/staff-web/src/app/globals.css` | the `@import` list, lines 1-26 — add `login.css` | — | read in full |
| `apps/staff-web/src/styles/login.css` | new file | — | — |
| `apps/staff-web/src/styles/staff.css` (67 KB) | leave as is; `.qs-login` (line 303), the themed override block (line 2216) and the `max-width: 720px` block (line 2619) are shared with `/forgot-password`, `/invite`, `/reset-password`, `/signup`; theme tokens live at lines 692-755 (`--qs-font-display: "Baloo 2"`, `--qd-font-sans: "Nunito"`, `--color-*`) | the other auth pages' tests | read the three `.qs-login` regions and the token block |
| `apps/staff-web/public/auth/*.png` | three new files copied from `.data/Login` | — | sources confirmed 1024x1024 PNG and visually identified |
| `apps/staff-web/src/app/login/page.test.tsx` (82 lines) | first test (mascot `img` src, H1 name) | itself | read in full |
| `apps/staff-web/src/components/LoginForm.test.tsx` (169 lines) | "shows a busy state…" (button name `Signing in`) and "carries the typed restaurant code…" (link name `Forgot your password?`) | itself | read in full |
| `e2e/staff-management.spec.ts` | line 140 link name | Playwright, needs the Compose stack | grepped every `e2e`/`e2e-live` login selector: only this one names the forgot link |

Commands discovered (README "Development" / root `package.json`): `pnpm lint`, `pnpm typecheck`, `pnpm test`, `pnpm build`, `pnpm scan:secrets`, `pnpm e2e` (needs `docker compose --profile e2e up -d --build` and `pnpm e2e:install`); per package, `pnpm --filter @quickdish/staff-web <lint|typecheck|test|build>` (Vitest + jsdom, config at `apps/staff-web/vitest.config.ts`). `pnpm` resolves on PATH (12.21.0). No screenshot/visual-regression harness exists; `scripts/marketing/record-ad-footage.mjs` is the only Playwright screenshot code and it targets the marketing flow, so the viewport pass in task 7 is a manual/ad-hoc Playwright check.

## Change made during implementation, beyond the plan

- `src/proxy.ts` matcher: the session gate excluded `assets/` but not `auth/`, so a signed-out visitor's
  requests for `/auth/*.png` (including the ones `next/image` makes internally) were 307-redirected to
  `/login` and all three images rendered broken. The negative lookahead now also excludes
  `auth/[^/]+\.png` — by file name, not by prefix, so a future `/auth/...` route still meets the gate.
  `src/proxy.test.ts` asserts the three artwork paths are exempt while `/auth/tokens`,
  `/auth/secret/report.png` and `/api/auth/login` are not. No other authentication logic changed.

## Review round 1 fixes (presentation only, all in `login.css`)

1. Focus ring no longer sets `border-radius: 4px`, so a focused control keeps its 12px corners.
2. Desktop tracks are `calc(46% - 8px) calc(54% - 8px)`, so the two tracks plus the 16px gap fit the padded
   content box: the right 16px page inset is back and the form column is centred in its pane (measured 0.0px off).
3. The pattern tile is requested through Next's image optimizer
   (`url("/_next/image?url=%2Fauth%2Fpattern-butter.png&w=384&q=75")`) instead of the raw 1024px PNG. A CSS
   background cannot use `next/image`, and the supplied file must ship byte-identical at `/auth/pattern-butter.png`,
   so the optimizer URL is the way this layer gets an optimized 384px copy. The three PNGs stay as delivered.
4. Pattern opacity raised from `0.12` to `0.45`, inside the requested 40-60%. Worst-case contrast of `#0F4D3A`
   over the darkest tile pixel composited at 0.45 over `#FFF4C9` is 7.6:1, so AA still holds on the panel copy.
5. The reveal toggle no longer uses `top: 30px`. `.qs-signin__password` is a grid, the field inside it is
   `display: contents`, and the button shares the input's grid cell (`grid-row: 2`, `justify-self: end`), so it
   tracks the input box through label wrapping, text zoom and an inline error (measured 0.0px off centre both
   with and without the error shown).
6. `apps/staff-web/next-env.d.ts` restored; it is generated churn that flips between the `dev` and build variants.

## Review round 2 fixes

1. Input border darkened from `#9ccdb0` to `#5e9179` (3.62:1 on the white fill, 3.58:1 on the cream pane), so the
   field's only visual boundary meets WCAG 1.4.11. Still reads as mint-green.
2. Favicon fallback added as `apps/staff-web/src/app/icon.png`, a 64px copy of the supplied pot icon; Next emits the
   `<link rel="icon">` itself, so `layout.tsx` metadata stays untouched. A 1.4 MB `metadata.icons` entry pointing at the
   source PNG was rejected as the alternative.
3. The brand panel's `Ready for service?` is a styled `<p class="qs-signin__headline">` instead of an `<h2>`, so the
   first heading in DOM order is the page `<h1>`. The section's `aria-labelledby` still points at it (a `<p>` is a valid
   label target).
4. `.qs-signin__pattern` references `/auth/pattern-butter-320.png`, a tile pre-scaled to the 320px it renders at,
   instead of a hand-written `/_next/image?...` URL. No coupling to an internal endpoint or to the default `imageSizes`.
5. The hero may shrink (`flex: 0 1 auto; min-height: 0`) and the panel is `overflow: hidden auto` above 1024px, so an
   enlarged root font size on a wide display can no longer clip the tagline with no scroll path.
6. The `display: contents` dependency on `@quickdish/ui`'s `Field` markup is now documented on both sides: a layout
   contract in `Field.tsx`'s doc comment and a pointer to it in `login.css`.

### Findings not actioned

- **Downscaling the three supplied PNGs** (4.47 MB) conflicts with the standing instruction to copy the supplied assets
  byte-identically under their required names. They ship as delivered; `next/image` still optimizes delivery, and the
  pattern tile — the only one a CSS background had to download whole — now has a 135 KB pre-scaled copy alongside it.
- **Commit history** — the earlier UI commit (`dfae21c`, message `-`, bundled with unrelated user work) is already on
  `origin/main` and cannot be rewritten safely. This round lands as its own labelled commit.

## Limitations and non-goals

- `public/auth/` resolves to `apps/staff-web/public/auth/`; there is no repository-root `public/`.
- The favicon fallback mentioned in the asset notes is out of scope: `apps/staff-web/src/app/layout.tsx` metadata is untouched.
- The supplied PNGs are 1.3-1.8 MB each and are shipped as delivered; `next/image` optimizes them on request and no image-processing dependency is added.
- The `Restaurant code` hint ("The short code your restaurant uses, such as casa-verde.") stays, so its `aria-describedby` wiring and the existing accessible-description assertions keep working.
