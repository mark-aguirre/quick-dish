"use client";

import { useRef, useState } from "react";
import { Button } from "@quickdish/ui";
import { CartDock } from "../cart/CartDock";
import { CartSheet } from "../cart/CartSheet";
import { CategoryRail } from "./CategoryRail";
import { DishRow } from "./DishRow";
import { MenuHeader } from "./MenuHeader";
import { ModifierSheet } from "./ModifierSheet";
import { BundleBuilder } from "../promotions/BundleBuilder";
import { TodayDeals } from "../promotions/TodayDeals";
import { menuDeals, menuHighlights, orderingNotice, safeLogoUrl, searchProducts, todayHoursLabel } from "./menu-model";
import type { PublicCategory, PublicMenu, PublicProduct, PublicPromotion } from "./menu-model";
import { useMenuUpdate } from "./use-menu-update";

interface MenuScreenProps {
  scene: string;
  menu: PublicMenu;
  /** The ETag the menu was served with, used to notice a newer menu later. */
  etag: string;
}

const MOST_ORDERED_ID = "highlight:most-ordered";
const CHEF_RECOMMENDS_ID = "highlight:chef-recommends";

/** The diner's menu: header and search, category rail, scrollable dish list, order dock and the two sheets. */
export function MenuScreen({ scene, menu, etag }: MenuScreenProps) {
  const highlights = menuHighlights(menu);
  const deals = menuDeals(menu);
  const sections: PublicCategory[] = [
    ...(highlights.mostOrdered.length > 0 ? [{ id: MOST_ORDERED_ID, name: "Most ordered", products: highlights.mostOrdered }] : []),
    ...(highlights.chefRecommended.length > 0 ? [{ id: CHEF_RECOMMENDS_ID, name: "Chef recommends", products: highlights.chefRecommended }] : []),
    ...menu.categories,
  ];
  const [activeId, setActiveId] = useState(sections[0]?.id);
  const [query, setQuery] = useState("");
  const [product, setProduct] = useState<PublicProduct | null>(null);
  const [bundleDeal, setBundleDeal] = useState<PublicPromotion | null>(null);
  const [cartOpen, setCartOpen] = useState(false);
  const listRef = useRef<HTMLUListElement>(null);
  const menuChanged = useMenuUpdate(scene, etag);
  const ordering = orderingNotice(menu);
  const paused = !ordering.acceptingOrders;

  const searching = query.trim() !== "";
  const section = sections.find((candidate) => candidate.id === activeId) ?? sections[0];
  const shown = searching ? searchProducts(menu, query) : (section?.products ?? []);

  function selectCategory(categoryId: string) {
    setActiveId(categoryId);
    setQuery("");
    if (listRef.current) listRef.current.scrollTop = 0;
  }

  return (
    <div className="cm-app">
      <MenuHeader
        restaurantName={menu.restaurant.name}
        tableLabel={menu.table.label}
        chairLabel={menu.chair.label}
        logoUrl={safeLogoUrl(menu, scene)}
        hoursLabel={todayHoursLabel(menu.hours)}
        query={query}
        onQueryChange={setQuery}
      />
      <section className="cm-ordering-context" aria-label="Ordering location">You’re ordering from {menu.table.label} · {menu.chair.label}</section>
      {menuChanged ? (
        <div className="cm-notice" role="status">
          <p>The menu has changed.</p>
          <Button variant="secondary" onClick={() => window.location.reload()}>
            Reload menu
          </Button>
        </div>
      ) : null}
      <main className="cm-content">
        <CategoryRail categories={sections} activeId={searching ? undefined : section?.id} onSelect={selectCategory} />
        <section className="cm-menu" aria-labelledby="cm-menu-title">
          {/*
            The pause notice belongs to the menu column, not between the header and the dock: the fixed
            shell stays as it is, and the menu itself remains fully readable while ordering is off.
          */}
          {paused ? (
            <div className="cm-paused" role="status">
              <p className="cm-paused__title">Ordering is paused</p>
              <p>{ordering.message}</p>
            </div>
          ) : null}
          <div className="cm-menu__title">
            <h2 id="cm-menu-title">{searching ? "Search results" : (section?.name ?? "Menu")}</h2>
            <p>{shown.length === 1 ? "1 item" : `${shown.length} items`}</p>
          </div>
          {shown.length > 0 ? (
            <ul className="cm-menu__list" ref={listRef}>
              {searching || deals.length === 0 ? null : (
                <li className="cm-menu__deals">
                  <TodayDeals deals={deals} onBuildBundle={setBundleDeal} />
                </li>
              )}
              {shown.map((item) => (
                <DishRow key={item.id} product={item} scene={scene} paused={paused} onOpen={setProduct} />
              ))}
            </ul>
          ) : (
            <>
              {deals.length > 0 && !searching ? <TodayDeals deals={deals} onBuildBundle={setBundleDeal} /> : null}
              <p className="cm-empty">{emptyMessage(menu, searching, query)}</p>
            </>
          )}
        </section>
      </main>
      <CartDock paused={paused} onViewOrder={() => setCartOpen(true)} />
      {product ? <ModifierSheet key={product.id} product={product} scene={scene} paused={paused} onClose={() => setProduct(null)} /> : null}
      {bundleDeal ? (
        <BundleBuilder key={bundleDeal.bundle?.promotionId ?? bundleDeal.name} deal={bundleDeal} menu={menu} scene={scene} onClose={() => setBundleDeal(null)} />
      ) : null}
      {cartOpen ? <CartSheet scene={scene} orderingMode={menu.orderingMode} onClose={() => setCartOpen(false)} /> : null}
    </div>
  );
}

function emptyMessage(menu: PublicMenu, searching: boolean, query: string): string {
  if (searching) return `No dishes match “${query.trim()}”.`;
  if (menu.categories.length === 0) return "This menu has no dishes yet.";
  return "No dishes in this category right now.";
}
