"use client";

import Link from "next/link";
import { Button, Money } from "@quickdish/ui";
import { ChevronRightIcon } from "../../components/icons";
import { QuantityStepper } from "../../components/QuantityStepper";
import { Sheet } from "../../components/Sheet";
import { useCart } from "./CartProvider";
import { bundleItems, bundleTotal, lineKey } from "./cart-reducer";

interface CartSheetProps {
  scene: string;
  /** In `TABLE_TAB` the next screen sends a round to the kitchen rather than opening a payment. */
  orderingMode?: "PAY_PER_ORDER" | "TABLE_TAB";
  onClose(): void;
}

/** Every line of the order with its options and note, quantity controls, the total and the way to pay. */
export function CartSheet({ scene, orderingMode = "PAY_PER_ORDER", onClose }: CartSheetProps) {
  const cart = useCart();
  return (
    <Sheet
      title="Your order"
      onClose={onClose}
      footer={
        cart.items.length === 0 && cart.bundles.length === 0 ? (
          <Button variant="secondary" onClick={onClose}>
            Back to menu
          </Button>
        ) : (
          <>
            <p className="cm-cart__total">
              <span>Total</span>
              <Money centavos={cart.totalCentavos} />
            </p>
            <Link className="qd-button qd-button--primary qd-focusable cm-cart__checkout" href={`/t/${scene}/checkout`} prefetch={false}>
              {orderingMode === "TABLE_TAB" ? "Review round" : "Checkout"}
              <ChevronRightIcon width={16} height={16} />
            </Link>
          </>
        )
      }
    >
      {cart.bundles.length > 0 ? (
        <ul className="cm-cart__lines">
          {cart.bundles.map((bundle) => (
            <li key={bundle.instanceId} className="cm-line cm-line--bundle">
              <div className="cm-line__copy">
                <p className="cm-line__name">{bundle.name}</p>
                <p className="cm-line__detail">
                  {bundleItems(bundle)
                    .map((item) => (item.selectedModifiers.length === 0 ? item.productName : `${item.productName} (${item.selectedModifiers.map((modifier) => modifier.name).join(", ")})`))
                    .join(", ")}
                </p>
              </div>
              <Money centavos={bundleTotal(bundle)} className="cm-line__price" />
              <Button variant="secondary" className="cm-line__remove" onClick={() => cart.removeBundle(bundle.instanceId)}>
                Remove <span className="qd-sr-only">{bundle.name}</span>
              </Button>
            </li>
          ))}
        </ul>
      ) : null}
      {cart.items.length === 0 ? (
        cart.bundles.length === 0 ? (
          <p className="cm-empty" role="status">
            Your order is empty.
          </p>
        ) : null
      ) : (
        <ul className="cm-cart__lines">
          {cart.items.map((line) => {
            const key = lineKey(line);
            return (
              <li key={key} className="cm-line">
                <div className="cm-line__copy">
                  <p className="cm-line__name">{line.productName}</p>
                  {line.selectedModifiers.length > 0 ? <p className="cm-line__detail">{line.selectedModifiers.map((modifier) => modifier.name).join(", ")}</p> : null}
                  {line.note ? <p className="cm-line__detail">Note: {line.note}</p> : null}
                </div>
                <Money centavos={line.unitPriceCentavos * line.quantity} className="cm-line__price" />
                <QuantityStepper
                  className="cm-line__stepper"
                  name={line.productName}
                  quantity={line.quantity}
                  removesAtOne
                  onDecrement={() => (line.quantity <= 1 ? cart.remove(key) : cart.setQuantity(key, line.quantity - 1))}
                  onIncrement={() => cart.setQuantity(key, line.quantity + 1)}
                />
              </li>
            );
          })}
        </ul>
      )}
    </Sheet>
  );
}
