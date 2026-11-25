"use client";

import type { PublicCategory } from "./menu-model";

interface CategoryRailProps {
  categories: readonly PublicCategory[];
  /** The selected category, or undefined while a search is showing results from every category. */
  activeId: string | undefined;
  onSelect(categoryId: string): void;
}

/** The fixed left rail. Each category is a native button, so keyboard and touch behave the same. */
export function CategoryRail({ categories, activeId, onSelect }: CategoryRailProps) {
  return (
    <nav className="cm-rail" aria-label="Menu categories">
      <ul className="cm-rail__list">
        {categories.map((category) => {
          const active = category.id === activeId;
          const count = category.products.length;
          return (
            <li key={category.id}>
              <button type="button" className="cm-rail__item qd-focusable" aria-current={active ? "true" : undefined} onClick={() => onSelect(category.id)}>
                <span className="cm-rail__name">{category.name}</span>
                <span className="cm-rail__count">{count === 1 ? "1 item" : `${count} items`}</span>
              </button>
            </li>
          );
        })}
      </ul>
    </nav>
  );
}
