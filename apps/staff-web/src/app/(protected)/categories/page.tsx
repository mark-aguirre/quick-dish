import { ScreenPlaceholder } from "../../../components/ScreenPlaceholder";
import { requireStaffRoute } from "../../../lib/staff-guard";

export default async function CategoriesPage() {
  await requireStaffRoute("categories");
  return <ScreenPlaceholder routeId="categories" />;
}