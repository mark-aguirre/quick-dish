import { CategoriesWorkspace } from "../../../features/catalog/CategoriesWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function CategoriesPage() {
  await requireStaffRoute("categories");
  return (
    <div className="qs-page qc-page">
      <CategoriesWorkspace />
    </div>
  );
}
