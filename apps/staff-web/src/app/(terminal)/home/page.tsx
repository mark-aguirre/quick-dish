import Link from "next/link";
import { forbidden } from "next/navigation";
import { DemoBanner } from "../../../components/DemoBanner";
import { RoleHome, RoleHomeTiles } from "../../../features/home/RoleHome";
import { DemoProvider } from "../../../features/shared/demo";
import { DEMO_HOME_PATH, isDemoRole, roleHomeFor } from "../../../lib/staff-access";
import { requireStaffRoute } from "../../../lib/staff-guard";

/** The tile launcher, outside the console shell so it carries no sidebar. Only the roles the `home` route grants reach it; everyone else starts on an area. */
export default async function RoleHomePage() {
  const session = await requireStaffRoute("home");

  // A console demo visitor belongs to neither station, so there is no single launcher to show them — and
  // "every feature" includes both. They get the two tile sets in one outline rather than two stacked pages, which
  // would duplicate `id="main"` and the page heading. This route group has no layout, so the banner and the
  // way back into the console are the page's own.
  const id = roleHomeFor(session.profile.roles);
  const demo = isDemoRole(session.profile.roles);

  if (demo && !id) {
    return (
      <DemoProvider isDemo>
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
              <Link className="qd-button qd-button--secondary qd-focusable" href={DEMO_HOME_PATH}>
                Back to the console
              </Link>
            </div>
          </header>
          <main id="main" className="qh-home" tabIndex={-1} aria-labelledby="qh-home-title-cashier">
            <DemoBanner />
            <RoleHomeTiles id="cashier" roles={session.profile.roles} headingId="qh-home-title-cashier" headingLevel={1} />
            <RoleHomeTiles id="kitchen" roles={session.profile.roles} headingId="qh-home-title-kitchen" headingLevel={2} />
          </main>
        </div>
      </DemoProvider>
    );
  }

  if (!id) forbidden();
  // A station demo starts on the very launcher the real station does, so the screen is the same one, with the
  // read-only banner at the top of it. This route group has no layout, so the banner is the page's own.
  if (demo) {
    return (
      <DemoProvider isDemo>
        <RoleHome id={id} profile={session.profile} restaurantSlug={session.restaurantSlug} banner={<DemoBanner />} />
      </DemoProvider>
    );
  }
  return <RoleHome id={id} profile={session.profile} restaurantSlug={session.restaurantSlug} />;
}
