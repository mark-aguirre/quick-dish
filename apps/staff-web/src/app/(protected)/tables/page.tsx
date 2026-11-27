import { TablesWorkspace } from "../../../features/tables/TablesWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

/** The session carries the restaurant slug; printed QR cards read better with it spelled out. */
function restaurantNameFrom(slug: string): string {
  return slug
    .split(/[-_]+/)
    .filter(Boolean)
    .map((word) => word.charAt(0).toLocaleUpperCase() + word.slice(1))
    .join(" ") || slug;
}

export default async function TablesPage() {
  const session = await requireStaffRoute("tables");
  return (
    <div className="qs-page qt-page">
      <TablesWorkspace restaurant={restaurantNameFrom(session.restaurantSlug)} />
    </div>
  );
}
