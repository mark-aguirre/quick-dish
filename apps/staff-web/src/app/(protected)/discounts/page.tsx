import { DiscountClaimWorkspace } from "../../../features/discounts/DiscountClaimWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function DiscountsPage() {
  await requireStaffRoute("discounts");
  return <div className="qs-page"><DiscountClaimWorkspace /></div>;
}
