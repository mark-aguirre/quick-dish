import { ScreenPlaceholder } from "../../../components/ScreenPlaceholder";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function TablesPage() {
  await requireStaffRoute("tables");
  return <ScreenPlaceholder routeId="tables" />;
}