import { BadgePercent, ChefHat, CirclePlus, ClipboardList, CreditCard, Flame, NotebookTabs, ReceiptText, Wallet } from "lucide-react";
import type { LucideIcon } from "lucide-react";
import { canAccessRoute } from "../../lib/staff-access";
import type { RoleHomeId, StaffRole, StaffRouteId } from "../../lib/staff-access";

export interface HomeTile {
  id: string;
  /** The existing console page the tile opens. */
  href: `/${string}`;
  title: string;
  subtitle: string;
  icon: LucideIcon;
  /** The console area behind the tile. A tile whose area the person cannot open is left out. */
  route: StaffRouteId;
  /** The one job the shift usually starts with, drawn as the butter-yellow tile. */
  primary?: boolean;
}

export interface RoleHomeScreen {
  id: RoleHomeId;
  title: string;
  subtitle: string;
  tiles: readonly HomeTile[];
}

/**
 * The launchers, as tiles over the pages that already do each job. Nothing here is a new screen: every tile is a
 * link to a console area the role's own route grants, so the launcher cannot offer a page the guard would refuse.
 *
 * The kitchen's three tiles all open the board, because the board is the only area the KITCHEN role may open and
 * its New and Preparing columns are its two real jobs. The subtitles say so rather than implying three screens.
 */
const SCREENS: Readonly<Record<RoleHomeId, RoleHomeScreen>> = {
  cashier: {
    id: "cashier",
    title: "Cashier home",
    subtitle: "What would you like to do?",
    tiles: [
      { id: "new-order", href: "/order-entry", title: "New order", subtitle: "Start an order", icon: CirclePlus, route: "order-entry", primary: true },
      { id: "open-tabs", href: "/tabs", title: "Open tabs", subtitle: "Resume a table order", icon: NotebookTabs, route: "tabs" },
      { id: "orders", href: "/orders", title: "Orders", subtitle: "View order status", icon: ReceiptText, route: "orders" },
      { id: "payments", href: "/payments", title: "Payments", subtitle: "View transactions", icon: CreditCard, route: "payments" },
      { id: "discount-claims", href: "/discounts", title: "Discount claims", subtitle: "Review SC / PWD claims", icon: BadgePercent, route: "discounts" },
      { id: "my-shift", href: "/shift", title: "My shift", subtitle: "Manage your shift", icon: Wallet, route: "shift" },
    ],
  },
  kitchen: {
    id: "kitchen",
    title: "Kitchen home",
    subtitle: "What would you like to do?",
    tiles: [
      { id: "kitchen-board", href: "/kitchen", title: "Kitchen board", subtitle: "See every active order", icon: ChefHat, route: "kitchen", primary: true },
      { id: "new-orders", href: "/kitchen#column-new", title: "New orders", subtitle: "Open the board on what just arrived", icon: ClipboardList, route: "kitchen" },
      { id: "preparing", href: "/kitchen#column-preparing", title: "Preparing", subtitle: "Open the board on what is cooking", icon: Flame, route: "kitchen" },
    ],
  },
};

/** One launcher with the tiles this person's roles may actually open. */
export function roleHomeScreen(id: RoleHomeId, roles: readonly StaffRole[]): RoleHomeScreen {
  const screen = SCREENS[id];
  return { ...screen, tiles: screen.tiles.filter((tile) => canAccessRoute(roles, tile.route)) };
}
