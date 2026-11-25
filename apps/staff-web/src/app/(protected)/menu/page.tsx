import { ScreenPlaceholder } from "../../../components/ScreenPlaceholder";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function MenuPage() {
  await requireStaffRoute("menu");
  return <ScreenPlaceholder routeId="menu" />;
}