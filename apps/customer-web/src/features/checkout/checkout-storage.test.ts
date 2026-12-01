import { beforeEach, describe, expect, it } from "vitest";
import { cartStorageKey, loadCart, saveCart } from "../cart/cart-storage";
import { buildCheckoutRequest, checkoutFingerprint } from "./checkout-request";
import { getClientRequestId, orderRecordKey, parseOrderRecord, releaseFailedOrder, saveOrderRecord, settlePaidOrder } from "./checkout-storage";
import { CLIENT_REQUEST_ID, MENU_VERSION, ORDER_ID, SCENE, cartItems } from "./checkout.fixture";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
let storage: Storage;

beforeEach(() => {
  storage = window.sessionStorage;
});

describe("getClientRequestId", () => {
  it("creates one canonical UUID per scene and cart fingerprint and reuses it", () => {
    const fingerprint = checkoutFingerprint(cartItems());
    const first = getClientRequestId(storage, SCENE, fingerprint);
    expect(first).toMatch(UUID);
    expect(getClientRequestId(storage, SCENE, fingerprint)).toBe(first);
    expect(getClientRequestId(storage, SCENE, fingerprint)).toBe(first);
  });

  it("makes a new id when the cart changes", () => {
    const first = getClientRequestId(storage, SCENE, "cart-a");
    const second = getClientRequestId(storage, SCENE, "cart-b");
    expect(second).not.toBe(first);
    expect(getClientRequestId(storage, SCENE, "cart-b")).toBe(second);
  });

  it("keeps scenes apart", () => {
    const other = "Zz9_-".repeat(6) + "Zz";
    expect(getClientRequestId(storage, other, "cart-a")).not.toBe(getClientRequestId(storage, SCENE, "cart-a"));
  });

  it("replaces a stored value that is not a canonical lowercase UUID", () => {
    storage.setItem(`quickdish.checkout.${SCENE}`, JSON.stringify({ fingerprint: "cart-a", clientRequestId: CLIENT_REQUEST_ID.toUpperCase() }));
    expect(getClientRequestId(storage, SCENE, "cart-a")).toMatch(UUID);
    storage.setItem(`quickdish.checkout.${SCENE}`, "{not json");
    expect(getClientRequestId(storage, SCENE, "cart-a")).toMatch(UUID);
  });

  it("still returns an id when storage refuses writes", () => {
    const broken = { getItem: () => null, setItem: () => { throw new Error("full"); }, removeItem: () => undefined } as unknown as Storage;
    expect(getClientRequestId(broken, SCENE, "cart-a")).toMatch(UUID);
  });

});

const loadOrderRecord = (store: Storage, id: string) => parseOrderRecord(store.getItem(orderRecordKey(id)));

describe("order records", () => {
  const request = () => buildCheckoutRequest(cartItems(), CLIENT_REQUEST_ID);

  it("round-trips scene, menu version and the exact request", () => {
    saveOrderRecord(storage, ORDER_ID, { scene: SCENE, menuVersion: MENU_VERSION, request: request() });
    expect(loadOrderRecord(storage, ORDER_ID)).toEqual({ scene: SCENE, menuVersion: MENU_VERSION, request: request() });
  });

  it("returns nothing for a missing, malformed or tampered record", () => {
    expect(loadOrderRecord(storage, ORDER_ID)).toBeNull();
    storage.setItem(`quickdish.order.${ORDER_ID}`, "{nope");
    expect(loadOrderRecord(storage, ORDER_ID)).toBeNull();
    storage.setItem(`quickdish.order.${ORDER_ID}`, JSON.stringify({ scene: "short", menuVersion: 1, request: request() }));
    expect(loadOrderRecord(storage, ORDER_ID)).toBeNull();
    storage.setItem(`quickdish.order.${ORDER_ID}`, JSON.stringify({ scene: SCENE, menuVersion: 1, request: { ...request(), price: 1 } }));
    expect(loadOrderRecord(storage, ORDER_ID)).toBeNull();
  });
});

describe("settlePaidOrder and releaseFailedOrder", () => {
  function placeOrder() {
    saveCart(storage, SCENE, MENU_VERSION, cartItems());
    const clientRequestId = getClientRequestId(storage, SCENE, checkoutFingerprint(cartItems()));
    const record = { scene: SCENE, menuVersion: MENU_VERSION, request: buildCheckoutRequest(cartItems(), clientRequestId) };
    saveOrderRecord(storage, ORDER_ID, record);
    return record;
  }

  it("clears the cart and the request id of the order that was paid", () => {
    const record = placeOrder();
    settlePaidOrder(storage, record);
    expect(storage.getItem(cartStorageKey(SCENE, MENU_VERSION))).toBeNull();
    expect(storage.getItem(`quickdish.checkout.${SCENE}`)).toBeNull();
  });

  it("keeps a cart the diner changed after placing the order", () => {
    const record = placeOrder();
    const changed = cartItems().map((line, i) => (i === 0 ? { ...line, quantity: 5 } : line));
    saveCart(storage, SCENE, MENU_VERSION, changed);
    settlePaidOrder(storage, record);
    expect(loadCart(storage, SCENE, MENU_VERSION)).toEqual({ items: changed, bundles: [] });
  });

  it("keeps the cart but drops the request id of a failed order, so the next try is a new order", () => {
    const record = placeOrder();
    const before = storage.getItem(`quickdish.checkout.${SCENE}`);
    expect(before).not.toBeNull();
    releaseFailedOrder(storage, record);
    expect(storage.getItem(`quickdish.checkout.${SCENE}`)).toBeNull();
    expect(loadCart(storage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
  });

  it("does not drop a newer request id that belongs to a different cart", () => {
    const record = placeOrder();
    const newer = getClientRequestId(storage, SCENE, "a-different-cart");
    releaseFailedOrder(storage, record);
    settlePaidOrder(storage, record);
    expect(getClientRequestId(storage, SCENE, "a-different-cart")).toBe(newer);
  });
});
