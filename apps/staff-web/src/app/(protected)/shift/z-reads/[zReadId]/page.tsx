import { forbidden } from "next/navigation";
import { ZReadPrintView } from "../../../../../features/shift/ZReadPrintView";
import { canCloseBusinessDay, readPaperOf } from "../../../../../features/shift/shift-view";
import { requireStaffRoute } from "../../../../../lib/staff-guard";

interface ZReadPageProps {
  params: Promise<{ zReadId: string }>;
  searchParams: Promise<Record<string, string | string[] | undefined>>;
}

function first(value: string | string[] | undefined): string | undefined {
  return Array.isArray(value) ? value[0] : value;
}

/**
 * The printed Z-read. It stays inside (protected) so the layout's guard and the shift route guard both apply,
 * and a member who cannot close a business day cannot read one either.
 */
export default async function ZReadPage({ params, searchParams }: ZReadPageProps) {
  const session = await requireStaffRoute("shift");
  if (!canCloseBusinessDay(session.profile.roles)) forbidden();
  const { zReadId } = await params;
  const query = await searchParams;
  return <ZReadPrintView zReadId={zReadId} paper={readPaperOf(first(query.paper))} autoPrint={first(query.autoprint) === "1"} />;
}
