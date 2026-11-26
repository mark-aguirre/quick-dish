import { TableList } from "../../../features/tables/TableList";
import { requireStaffRoute } from "../../../lib/staff-guard";
export default async function TablesPage() {
  await requireStaffRoute("tables");
  return <div className="qs-page"><h1 className="qs-page__title">Tables &amp; QR</h1><p className="qs-page__note">Create tables and keep their printed QR codes current.</p><TableList /></div>;
}
