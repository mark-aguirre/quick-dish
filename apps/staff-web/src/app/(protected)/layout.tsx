import type { ReactNode } from "react";
import { AppShell } from "../../components/AppShell";
import { requireStaffSession } from "../../lib/staff-guard";

export default async function ProtectedLayout({ children }: Readonly<{ children: ReactNode }>) {
  const session = await requireStaffSession();
  return (
    <AppShell profile={session.profile} restaurantSlug={session.restaurantSlug}>
      {children}
    </AppShell>
  );
}