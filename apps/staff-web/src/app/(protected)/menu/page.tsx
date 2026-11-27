import { CatalogAdmin } from "../../../features/catalog/CatalogAdmin";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function MenuPage() {
  await requireStaffRoute("menu");
  return (
    <div className="qs-page qm-page">
      <CatalogAdmin />
    </div>
  );
}
