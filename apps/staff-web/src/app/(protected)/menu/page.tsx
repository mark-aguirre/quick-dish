import { CatalogAdmin } from "../../../features/catalog/CatalogAdmin";
import { requireStaffRoute } from "../../../lib/staff-guard";
export default async function MenuPage() {
  await requireStaffRoute("menu");
  return <div className="qs-page"><h1 className="qs-page__title">Menu</h1><p className="qs-page__note">Manage products, pricing, modifiers, photos, and availability.</p><CatalogAdmin /></div>;
}
