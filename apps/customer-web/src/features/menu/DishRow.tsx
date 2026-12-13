"use client";

import Image from "next/image";
import { Money } from "@quickdish/ui";
import { DishIcon, PlusIcon } from "../../components/icons";
import { QuantityStepper } from "../../components/QuantityStepper";
import { useCart } from "../cart/CartProvider";
import { lineKey } from "../cart/cart-reducer";
import { PromotionBadge } from "../promotions/PromotionBadge";
import { buildCartItem, isOrderable, modifierCue, safeImageUrl } from "./menu-model";
import type { PublicProduct } from "./menu-model";

interface DishRowProps {
  product: PublicProduct;
  scene: string;
  /** True while the restaurant has paused new orders: the dish stays readable, but nothing can be added. */
  paused?: boolean;
  /** Opens the dish sheet, where options and a note can be chosen. */
  onOpen(product: PublicProduct): void;
}

/** One dense dish row: name, description, price, option cue and a single add control over the photo. */
export function DishRow({ product, scene, paused = false, onOpen }: DishRowProps) {
  const cart = useCart();
  const orderable = isOrderable(product);
  const cue = modifierCue(product);
  const imageUrl = safeImageUrl(product.imageUrl, scene);
  const productLines = cart.items.filter((line) => line.productId === product.id);
  const inOrder = productLines.reduce((sum, line) => sum + line.quantity, 0);
  const plainItem = buildCartItem(product, {}, 1, "", scene);
  const plainLine = productLines.find((line) => lineKey(line) === lineKey(plainItem));
  const simple = product.modifierGroups.length === 0;
  const showStepper = orderable && !paused && simple && plainLine !== undefined && productLines.length === 1;
  const chips = !orderable || cue !== null || product.promotionBadges.length > 0;

  return (
    <li className="cm-dish" data-unavailable={orderable ? undefined : "true"}>
      <div className="cm-dish__copy">
        <h3 className="cm-dish__name">
          <button type="button" className="cm-dish__open qd-focusable" disabled={!orderable} onClick={() => onOpen(product)}>
            {product.name}
          </button>
        </h3>
        {product.description ? <p className="cm-dish__description">{product.description}</p> : null}
        {chips ? (
          <span className="cm-dish__chips">
            {!orderable ? <span className="cm-chip cm-chip--off">Unavailable</span> : cue ? <span className="cm-chip">{cue}</span> : null}
            {orderable ? <PromotionBadge badges={product.promotionBadges} /> : null}
          </span>
        ) : null}
        <Money centavos={product.priceCentavos} className="cm-dish__price" />
      </div>
      <div className="cm-dish__photo">
        {imageUrl ? (
          <Image className="cm-dish__image" src={imageUrl} alt="" width={104} height={104} unoptimized />
        ) : (
          <span className="cm-dish__image cm-dish__image--empty" aria-hidden="true">
            <DishIcon width={30} height={30} />
          </span>
        )}
        {inOrder > 0 && !showStepper ? (
          <span className="cm-dish__count">
            <span className="qd-sr-only">In your order: </span>
            {inOrder}
          </span>
        ) : null}
        {!orderable ? (
          <button type="button" className="cm-round qd-focusable" disabled aria-label={`${product.name} is unavailable`}>
            <PlusIcon />
          </button>
        ) : paused ? (
          <button type="button" className="cm-round qd-focusable" disabled aria-label={`Ordering is paused, so ${product.name} can't be added`}>
            <PlusIcon />
          </button>
        ) : showStepper && plainLine ? (
          <QuantityStepper
            className="cm-dish__stepper"
            name={product.name}
            quantity={plainLine.quantity}
            removesAtOne
            onDecrement={() => (plainLine.quantity <= 1 ? cart.remove(lineKey(plainLine)) : cart.setQuantity(lineKey(plainLine), plainLine.quantity - 1))}
            onIncrement={() => cart.setQuantity(lineKey(plainLine), plainLine.quantity + 1)}
          />
        ) : (
          <button
            type="button"
            className="cm-round qd-focusable"
            aria-label={simple ? `Add ${product.name}` : `Choose options for ${product.name}`}
            onClick={() => (simple ? cart.add(plainItem) : onOpen(product))}
          >
            <PlusIcon />
          </button>
        )}
      </div>
    </li>
  );
}
