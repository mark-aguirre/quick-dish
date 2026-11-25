"use client";

import Link from "next/link";
import { Button, Money } from "@quickdish/ui";
import { ChevronRightIcon } from "../../components/icons";
import { QuantityStepper } from "../../components/QuantityStepper";
import { Sheet } from "../../components/Sheet";
import { useCart } from "./CartProvider";
import { lineKey } from "./cart-reducer";

interface CartSheetProps {
  scene: string;
  onClose(): void;
}

/** Every line of the order with its options and note, quantity controls, the total and the way to pay. */
export function CartSheet({ scene, onClose }: CartSheetProps) {
  const cart = useCart();
  return (
    <Sheet
      title="Your order"
      onClose={onClose}
      footer={
        cart.items.length === 0 ? (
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
              Checkout
              <ChevronRightIcon width={16} height={16} />
            </Link>
          </>
        )
      }
    >
      {cart.items.length === 0 ? (
        <p className="cm-empty" role="status">
          Your order is empty.
        </p>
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
