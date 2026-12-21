import { describe, expect, it } from "vitest";
import {
  duplicateNameNote,
  filterCategories,
  moveInOrder,
  nextPosition,
  orderChanges,
  summarizeCategories,
  toCategoryViews,
  validateCategoryName,
  validatePosition,
} from "./category-view";

const mains = { id: "11111111-1111-4111-8111-111111111111", name: "Mains", position: 1, available: true, stationId: null, stationName: null };
const sides = { id: "22222222-2222-4222-8222-222222222222", name: "Sides", position: 2, available: true, stationId: null, stationName: null };
const drinks = { id: "33333333-3333-4333-8333-333333333333", name: "Drinks", position: 3, available: false, stationId: null, stationName: null };

function product(id: string, categoryId: string, name: string, position: number, available = true) {
  return {
    id,
    categoryId,
    name,
    description: null,
    priceCentavos: 19_900,
    currency: "PHP" as const,
    position,
    available,
    chefRecommended: false,
    lowStock: false,
    soldOut: false,
    taxTreatment: "VATABLE" as const,
    statutoryDiscountEligible: true,
    imageId: null,
    imageUrl: null,
    stationOverride: false,
    stationId: null,
    modifierGroups: [],
  };
}

const products = [
  product("aaaaaaaa-0000-4000-8000-000000000001", mains.id, "Chicken Adobo", 1),
  product("aaaaaaaa-0000-4000-8000-000000000002", mains.id, "Pancit Canton", 2),
  product("aaaaaaaa-0000-4000-8000-000000000003", sides.id, "Garlic Rice", 2),
  product("aaaaaaaa-0000-4000-8000-000000000004", sides.id, "Lumpiang Shanghai", 1, false),
];

describe("category view model", () => {
  it("groups products under their category in the order guests browse", () => {
    const views = toCategoryViews([drinks, mains, sides], products);

    expect(views.map((view) => view.name)).toEqual(["Mains", "Sides", "Drinks"]);
    expect(views[0].products.map((item) => item.name)).toEqual(["Chicken Adobo", "Pancit Canton"]);
    expect(views[1].products.map((item) => item.name)).toEqual(["Lumpiang Shanghai", "Garlic Rice"]);
    expect(views[2].products).toEqual([]);
  });

  it("uses only the uploaded product photo shown to customers", () => {
    const uploadedUrl = "https://images.example.test/adobo.webp";
    const withPhoto = { ...products[0], imageId: "bbbbbbbb-0000-4000-8000-000000000001", imageUrl: uploadedUrl };
    const [view] = toCategoryViews([mains], [withPhoto, ...products.slice(1)]);

    expect(view.products[0].imageUrl).toBe(`/api/catalog/product-images/${withPhoto.imageId}`);
    expect(view.products[1].imageUrl).toBeUndefined();
    expect(view.palette).toBe("peach");
    expect(view.caption).toBe("Hearty favorites for every appetite.");
  });

  it("counts products and spots any whose category is gone", () => {
    const orphan = product("aaaaaaaa-0000-4000-8000-000000000009", drinks.id, "Iced Tea", 1);

    expect(summarizeCategories([mains, sides], [...products, orphan]))
      .toEqual({ categories: 2, products: 5, uncategorized: 1 });
    expect(summarizeCategories([mains, sides, drinks], [...products, orphan]).uncategorized).toBe(0);
  });

  it("searches by category name, category copy and the dishes inside", () => {
    const views = toCategoryViews([mains, sides, drinks], products);

    expect(filterCategories(views, "  ").map((view) => view.name)).toEqual(["Mains", "Sides", "Drinks"]);
    expect(filterCategories(views, "side").map((view) => view.name)).toEqual(["Sides"]);
    expect(filterCategories(views, "lumpiang").map((view) => view.name)).toEqual(["Sides"]);
    expect(filterCategories(views, "refreshers").map((view) => view.name)).toEqual(["Drinks"]);
    expect(filterCategories(views, "sushi")).toEqual([]);
  });

  it("moves one entry and leaves an out-of-range move alone", () => {
    expect(moveInOrder(["a", "b", "c"], 2, 0)).toEqual(["c", "a", "b"]);
    expect(moveInOrder(["a", "b", "c"], 0, 1)).toEqual(["b", "a", "c"]);
    expect(moveInOrder(["a", "b", "c"], 0, 3)).toEqual(["a", "b", "c"]);
  });

  it("writes positions 1, 2, 3 and only for the categories that moved", () => {
    const views = toCategoryViews([mains, sides, drinks], products);
    const changes = orderChanges([views[1], views[0], views[2]]);

    expect(changes.map((change) => [change.name, change.body.position])).toEqual([["Sides", 1], ["Mains", 2]]);
    expect(changes[0].body).toEqual({ name: "Sides", position: 1, available: true, stationId: null });
    expect(orderChanges(views)).toEqual([]);
  });

  it("offers a new category the position after everything else", () => {
    expect(nextPosition([mains, drinks])).toBe(4);
    expect(nextPosition([])).toBe(1);
  });

  it("rejects a blank name and an unusable position before a request is spent", () => {
    expect(validateCategoryName("   ")).toMatch(/Enter a category name/);
    expect(validateCategoryName("x".repeat(81))).toMatch(/at most 80/);
    expect(validateCategoryName(" Mains ")).toBeUndefined();
    expect(validatePosition("1.5")).toMatch(/whole number/);
    expect(validatePosition("20000")).toMatch(/between 0 and 10000/);
    expect(validatePosition("2")).toBeUndefined();
  });

  it("notes a duplicate name without blocking it, because the API allows one", () => {
    expect(duplicateNameNote("mains", [mains, sides])).toMatch(/Another category is already called/);
    expect(duplicateNameNote("Mains", [mains], mains.id)).toBeUndefined();
    expect(duplicateNameNote("Desserts", [mains])).toBeUndefined();
  });
});
