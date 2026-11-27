import type { ReactNode } from "react";
import { routesFor } from "../lib/staff-access";
import type { StaffProfile } from "../lib/staff-access";
import { FullscreenToggle } from "./FullscreenToggle";
import { PrimaryNav } from "./PrimaryNav";
import { UserMenu } from "./UserMenu";

/**
 * The signed-in console frame: skip link, brand, role-filtered navigation, account menu and the page.
 * It receives the profile from the verified session cookie and passes the client components only the
 * non-secret text they show.
 */
export function AppShell({ profile, restaurantSlug, children }: Readonly<{ profile: StaffProfile; restaurantSlug: string; children: ReactNode }>) {
  const items = routesFor(profile.roles).map(({ id, href, label }) => ({ id, href, label }));
  return (
    <div className="qs-shell">
      <a className="qs-skip qd-focusable" href="#main">
        Skip to content
      </a>
      <header className="qs-chrome">
        <p className="qs-brand">
          <span className="qs-brand__mark">
            {/* The mascot is a pre-optimized local asset; a plain image also works in the standalone container. */}
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img src="/assets/quickdish/brand/quickdish-mascot.webp" width="64" height="64" alt="" />
          </span>
          <span className="qs-brand__copy">
            <span className="qs-brand__name">QuickDish</span>
            <span className="qs-brand__product">Staff console</span>
          </span>
        </p>
        <PrimaryNav items={items} />
        <p className="qs-sidebar-note" aria-hidden="true">
          <span>Good food.</span>
          <span>Happy days.</span>
        </p>
        <div className="qs-shell-actions">
          <FullscreenToggle />
          <UserMenu displayName={profile.displayName} email={profile.email} roles={profile.roles} restaurantSlug={restaurantSlug} />
        </div>
      </header>
      <main id="main" className="qs-main" tabIndex={-1}>
        {children}
      </main>
    </div>
  );
}