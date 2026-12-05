"use client";

import Image from "next/image";
import { useState } from "react";
import { Money } from "@quickdish/ui";
import { DishIcon } from "../../components/icons";
import { safeProductImageUrl } from "../../lib/product-image";
import { bundleItems, bundleTotal, lineKey } from "../cart/cart-reducer";
import type { CartBundle, CartItem } from "../cart/cart-reducer";

interface CheckoutOrderSummaryProps {
  scene: string;
  items: readonly CartItem[];
  bundles: readonly CartBundle[];
}

/** The dishes the diner is about to pay for, using the same uploaded photos as the menu. */
export function CheckoutOrderSummary({ scene, items, bundles }: CheckoutOrderSummaryProps) {
  return (
    <section className="cm-co-card cm-co-order" aria-labelledby="cm-co-order-title">
      <h2 className="cm-co-card__title" id="cm-co-order-title">Order summary</h2>
      <ul className="cm-co__lines">
        {bundles.map((bundle) => {
          const nestedItems = bundleItems(bundle);
          const imageUrl = nestedItems.map((item) => safeProductImageUrl(item.imageUrl, scene)).find((url) => url !== null) ?? null;
          return (
            <li key={bundle.instanceId} className="cm-co__line cm-co__line--bundle">
              <OrderImage src={imageUrl} scene={scene} />
              <div className="cm-co__copy">
                <h3 className="cm-co__name">{bundle.name}</h3>
                <p className="cm-co__qty">Qty 1</p>
                <p className="cm-line__detail">{nestedItems.map(itemDescription).join(", ")}</p>
              </div>
              <Money centavos={bundleTotal(bundle)} className="cm-co__price" />
            </li>
          );
        })}
        {items.map((line) => (
          <li key={lineKey(line)} className="cm-co__line">
            <OrderImage src={line.imageUrl} scene={scene} />
            <div className="cm-co__copy">
              <h3 className="cm-co__name">{line.productName}</h3>
              <p className="cm-co__qty">Qty {line.quantity}</p>
              {line.selectedModifiers.length > 0 ? <p className="cm-line__detail">{line.selectedModifiers.map((modifier) => modifier.name).join(", ")}</p> : null}
              {line.note ? <p className="cm-line__detail">Note: {line.note}</p> : null}
            </div>
            <Money centavos={line.unitPriceCentavos * line.quantity} className="cm-co__price" />
          </li>
        ))}
      </ul>
    </section>
  );
}

function itemDescription(item: CartItem): string {
  if (item.selectedModifiers.length === 0) return item.productName;
  return `${item.productName} (${item.selectedModifiers.map((modifier) => modifier.name).join(", ")})`;
}

function OrderImage({ src, scene }: Readonly<{ src: string | null | undefined; scene: string }>) {
  const [failed, setFailed] = useState(false);
  const imageUrl = failed ? null : safeProductImageUrl(src, scene);
  if (imageUrl === null) {
    return (
      <span className="cm-co__image cm-co__image--empty" aria-hidden="true">
        <DishIcon width={32} height={32} />
      </span>
    );
  }
  return <Image className="cm-co__image" src={imageUrl} alt="" width={112} height={112} unoptimized onError={() => setFailed(true)} />;
}
