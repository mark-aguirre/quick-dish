import { KitchenTicket } from "../../../../../features/kitchen/KitchenTicket";
import { ALL_STATIONS, DEFAULT_PREFS, PAPER_SIZES, type PaperSize } from "../../../../../features/kitchen/kitchen-prefs";
import { requireStaffRoute } from "../../../../../lib/staff-guard";

interface TicketPageProps {
  params: Promise<{ orderId: string }>;
  searchParams: Promise<Record<string, string | string[] | undefined>>;
}

function first(value: string | string[] | undefined): string | undefined {
  return Array.isArray(value) ? value[0] : value;
}

function paperOf(value: string | undefined): PaperSize {
  return PAPER_SIZES.find((size) => size === value) ?? DEFAULT_PREFS.paper;
}

/**
 * The printed kitchen ticket. It stays inside (protected) so the layout's own guard and the kitchen route
 * guard both apply: kitchen staff print tickets, which is why this is not an administrator-only screen.
 */
export default async function KitchenTicketPage({ params, searchParams }: TicketPageProps) {
  const session = await requireStaffRoute("kitchen");
  const { orderId } = await params;
  const query = await searchParams;
  return (
    <KitchenTicket
      orderId={orderId}
      station={first(query.station) ?? ALL_STATIONS}
      paper={paperOf(first(query.paper))}
      autoPrint={first(query.autoprint) === "1"}
      restaurantLabel={session.restaurantSlug}
    />
  );
}
