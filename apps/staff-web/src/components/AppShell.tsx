import type { ReactNode } from "react";
import { HelpLink } from "../features/help/HelpLink";
import { HelpShortcut } from "../features/help/HelpShortcut";
import { OwnerTour } from "../features/onboarding/OwnerTour";
import { groupedRoutesFor } from "../lib/staff-access";
import type { StaffProfile } from "../lib/staff-access";
import { PrimaryNav } from "./PrimaryNav";
import { SidebarToggle } from "./SidebarToggle";
import { UserMenu } from "./UserMenu";

/**
 * The signed-in console frame: skip link, brand, role-filtered navigation, account menu and the page.
 * It receives the profile from the verified session cookie and passes the client components only the
 * non-secret text they show.
 */
export function AppShell({ profile, restaurantSlug, children }: Readonly<{ profile: StaffProfile; restaurantSlug: string; children: ReactNode }>) {
  const groups = groupedRoutesFor(profile.roles).map(({ id, label, routes }) => ({
    id,
    label,
    items: routes.map(({ id: itemId, href, label: itemLabel }) => ({ id: itemId, href, label: itemLabel })),
  }));
  return (
    <div className="qs-shell">
      <a className="qs-skip qd-focusable" href="#main">
        Skip to content
      </a>
      <header className="qs-chrome" id="qs-sidebar">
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
        <PrimaryNav groups={groups} />
        <p className="qs-sidebar-note" aria-hidden="true">
          <span>Good food.</span>
          <span>Happy days.</span>
        </p>
        <div className="qs-shell-actions">
          <HelpLink />
          <UserMenu displayName={profile.displayName} email={profile.email} roles={profile.roles} restaurantSlug={restaurantSlug} />
        </div>
      </header>
      <SidebarToggle />
      <main id="main" className="qs-main" tabIndex={-1}>
        {children}
      </main>
      <HelpShortcut />
      <OwnerTour userId={profile.id} roles={profile.roles} />
    </div>
  );
}