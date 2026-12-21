import type { ReactNode } from "react";
import { AppShell } from "../../components/AppShell";
import { TerminalShell } from "../../components/TerminalShell";
import { roleHomeFor } from "../../lib/staff-access";
import { requireStaffSession } from "../../lib/staff-guard";
export default async function ProtectedLayout({ children }: Readonly<{ children: ReactNode }>) {
  const session = await requireStaffSession();
  const homeId = roleHomeFor(session.profile.roles);
  // Cashier and kitchen staff work from the tile home, so their pages carry no sidebar.
  if (homeId) {
    return (
      <TerminalShell id={homeId} profile={session.profile} restaurantSlug={session.restaurantSlug}>
        {children}
      </TerminalShell>
    );
  }
  return (
    <AppShell profile={session.profile} restaurantSlug={session.restaurantSlug}>
      {children}
    </AppShell>
  );
}
