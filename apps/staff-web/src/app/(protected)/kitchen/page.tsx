import { ScreenPlaceholder } from "../../../components/ScreenPlaceholder";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function KitchenPage() {
  await requireStaffRoute("kitchen");
  return <ScreenPlaceholder routeId="kitchen" />;
}