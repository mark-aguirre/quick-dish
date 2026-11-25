import { routeLabel } from "../lib/staff-access";
import type { StaffRouteId } from "../lib/staff-access";

/** Stands in for an area whose screen is not built yet, so navigation and access rules can be exercised. */
export function ScreenPlaceholder({ routeId }: Readonly<{ routeId: StaffRouteId }>) {
  const label = routeLabel(routeId);
  return (
    <section className="qs-page" aria-labelledby="page-title">
      <h1 id="page-title" className="qs-page__title">
        {label}
      </h1>
      <p className="qs-page__note">{label} isn&apos;t available in this console yet.</p>
    </section>
  );
}