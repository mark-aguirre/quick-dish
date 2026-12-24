import { canAccessRoute } from "../../lib/staff-access";
import type { RoleHomeId, StaffRole, StaffRouteId } from "../../lib/staff-access";
import type { TileIconName } from "./TileIcon";

export interface HomeTile {
  id: string;
  /** The existing console page the tile opens. */
  href: `/${string}`;
  title: string;
  subtitle: string;
  /** The Lucide icon drawn in the tile's icon chip. */
  icon: TileIconName;
  /** The console area behind the tile. A tile whose area the person cannot open is left out. */
  route: StaffRouteId;
  /** The one job the shift usually starts with, drawn as the butter-yellow tile. */
  primary?: boolean;
}

export interface RoleHomeScreen {
  id: RoleHomeId;
  /** The small overline above the title that names the station. */
  eyebrow: string;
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
    eyebrow: "Point of sale",
    title: "Cashier home",
    subtitle: "What would you like to do?",
    tiles: [
      { id: "new-order", href: "/order-entry", title: "New order", subtitle: "Start an order", icon: "new-order", route: "order-entry", primary: true },
      { id: "held-orders", href: "/order-entry?held=1", title: "Held orders", subtitle: "Pick up a parked cart", icon: "open-tabs", route: "order-entry" },
      { id: "open-tabs", href: "/tabs", title: "Open tabs", subtitle: "Resume a table order", icon: "open-tabs", route: "tabs" },
      { id: "orders", href: "/orders", title: "Orders", subtitle: "View order status", icon: "orders", route: "orders" },
      { id: "payments", href: "/payments", title: "Payments", subtitle: "View transactions", icon: "payments", route: "payments" },
      { id: "discount-claims", href: "/discounts", title: "Discount claims", subtitle: "Review SC / PWD claims", icon: "discount-claims", route: "discounts" },
      { id: "my-shift", href: "/shift", title: "My shift", subtitle: "Manage your shift", icon: "my-shift", route: "shift" },
    ],
  },
  kitchen: {
    id: "kitchen",
    eyebrow: "Kitchen display",
    title: "Kitchen home",
    subtitle: "What would you like to do?",
    tiles: [
      { id: "kitchen-board", href: "/kitchen", title: "Kitchen board", subtitle: "See every active order", icon: "kitchen-board", route: "kitchen", primary: true },
      { id: "new-orders", href: "/kitchen#column-new", title: "New orders", subtitle: "Open the board on what just arrived", icon: "kitchen-new-orders", route: "kitchen" },
      { id: "preparing", href: "/kitchen#column-preparing", title: "Preparing", subtitle: "Open the board on what is cooking", icon: "kitchen-preparing", route: "kitchen" },
    ],
  },
};

/** One launcher with the tiles this person's roles may actually open. */
export function roleHomeScreen(id: RoleHomeId, roles: readonly StaffRole[]): RoleHomeScreen {
  const screen = SCREENS[id];
  return { ...screen, tiles: screen.tiles.filter((tile) => canAccessRoute(roles, tile.route)) };
}
