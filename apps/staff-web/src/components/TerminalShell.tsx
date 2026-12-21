import Link from "next/link";
import type { ReactNode } from "react";
import { RoleMenu } from "../features/home/RoleMenu";
import type { RoleHomeId, StaffProfile, StaffRole } from "../lib/staff-access";
const HOME_ROLE: Readonly<Record<RoleHomeId, StaffRole>> = { cashier: "CASHIER", kitchen: "KITCHEN" };
/**
 * The frame for a cashier or kitchen person on every page behind the tile home. It has no sidebar: a slim top bar
 * with a Home link back to the tiles and the role menu, then the page.
 */
export function TerminalShell({ id, profile, restaurantSlug, children }: Readonly<{ id: RoleHomeId; profile: StaffProfile; restaurantSlug: string; children: ReactNode }>) {
  return (
    <div className="qh-shell">
      <a className="qs-skip qd-focusable" href="#main">
        Skip to content
      </a>
      <header className="qh-bar">
        <Link className="qh-brand qd-focusable" href="/home" aria-label="QuickDish home">
          {/* The mascot is a pre-optimized local asset; a plain image also works in the standalone container. */}
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src="/assets/quickdish/brand/quickdish-mascot.webp" width="56" height="56" alt="" />
          <span className="qh-brand__name">QuickDish</span>
        </Link>
        <div className="qh-bar__actions">
          <Link className="qd-button qd-focusable" href="/home">
            Home
          </Link>
          <RoleMenu role={HOME_ROLE[id]} displayName={profile.displayName} email={profile.email} restaurantSlug={restaurantSlug} />
        </div>
      </header>
      <main id="main" className="qs-main" tabIndex={-1}>
        {children}
      </main>
    </div>
  );
}
