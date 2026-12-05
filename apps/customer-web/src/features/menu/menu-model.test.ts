import { describe, expect, it } from "vitest";
import { SCENE, menu } from "./menu.fixture";
import { buildCartItem, menuHighlights } from "./menu-model";

describe("cart item display metadata", () => {
  it("keeps only the current scene's uploaded product photo", () => {
    const product = menu.categories[0]!.products[0]!;
    expect(buildCartItem(product, {}, 1, "", SCENE).imageUrl).toBe(product.imageUrl);
    expect(buildCartItem(product, {}, 1, "", "B".repeat(32)).imageUrl).toBeNull();
  });
});

describe("menuHighlights", () => {
  it("sorts merchant popularity by rank and preserves menu order for chef recommendations", () => {
    const first = menu.categories[0]!.products[0]!;
    const second = menu.categories[0]!.products[1]!;
    const third = menu.categories[0]!.products[2]!;
    const highlighted = {
      ...menu,
      categories: [{
        ...menu.categories[0]!,
        products: [
          { ...first, mostOrderedRank: 2, chefRecommended: true },
          { ...second, mostOrderedRank: 1, chefRecommended: false },
          { ...third, mostOrderedRank: null, chefRecommended: true },
          { ...first, mostOrderedRank: 2, chefRecommended: true },
        ],
      }, ...menu.categories.slice(1)],
    };

    const result = menuHighlights(highlighted);

    expect(result.mostOrdered.map((product) => product.name)).toEqual(["Garlic fried rice", "Pork sisig"]);
    expect(result.chefRecommended.map((product) => product.name)).toEqual(["Pork sisig", "Chicken inasal"]);
  });

  it("returns empty sections when the merchant has no highlights", () => {
    expect(menuHighlights(menu)).toEqual({ mostOrdered: [], chefRecommended: [] });
  });
});
