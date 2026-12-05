import { describe, expect, it } from "vitest";
import { cartReducer, cartTotals, lineKey } from "./cart-reducer";
import type { CartBundle, CartItem, CartState } from "./cart-reducer";
import { cartStorageKey, loadCart, saveCart } from "./cart-storage";

const SCENE = "A".repeat(32);
const SISIG = "11111111-1111-4111-8111-111111111111";
const INASAL = "22222222-2222-4222-8222-222222222222";
const IMAGE_ID = "33333333-3333-4333-8333-333333333333";
const IMAGE_URL = `/api/public/v1/tables/${SCENE}/product-images/${IMAGE_ID}`;

function item(overrides: Partial<CartItem> = {}): CartItem {
  return {
    productId: SISIG,
    productName: "Pork sisig",
    unitPriceCentavos: 16500,
    quantity: 1,
    note: "",
    selectedModifiers: [],
    ...overrides,
  };
}

const small = { groupId: "g-size", optionId: "o-small", name: "Small", priceDeltaCentavos: 0 };
const large = { groupId: "g-size", optionId: "o-large", name: "Large", priceDeltaCentavos: 3000 };
const egg = { groupId: "g-extra", optionId: "o-egg", name: "Egg", priceDeltaCentavos: 1500 };
const empty: CartState = { items: [], bundles: [] };

describe("cartReducer", () => {
  it("adds a line and merges a repeat of the same product, modifiers and note", () => {
    let state = cartReducer(empty, { type: "add", item: item({ quantity: 2 }) });
    state = cartReducer(state, { type: "add", item: item({ quantity: 3 }) });
    expect(state.items).toHaveLength(1);
    expect(state.items[0]?.quantity).toBe(5);
  });

  it("merges the same line even when its display image changes", () => {
    let state = cartReducer(empty, { type: "add", item: item({ imageUrl: IMAGE_URL }) });
    state = cartReducer(state, { type: "add", item: item({ imageUrl: null }) });
    expect(state.items).toHaveLength(1);
    expect(state.items[0]?.quantity).toBe(2);
    expect(state.items[0]?.imageUrl).toBe(IMAGE_URL);
  });

  it("keeps the same product with different modifier selections as separate lines", () => {
    let state = cartReducer(empty, { type: "add", item: item({ selectedModifiers: [small] }) });
    state = cartReducer(state, { type: "add", item: item({ unitPriceCentavos: 19500, selectedModifiers: [large] }) });
    expect(state.items.map((line) => line.selectedModifiers[0]?.optionId)).toEqual(["o-small", "o-large"]);
  });

  it("treats the same modifiers in a different order as one line", () => {
    let state = cartReducer(empty, { type: "add", item: item({ selectedModifiers: [small, egg] }) });
    state = cartReducer(state, { type: "add", item: item({ selectedModifiers: [egg, small] }) });
    expect(state.items).toHaveLength(1);
    expect(state.items[0]?.quantity).toBe(2);
  });

  it("keeps the same product and modifiers with different notes as separate lines", () => {
    let state = cartReducer(empty, { type: "add", item: item({ note: "No onions" }) });
    state = cartReducer(state, { type: "add", item: item({ note: "" }) });
    expect(state.items).toHaveLength(2);
  });

  it("sets the quantity of one line and removes a line by key", () => {
    let state = cartReducer(empty, { type: "add", item: item() });
    state = cartReducer(state, { type: "add", item: item({ productId: INASAL, productName: "Chicken inasal", unitPriceCentavos: 15000 }) });
    state = cartReducer(state, { type: "setQuantity", key: lineKey(item()), quantity: 4 });
    expect(state.items[0]?.quantity).toBe(4);
    state = cartReducer(state, { type: "remove", key: lineKey(item()) });
    expect(state.items.map((line) => line.productId)).toEqual([INASAL]);
  });

  it("keeps quantity between 1 and 99", () => {
    let state = cartReducer(empty, { type: "add", item: item({ quantity: 98 }) });
    state = cartReducer(state, { type: "add", item: item({ quantity: 5 }) });
    expect(state.items[0]?.quantity).toBe(99);
    state = cartReducer(state, { type: "setQuantity", key: lineKey(item()), quantity: 0 });
    expect(state.items[0]?.quantity).toBe(1);
    state = cartReducer(state, { type: "setQuantity", key: lineKey(item()), quantity: 500 });
    expect(state.items[0]?.quantity).toBe(99);
  });

  it("ignores invalid additions and quantities", () => {
    for (const bad of [item({ quantity: 0 }), item({ quantity: 1.5 }), item({ unitPriceCentavos: -1 }), item({ unitPriceCentavos: 10.5 })]) {
      expect(cartReducer(empty, { type: "add", item: bad })).toBe(empty);
    }
    const state = cartReducer(empty, { type: "add", item: item() });
    expect(cartReducer(state, { type: "setQuantity", key: lineKey(item()), quantity: Number.NaN })).toBe(state);
  });

  it("limits notes to 500 characters", () => {
    const state = cartReducer(empty, { type: "add", item: item({ note: "x".repeat(600) }) });
    expect(state.items[0]?.note).toHaveLength(500);
  });

  it("clears the cart", () => {
    const state = cartReducer({ items: [item()], bundles: [] }, { type: "clear" });
    expect(state.items).toEqual([]);
  });
});

describe("cartTotals", () => {
  it("sums quantity and integer centavos across lines", () => {
    const totals = cartTotals([
      item({ quantity: 2, unitPriceCentavos: 16500 }),
      item({ productId: INASAL, quantity: 1, unitPriceCentavos: 18050 }),
    ]);
    expect(totals).toEqual({ itemCount: 3, totalCentavos: 51050 });
  });

  it("is zero for an empty cart", () => {
    expect(cartTotals([])).toEqual({ itemCount: 0, totalCentavos: 0 });
  });
});

describe("session cart persistence", () => {
  it("uses one key per scene and menu version", () => {
    expect(cartStorageKey(SCENE, 7)).toBe(`quickdish.cart.${SCENE}.7`);
  });

  it("restores a saved cart for the same scene and menu version", () => {
    const storage = window.sessionStorage;
    storage.clear();
    saveCart(storage, SCENE, 7, [item({ selectedModifiers: [large] })]);
    expect(loadCart(storage, SCENE, 7)).toEqual({ items: [item({ selectedModifiers: [large] })], bundles: [] });
  });

  it("keeps same-scene photos on direct and bundled items", () => {
    const storage = window.sessionStorage;
    storage.clear();
    const bundle: CartBundle = {
      instanceId: "bundle-1",
      promotionId: "44444444-4444-4444-8444-444444444444",
      revision: 1,
      name: "Barkada meal",
      priceCentavos: 25000,
      groups: [{ groupPosition: 0, items: [item({ imageUrl: IMAGE_URL })] }],
    };
    saveCart(storage, SCENE, 7, [item({ imageUrl: IMAGE_URL })], [bundle]);
    const restored = loadCart(storage, SCENE, 7);
    expect(restored.items[0]?.imageUrl).toBe(IMAGE_URL);
    expect(restored.bundles[0]?.groups[0]?.items[0]?.imageUrl).toBe(IMAGE_URL);
  });

  it("strips external and cross-scene photos before they enter storage", () => {
    const storage = window.sessionStorage;
    storage.clear();
    const otherSceneUrl = `/api/public/v1/tables/${"B".repeat(32)}/product-images/${IMAGE_ID}`;
    saveCart(storage, SCENE, 7, [item({ imageUrl: "https://evil.example/sisig.jpg" }), item({ productId: INASAL, imageUrl: otherSceneUrl })]);
    expect(storage.getItem(cartStorageKey(SCENE, 7))).not.toMatch(/evil\.example|product-images/);
    expect(loadCart(storage, SCENE, 7).items.every((line) => line.imageUrl === undefined)).toBe(true);
  });

  it("sanitizes unsafe photos already present in an older stored cart", () => {
    const storage = window.sessionStorage;
    storage.clear();
    storage.setItem(cartStorageKey(SCENE, 7), JSON.stringify({ items: [item({ imageUrl: "https://evil.example/sisig.jpg" })], bundles: [] }));
    expect(loadCart(storage, SCENE, 7)).toEqual({ items: [item()], bundles: [] });
  });

  it("discards stale carts of other menu versions for the same scene only", () => {
    const storage = window.sessionStorage;
    storage.clear();
    const otherScene = "B".repeat(32);
    saveCart(storage, SCENE, 7, [item()]);
    saveCart(storage, otherScene, 7, [item()]);
    expect(loadCart(storage, SCENE, 8)).toEqual({ items: [], bundles: [] });
    expect(storage.getItem(cartStorageKey(SCENE, 7))).toBeNull();
    expect(storage.getItem(cartStorageKey(otherScene, 7))).not.toBeNull();
  });

  it("drops stored data that is not a valid cart", () => {
    const storage = window.sessionStorage;
    storage.clear();
    storage.setItem(cartStorageKey(SCENE, 7), JSON.stringify([{ productId: SISIG, quantity: 1000 }]));
    expect(loadCart(storage, SCENE, 7)).toEqual({ items: [], bundles: [] });
    expect(storage.getItem(cartStorageKey(SCENE, 7))).toBeNull();
    storage.setItem(cartStorageKey(SCENE, 7), "{not json");
    expect(loadCart(storage, SCENE, 7)).toEqual({ items: [], bundles: [] });
  });

  it("removes the stored cart when it becomes empty", () => {
    const storage = window.sessionStorage;
    storage.clear();
    saveCart(storage, SCENE, 7, [item()]);
    saveCart(storage, SCENE, 7, []);
    expect(storage.getItem(cartStorageKey(SCENE, 7))).toBeNull();
  });

  it("never writes to localStorage", () => {
    window.localStorage.clear();
    window.sessionStorage.clear();
    saveCart(window.sessionStorage, SCENE, 7, [item()]);
    expect(window.localStorage.length).toBe(0);
  });
});
