import { KitchenBoard } from "../../../features/kitchen/KitchenBoard";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function KitchenPage() {
  await requireStaffRoute("kitchen");
  return <KitchenBoard />;
}