"use client";

import { Button, Money } from "@quickdish/ui";
import { CartIcon, ChevronRightIcon } from "../../components/icons";
import { useCart } from "./CartProvider";

interface CartDockProps {
  /** True while the restaurant has paused new orders. The order itself is kept, so nothing is lost. */
  paused?: boolean;
  onViewOrder(): void;
}

/** The mango order ticket pinned to the bottom of the screen: live item count, total and the way to the order. */
export function CartDock({ paused = false, onViewOrder }: CartDockProps) {
  const { itemCount, totalCentavos } = useCart();
  const empty = itemCount === 0;
  return (
    <section className="cm-dock" aria-label="Your order">
      <div className="cm-dock__icon" aria-hidden="true">
        <CartIcon width={22} height={22} />
        {empty ? null : <span className="cm-dock__badge">{itemCount > 99 ? "99+" : itemCount}</span>}
      </div>
      <div className="cm-dock__summary" aria-live="polite" aria-atomic="true">
        <p className="cm-dock__label">{empty ? "Your order is empty" : itemCount === 1 ? "1 item" : `${itemCount} items`}</p>
        <Money centavos={totalCentavos} className="cm-dock__total" />
      </div>
      <Button className="cm-dock__button" disabled={empty || paused} onClick={onViewOrder}>
        {paused ? "Ordering paused" : <>View order<ChevronRightIcon width={16} height={16} /></>}
      </Button>
    </section>
  );
}
