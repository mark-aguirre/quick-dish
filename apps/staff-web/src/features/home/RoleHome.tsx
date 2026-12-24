import { ChevronRight } from "lucide-react";
import Link from "next/link";
import type { ReactNode } from "react";
import { canAccessRoute } from "../../lib/staff-access";
import type { RoleHomeId, StaffProfile, StaffRole } from "../../lib/staff-access";
import { roleHomeScreen } from "./home-tiles";
import { LockScreenButton } from "./LockScreenButton";
import { RoleMenu } from "./RoleMenu";
import { ShiftStatusPill } from "./ShiftStatusPill";
import { TileIcon } from "./TileIcon";

const HOME_ROLE: Readonly<Record<RoleHomeId, StaffRole>> = { cashier: "CASHIER", kitchen: "KITCHEN" };

/**
 * One launcher's copy and tiles, without any page chrome. Separate from {@link RoleHome} so a screen that shows
 * more than one launcher — the read-only demo, which belongs to neither station and is offered both — can stack
 * them inside a single `main` and a single heading outline, instead of nesting two complete pages.
 *
 * `headingId` and `headingLevel` are the caller's, because only the caller knows the outline the section lands in.
 */
export function RoleHomeTiles({ id, roles, headingId = "qh-home-title", headingLevel = 1 }: Readonly<{
  id: RoleHomeId;
  roles: readonly StaffRole[];
  headingId?: string;
  headingLevel?: 1 | 2;
}>) {
  const screen = roleHomeScreen(id, roles);
  const Heading = headingLevel === 1 ? "h1" : "h2";

  return (
    <section className="qh-home__section" aria-labelledby={headingId}>
      <div className="qh-home__copy">
        <p className="qh-home__eyebrow">{screen.eyebrow}</p>
        <Heading id={headingId} className="qh-home__title">{screen.title}</Heading>
        <p className="qh-home__subtitle">{screen.subtitle}</p>
      </div>
      <ul className="qh-tiles">
        {screen.tiles.map((tile) => (
          <li key={tile.id}>
            <Link className={`qh-tile qd-focusable${tile.primary ? " qh-tile--primary" : ""}`} href={tile.href}>
              <span className="qh-tile__icon">
                <TileIcon name={tile.icon} />
              </span>
              <span className="qh-tile__text">
                <span className="qh-tile__title">{tile.title}</span>
                <span className="qh-tile__subtitle">{tile.subtitle}</span>
              </span>
              <ChevronRight className="qh-tile__chevron" size={22} strokeWidth={2.2} aria-hidden="true" focusable="false" />
            </Link>
          </li>
        ))}
      </ul>
    </section>
  );
}

/**
 * The whole screen a cashier and the kitchen start their shift on. It stands in for the console shell, so there is
 * no sidebar: the brand, the shift pill and the role menu sit in a top bar, one tile per job (icon, job, hint,
 * chevron) fills the page, and the lock the person leaves the terminal with sits at the bottom. The pages behind the
 * tiles open in `TerminalShell`, which shares this top bar.
 *
 * The shift pill appears only for a role that may open the shift screen; the kitchen has no drawer to report.
 *
 * `banner` is for a caller that has something to say about the whole session — the read-only demo says what
 * this one is and how to leave it — and renders as the first thing inside the main region.
 */
export function RoleHome({ id, profile, restaurantSlug, banner }: Readonly<{ id: RoleHomeId; profile: StaffProfile; restaurantSlug: string; banner?: ReactNode }>) {
  const role = HOME_ROLE[id];

  return (
    <div className="qh-shell">
      <a className="qs-skip qd-focusable" href="#main">
        Skip to content
      </a>
      <header className="qh-bar">
        <p className="qh-brand">
          {/* The mascot is a pre-optimized local asset; a plain image also works in the standalone container. */}
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src="/assets/quickdish/brand/quickdish-mascot.webp" width="56" height="56" alt="" />
          <span className="qh-brand__name">QuickDish</span>
        </p>
        <div className="qh-bar__actions">
          {canAccessRoute(profile.roles, "shift") ? <ShiftStatusPill /> : null}
          <RoleMenu role={role} displayName={profile.displayName} email={profile.email} restaurantSlug={restaurantSlug} />
        </div>
      </header>
      <main id="main" className="qh-home" tabIndex={-1} aria-labelledby="qh-home-title">
        {banner}
        <RoleHomeTiles id={id} roles={profile.roles} />
        <footer className="qh-home__footer">
          <LockScreenButton displayName={profile.displayName} />
        </footer>
      </main>
    </div>
  );
}
