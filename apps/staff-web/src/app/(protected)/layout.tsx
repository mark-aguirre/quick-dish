import type { ReactNode } from "react";
import { AppShell } from "../../components/AppShell";
import { FullscreenButton } from "../../components/FullscreenButton";
import { DemoBanner } from "../../components/DemoBanner";
import { TerminalShell } from "../../components/TerminalShell";
import { OfflineBanner } from "../../features/offline/OfflineBanner";
import { DemoProvider } from "../../features/shared/demo";
import { isDemoRole, roleHomeFor } from "../../lib/staff-access";
import { requireStaffSession } from "../../lib/staff-guard";
export default async function ProtectedLayout({ children }: Readonly<{ children: ReactNode }>) {
  const session = await requireStaffSession();
  const homeId = roleHomeFor(session.profile.roles);
  // Read from the verified session cookie, never from a header or a prop the browser could set. A demo
  // visitor gets the console shell: `roleHomeFor` returns null for them, so this takes the AppShell branch.
  const isDemo = isDemoRole(session.profile.roles);
  const body = (
    <DemoProvider isDemo={isDemo}>
      {isDemo ? <DemoBanner /> : null}
      {/* Both shells carry it: a cashier works the terminal and a manager the sidebar, and the count that holds
          the day close has to be visible to whoever is standing there. A demo visitor queues nothing, and the
          strip hides itself when a terminal is online with nothing waiting. */}
      {isDemo ? null : <OfflineBanner />}
      {children}
      <FullscreenButton />
    </DemoProvider>
  );
  // Cashier and kitchen staff work from the tile home, so their pages carry no sidebar.
  if (homeId) {
    return (
      <TerminalShell id={homeId} profile={session.profile} restaurantSlug={session.restaurantSlug}>
        {body}
      </TerminalShell>
    );
  }
  return (
    <AppShell profile={session.profile} restaurantSlug={session.restaurantSlug}>
      {body}
    </AppShell>
  );
}

