"use client";

import { useRef, useState } from "react";
import { Button } from "@quickdish/ui";
import { CartDock } from "../cart/CartDock";
import { CartSheet } from "../cart/CartSheet";
import { CategoryRail } from "./CategoryRail";
import { DishRow } from "./DishRow";
import { MenuHeader } from "./MenuHeader";
import { MenuHighlights } from "./MenuHighlights";
import { ModifierSheet } from "./ModifierSheet";
import { menuHighlights, searchProducts } from "./menu-model";
import type { PublicMenu, PublicProduct } from "./menu-model";
import { useMenuUpdate } from "./use-menu-update";

interface MenuScreenProps {
  scene: string;
  menu: PublicMenu;
  /** The ETag the menu was served with, used to notice a newer menu later. */
  etag: string;
}

/** The diner's menu: header and search, category rail, scrollable dish list, order dock and the two sheets. */
export function MenuScreen({ scene, menu, etag }: MenuScreenProps) {
  const [activeId, setActiveId] = useState(menu.categories[0]?.id);
  const [query, setQuery] = useState("");
  const [product, setProduct] = useState<PublicProduct | null>(null);
  const [cartOpen, setCartOpen] = useState(false);
  const listRef = useRef<HTMLUListElement>(null);
  const menuChanged = useMenuUpdate(scene, etag);

  const searching = query.trim() !== "";
  const category = menu.categories.find((candidate) => candidate.id === activeId) ?? menu.categories[0];
  const shown = searching ? searchProducts(menu, query) : (category?.products ?? []);
  const highlights = menuHighlights(menu);

  function selectCategory(categoryId: string) {
    setActiveId(categoryId);
    setQuery("");
    if (listRef.current) listRef.current.scrollTop = 0;
  }

  return (
    <div className="cm-app">
      <MenuHeader restaurantName={menu.restaurant.name} tableLabel={menu.table.label} chairLabel={menu.chair.label} query={query} onQueryChange={setQuery} />
      <section className="cm-ordering-context" aria-label="Ordering location">You’re ordering from {menu.table.label} · {menu.chair.label}</section>
      {menuChanged ? (
        <div className="cm-notice" role="status">
          <p>The menu has changed.</p>
          <Button variant="secondary" onClick={() => window.location.reload()}>
            Reload menu
          </Button>
        </div>
      ) : null}
      <main className="cm-content-wrap">
        {!searching ? <MenuHighlights highlights={highlights} scene={scene} onOpen={setProduct} /> : null}
        <div className="cm-content">
          <CategoryRail categories={menu.categories} activeId={searching ? undefined : category?.id} onSelect={selectCategory} />
          <section className="cm-menu" aria-labelledby="cm-menu-title">
          <div className="cm-menu__title">
            <h2 id="cm-menu-title">{searching ? "Search results" : (category?.name ?? "Menu")}</h2>
            <p>{shown.length === 1 ? "1 item" : `${shown.length} items`}</p>
          </div>
          {shown.length > 0 ? (
            <ul className="cm-menu__list" ref={listRef}>
              {shown.map((item) => (
                <DishRow key={item.id} product={item} scene={scene} onOpen={setProduct} />
              ))}
            </ul>
          ) : (
            <p className="cm-empty">{emptyMessage(menu, searching, query)}</p>
          )}
          </section>
        </div>
      </main>
      <CartDock onViewOrder={() => setCartOpen(true)} />
      {product ? <ModifierSheet key={product.id} product={product} onClose={() => setProduct(null)} /> : null}
      {cartOpen ? <CartSheet scene={scene} onClose={() => setCartOpen(false)} /> : null}
    </div>
  );
}

function emptyMessage(menu: PublicMenu, searching: boolean, query: string): string {
  if (searching) return `No dishes match “${query.trim()}”.`;
  if (menu.categories.length === 0) return "This menu has no dishes yet.";
  return "No dishes in this category right now.";
}
