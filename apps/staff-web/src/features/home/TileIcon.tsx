import { Archive, BadgePercent, BellRing, ChefHat, CreditCard, FilePlus, Flame, ReceiptText, Store } from "lucide-react";
import type { LucideIcon } from "lucide-react";

/** The Lucide line icon behind each launcher tile, keyed by the tile's job. */
const TILE_ICONS = {
  "new-order": FilePlus,
  "open-tabs": Store,
  orders: ReceiptText,
  payments: CreditCard,
  "discount-claims": BadgePercent,
  "my-shift": Archive,
  "kitchen-board": ChefHat,
  "kitchen-new-orders": BellRing,
  "kitchen-preparing": Flame,
} as const satisfies Record<string, LucideIcon>;

export type TileIconName = keyof typeof TILE_ICONS;

/** One launcher icon, decorative: the tile's title beside it names the control. */
export function TileIcon({ name, size = 30 }: Readonly<{ name: TileIconName; size?: number }>) {
  const Icon = TILE_ICONS[name];
  return <Icon size={size} strokeWidth={1.8} aria-hidden="true" focusable="false" className="qh-icon" />;
}
