import { describe, expect, it } from "vitest";
import { SCENE, menu } from "./menu.fixture";
import {
  buildCartItem,
  formatClockLabel,
  menuHighlights,
  orderingNotice,
  safeLogoUrl,
  todayHoursLabel,
} from "./menu-model";

describe("cart item display metadata", () => {
  it("keeps only the current scene's uploaded product photo", () => {
    const product = menu.categories[0]!.products[0]!;
    expect(buildCartItem(product, {}, 1, "", SCENE).imageUrl).toBe(product.imageUrl);
    expect(buildCartItem(product, {}, 1, "", "B".repeat(32)).imageUrl).toBeNull();
  });
});

describe("the ordering notice", () => {
  it("says nothing while the restaurant takes orders", () => {
    expect(orderingNotice(menu)).toEqual({
      acceptingOrders: true,
      message: "The restaurant has paused new orders. Please ask a staff member for help.",
    });
  });

  it("uses the restaurant's own message while ordering is paused", () => {
    const paused = { ...menu, ordering: { acceptingOrders: false, message: "We're catching up on orders." } };

    expect(orderingNotice(paused)).toEqual({ acceptingOrders: false, message: "We're catching up on orders." });
  });

  it("falls back to the fixed sentence for a message that is missing, blank or unprintable", () => {
    const fixed = "The restaurant has paused new orders. Please ask a staff member for help.";
    for (const message of [null, "   ", "\u0000\u001f"]) {
      expect(orderingNotice({ ...menu, ordering: { acceptingOrders: false, message } }).message).toBe(fixed);
    }
  });
});

describe("the restaurant's logo on a diner's menu", () => {
  const logoUrl = `/api/public/v1/tables/${SCENE}/product-images/0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90`;

  it("keeps only this scene's own image route", () => {
    expect(safeLogoUrl({ ...menu, restaurant: { ...menu.restaurant, logoUrl } }, SCENE)).toBe(logoUrl);
    expect(safeLogoUrl({ ...menu, restaurant: { ...menu.restaurant, logoUrl } }, "B".repeat(32))).toBeNull();
    expect(safeLogoUrl(menu, SCENE)).toBeNull();
    expect(safeLogoUrl({ ...menu, restaurant: { ...menu.restaurant, logoUrl: "https://cdn.example/logo.png" } }, SCENE))
      .toBeNull();
  });
});

describe("today's hours in one line", () => {
  const hours = (openNow: boolean, today: Array<{ opensAt: string; closesAt: string }>) =>
    ({ timeZone: "Asia/Manila" as const, openNow, today });

  it("names the closing time when today has a single window", () => {
    expect(todayHoursLabel(hours(true, [{ opensAt: "11:00", closesAt: "21:00" }]))).toBe("Open until 9:00 PM");
    expect(todayHoursLabel(hours(true, [{ opensAt: "11:00", closesAt: "24:00" }]))).toBe("Open until midnight");
  });

  it("says only that it is open when today has two windows", () => {
    expect(todayHoursLabel(hours(true, [{ opensAt: "11:00", closesAt: "14:00" }, { opensAt: "17:00", closesAt: "22:00" }])))
      .toBe("Open now");
  });

  it("says it is closed, and nothing at all when no hours are published", () => {
    expect(todayHoursLabel(hours(false, [{ opensAt: "11:00", closesAt: "14:00" }]))).toBe("Closed now");
    expect(todayHoursLabel(hours(false, []))).toBeNull();
    expect(todayHoursLabel(hours(true, []))).toBeNull();
  });

  it("reads a contract clock time the way a diner does", () => {
    expect(formatClockLabel("00:00")).toBe("midnight");
    expect(formatClockLabel("24:00")).toBe("midnight");
    expect(formatClockLabel("09:05")).toBe("9:05 AM");
    expect(formatClockLabel("12:00")).toBe("12:00 PM");
    expect(formatClockLabel("13:30")).toBe("1:30 PM");
    expect(formatClockLabel("nonsense")).toBe("nonsense");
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
