import { CatalogAdmin } from "../../../features/catalog/CatalogAdmin";
import { requireStaffRoute } from "../../../lib/staff-guard";

/** `?category=` lets another screen — the Categories page — open the menu already filtered. */
export default async function MenuPage({ searchParams }: { searchParams?: Promise<{ category?: string }> } = {}) {
  await requireStaffRoute("menu");
  const { category } = (await searchParams) ?? {};
  return (
    <div className="qs-page qm-page">
      <CatalogAdmin initialCategoryId={category} />
    </div>
  );
}
