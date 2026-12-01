import { cartReducer } from "./cart-reducer";
import type { CartAction, CartState } from "./cart-reducer";
import { loadCart, saveCart } from "./cart-storage";

const EMPTY_CART: CartState = { items: [], bundles: [] };

export interface CartStore {
  subscribe(listener: () => void): () => void;
  getSnapshot(): CartState;
  /** The cart rendered on the server and during hydration: always empty, so markup matches. */
  getServerSnapshot(): CartState;
  dispatch(action: CartAction): void;
}

function sessionStorageOrUndefined(): Storage | undefined {
  try {
    return typeof window === "undefined" ? undefined : window.sessionStorage;
  } catch {
    return undefined;
  }
}

/**
 * A cart for one scene and menu version, backed by sessionStorage and shaped for `useSyncExternalStore`.
 * Saved data is read on the first client snapshot, not on the server, and every change is saved at once.
 */
export function createCartStore(scene: string, menuVersion: number, getStorage: () => Storage | undefined = sessionStorageOrUndefined): CartStore {
  const listeners = new Set<() => void>();
  let state: CartState | undefined;

  function current(): CartState {
    if (state === undefined) {
      const storage = getStorage();
      const saved = storage ? loadCart(storage, scene, menuVersion) : { items: [], bundles: [] };
      state = saved.items.length === 0 && saved.bundles.length === 0 ? EMPTY_CART : { items: saved.items, bundles: saved.bundles };
    }
    return state;
  }

  return {
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getSnapshot: current,
    getServerSnapshot: () => EMPTY_CART,
    dispatch(action) {
      const next = cartReducer(current(), action);
      if (next === state) return;
      state = next;
      const storage = getStorage();
      if (storage) saveCart(storage, scene, menuVersion, next.items, next.bundles);
      listeners.forEach((listener) => listener());
    },
  };
}
