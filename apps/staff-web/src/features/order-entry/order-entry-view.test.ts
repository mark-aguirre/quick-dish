// @vitest-environment node
import { describe, expect, it } from "vitest";
import {
  MAX_LINES,
  addCartLine,
  cartPreviewCentavos,
  cartQuantityByProduct,
  cartUnitCount,
  channelNeedsTable,
  lineKey,
  lineUnitPriceCentavos,
  modifierGroupError,
  modifierSelectionComplete,
  needsModifierChoice,
  orderEntryRefusal,
  productsInCategory,
  setCartLineNote,
  setCartLineQuantity,
  tabRoundRefusal,
  toCheckoutItems,
  toggleModifierOption,
} from "./order-entry-view";
import type { CartLine, ModifierGroup, Product } from "./order-entry-view";

const COFFEE = "11111111-1111-4111-8111-111111111111";
const ADOBO = "22222222-2222-4222-8222-222222222222";
const DRINKS = "33333333-3333-4333-8333-333333333333";
const MAINS = "44444444-4444-4444-8444-444444444444";

function group(overrides: Partial<ModifierGroup> = {}): ModifierGroup {
  return {
    id: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1",
    name: "Size",
    minSelections: 0,
    maxSelections: 1,
    required: false,
    position: 0,
    options: [
      { id: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1", name: "Regular", priceDeltaCentavos: 0, position: 0, available: true },
      { id: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2", name: "Large", priceDeltaCentavos: 2000, position: 1, available: true },
    ],
    ...overrides,
  };
}

function product(overrides: Partial<Product> = {}): Product {
  return {
    id: COFFEE,
    categoryId: DRINKS,
    name: "Barako coffee",
    priceCentavos: 9000,
    currency: "PHP",
    taxTreatment: "VATABLE",
    statutoryDiscountEligible: true,
    position: 0,
    available: true,
    chefRecommended: false,
    lowStock: false,
    soldOut: false,
    stationOverride: false,
    stationId: null,
    modifierGroups: [],
    ...overrides,
  };
}

function line(overrides: Partial<CartLine> = {}): CartLine {
  return { key: lineKey(COFFEE, []), productId: COFFEE, name: "Barako coffee", unitPriceCentavos: 9000, quantity: 1, note: "", modifiers: [], ...overrides };
}

describe("counter order entry", () => {
  it("asks for a table only for a dine-in order", () => {
    expect(channelNeedsTable("DINE_IN_STAFF")).toBe(true);
    expect(channelNeedsTable("TAKEOUT")).toBe(false);
  });

  it("makes one line of the same product and options, and two of different ones", () => {
    const large = ["bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2"];
    expect(lineKey(COFFEE, large)).toBe(lineKey(COFFEE, [...large]));
    expect(lineKey(COFFEE, large)).not.toBe(lineKey(COFFEE, []));

    const merged = addCartLine([line()], line());
    expect(merged).toHaveLength(1);
    expect(merged[0].quantity).toBe(2);

    const separate = addCartLine([line()], line({ key: lineKey(COFFEE, large), unitPriceCentavos: 11_000, modifiers: [{ id: large[0], group: "Size", name: "Large", priceDeltaCentavos: 2000 }] }));
    expect(separate).toHaveLength(2);
  });

  it("takes no line past the contract's 50-line limit", () => {
    const full = Array.from({ length: MAX_LINES }, (_, index) => line({ key: `line-${index}` }));

    expect(addCartLine(full, line({ key: "one-too-many" }))).toHaveLength(MAX_LINES);
    expect(addCartLine(full, line({ key: "line-7" }))[7].quantity).toBe(2);
  });

  it("prices a line as the product plus its chosen options, and totals the cart from it", () => {
    const chosen = [{ id: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2", group: "Size", name: "Large", priceDeltaCentavos: 2000 }];

    expect(lineUnitPriceCentavos(product(), chosen)).toBe(11_000);
    expect(cartPreviewCentavos([line({ quantity: 2 }), line({ key: "second", unitPriceCentavos: 11_000 })])).toBe(29_000);
    expect(cartUnitCount([line({ quantity: 2 }), line({ key: "second" })])).toBe(3);
  });

  it("counts a product's units across every line of it, so its tile can say what the order holds", () => {
    const large = [{ id: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2", group: "Size", name: "Large", priceDeltaCentavos: 2000 }];
    const counts = cartQuantityByProduct([
      line({ quantity: 2 }),
      line({ key: lineKey(COFFEE, [large[0].id]), unitPriceCentavos: 11_000, modifiers: large }),
      line({ key: lineKey(ADOBO, []), productId: ADOBO, name: "Adobo", quantity: 3 }),
    ]);

    expect(counts.get(COFFEE)).toBe(3);
    expect(counts.get(ADOBO)).toBe(3);
    expect(cartQuantityByProduct([]).size).toBe(0);
  });

  it("drops a line whose quantity reaches zero and keeps its note otherwise", () => {
    expect(setCartLineQuantity([line()], line().key, 0)).toEqual([]);
    expect(setCartLineQuantity([line()], line().key, 4)[0].quantity).toBe(4);
    expect(setCartLineNote([line()], line().key, " extra hot ")[0].note).toBe(" extra hot ");
  });

  it("sends the contract's checkout lines, leaving out an empty note and an empty option list", () => {
    const items = toCheckoutItems([
      line({ note: "  extra hot  " }),
      line({ key: "second", productId: ADOBO, note: "   ", modifiers: [{ id: "opt-1", group: "Size", name: "Large", priceDeltaCentavos: 2000 }] }),
    ]);

    expect(items[0]).toEqual({ productId: COFFEE, quantity: 1, note: "extra hot" });
    expect(items[1]).toEqual({ productId: ADOBO, quantity: 1, modifierOptionIds: ["opt-1"] });
  });

  it("enforces the diner sheet's group rules rather than inventing its own", () => {
    const required = group({ required: true, minSelections: 1, maxSelections: 1 });
    const upToTwo = group({ maxSelections: 2 });
    const [regular, large] = required.options.map((option) => option.id);

    expect(modifierGroupError(required, [])).toBe("Choose one.");
    expect(modifierGroupError(required, [regular])).toBeUndefined();
    expect(modifierGroupError(upToTwo, [regular, large])).toBeUndefined();
    expect(modifierGroupError(group({ minSelections: 2, maxSelections: 3 }), [regular])).toBe("Choose at least 2.");
    expect(modifierSelectionComplete(product({ modifierGroups: [required] }), [])).toBe(false);
    expect(modifierSelectionComplete(product({ modifierGroups: [required] }), [large])).toBe(true);
  });

  it("replaces the choice in a single-choice group and refuses one past a group's maximum", () => {
    const single = group({ maxSelections: 1 });
    const upToTwo = group({ maxSelections: 2, options: [...group().options, { id: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb3", name: "Extra shot", priceDeltaCentavos: 3000, position: 2, available: true }] });
    const [regular, large, extra] = upToTwo.options.map((option) => option.id);

    expect(toggleModifierOption(single, [regular], large)).toEqual([large]);
    expect(toggleModifierOption(single, [regular], regular)).toEqual([]);
    expect(toggleModifierOption(upToTwo, [regular, large], extra)).toEqual([regular, large]);
  });

  it("opens the option dialog only for a product that has options to choose", () => {
    expect(needsModifierChoice(product())).toBe(false);
    expect(needsModifierChoice(product({ modifierGroups: [group()] }))).toBe(true);
  });

  it("shows a category's products in the order the restaurant laid the menu out", () => {
    const menu = [
      product({ id: ADOBO, categoryId: MAINS, name: "Adobo", position: 1 }),
      product({ id: COFFEE, categoryId: DRINKS, name: "Barako coffee", position: 0 }),
    ];

    expect(productsInCategory(menu, DRINKS).map((item) => item.name)).toEqual(["Barako coffee"]);
    expect(productsInCategory(menu, undefined).map((item) => item.name)).toEqual(["Barako coffee", "Adobo"]);
  });

  it("says every refusal in the console's own words", () => {
    expect(orderEntryRefusal("staff-order-not-available")).toContain("table tabs");
    // Table-tab mode is no longer a dead end: the sentence names the way through it.
    expect(orderEntryRefusal("staff-order-not-available")).toContain("add a round to it");
    expect(orderEntryRefusal("ordering-paused")).toContain("paused");
    expect(orderEntryRefusal("product-sold-out")).toContain("sold out");
    expect(orderEntryRefusal("not-found")).toContain("table");
    expect(orderEntryRefusal(undefined)).toContain("Nothing was charged");
  });

  it("says a refused round in the round screen's own words, never the backend's", () => {
    expect(tabRoundRefusal("tab-settling")).toBe("This table has asked for the bill. Pay the shares or cancel the split before adding more food.");
    expect(tabRoundRefusal("tab-closed")).toBe("This tab is closed. Start a new tab for the table.");
    expect(tabRoundRefusal("ordering-paused")).toContain("paused");
    expect(tabRoundRefusal("product-sold-out")).toContain("sold out");
    expect(tabRoundRefusal("not-found")).toContain("Tabs");
    expect(tabRoundRefusal("request-key-reused")).toContain("already sent");
    expect(tabRoundRefusal("forbidden")).toBe("Your account can't add rounds.");
    // A round is cooked, not charged, so the fallback promises nothing about money.
    expect(tabRoundRefusal(undefined)).toBe("We couldn't send this round. Nothing was ordered. Try again.");
  });
});
