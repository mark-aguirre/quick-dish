"use client";

import { ArrowRight, ListOrdered } from "lucide-react";
import { useDemoControlProps } from "../shared/demo";
import type { CategoryView } from "./category-view";

interface CategoryOrderPanelProps {
  categories: readonly CategoryView[];
  onChangeOrder: () => void;
}

/** The running order of the menu, written out the way a guest meets it. */
export function CategoryOrderPanel({ categories, onChangeOrder }: CategoryOrderPanelProps) {
  const demo = useDemoControlProps();
  return (
    <section className="qc-order" aria-labelledby="qc-order-title">
      <div className="qc-order__copy">
        <h2 id="qc-order-title">Menu display order</h2>
        <p>This is the order guests see when browsing your menu.</p>
      </div>

      <ol className="qc-order__list">
        {categories.map((category, index) => (
          <li className="qc-order__item" key={category.id}>
            <span className="qc-order__pill" data-hidden={category.available ? undefined : "true"}>
              <span className="qc-order__index" aria-hidden="true">{index + 1}</span>
              {category.name}
              {!category.available && <span className="qa-sr-only">, hidden from guests</span>}
            </span>
            {index < categories.length - 1 && <ArrowRight className="qc-order__arrow" aria-hidden="true" />}
          </li>
        ))}
      </ol>

      <button className="qc-button qc-button--outline qd-focusable" type="button" {...demo} onClick={onChangeOrder}>
        <ListOrdered aria-hidden="true" />
        Change order
      </button>
    </section>
  );
}
