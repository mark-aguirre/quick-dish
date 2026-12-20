import Link from "next/link";
import { canAccessRoute } from "../../lib/staff-access";
import type { RoleHomeId, StaffProfile } from "../../lib/staff-access";
import { roleHomeScreen } from "./home-tiles";
import { LockScreenButton } from "./LockScreenButton";
import { ShiftStatusPill } from "./ShiftStatusPill";

/**
 * The tile launcher a cashier and the kitchen start their shift on: the heading, one large tile per job, and the
 * lock the person leaves the terminal with. The console shell around it already carries the brand and the account
 * menu, so the launcher adds only what the mockup puts below them.
 *
 * The shift pill appears only for a role that may open the shift screen; the kitchen has no drawer to report.
 */
export function RoleHome({ id, profile }: Readonly<{ id: RoleHomeId; profile: StaffProfile }>) {
  const screen = roleHomeScreen(id, profile.roles);
  return (
    <section className="qh-home" aria-labelledby="qh-home-title">
      <header className="qh-home__header">
        <div className="qh-home__copy">
          <h1 id="qh-home-title" className="qs-page__title qd-title-accent">{screen.title}</h1>
          <p className="qs-page__note">{screen.subtitle}</p>
        </div>
        {canAccessRoute(profile.roles, "shift") ? <ShiftStatusPill /> : null}
      </header>

      <ul className="qh-tiles">
        {screen.tiles.map((tile) => {
          const Icon = tile.icon;
          return (
            <li key={tile.id}>
              <Link className={`qh-tile qd-focusable${tile.primary ? " qh-tile--primary" : ""}`} href={tile.href}>
                <span className="qh-tile__icon" aria-hidden="true">
                  <Icon />
                </span>
                <span className="qh-tile__title">{tile.title}</span>
                <span className="qh-tile__subtitle">{tile.subtitle}</span>
              </Link>
            </li>
          );
        })}
      </ul>

      <footer className="qh-home__footer">
        <LockScreenButton />
      </footer>
    </section>
  );
}
