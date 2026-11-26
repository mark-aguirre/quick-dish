import { CategoryManager } from "../../../features/catalog/CategoryManager";
import { requireStaffRoute } from "../../../lib/staff-guard";
export default async function CategoriesPage() {
  await requireStaffRoute("categories");
  return <div className="qs-page"><h1 className="qs-page__title">Categories</h1><p className="qs-page__note">Arrange the sections customers use to browse the menu.</p><CategoryManager /></div>;
}
