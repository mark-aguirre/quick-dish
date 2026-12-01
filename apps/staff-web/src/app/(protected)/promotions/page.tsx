import { PromotionWorkspace } from "../../../features/promotions/PromotionWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function PromotionsPage() {
  await requireStaffRoute("promotions");
  return <div className="qs-page qp-page"><PromotionWorkspace /></div>;
}
