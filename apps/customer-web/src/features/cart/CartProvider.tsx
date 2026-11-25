"use client";

import { createContext, useCallback, useContext, useMemo, useSyncExternalStore } from "react";
import type { ReactNode } from "react";
import { cartTotals } from "./cart-reducer";
import type { CartItem } from "./cart-reducer";
import { createCartStore } from "./cart-store";

export interface CartApi {
  items: readonly CartItem[];
  itemCount: number;
  totalCentavos: number;
  add(item: CartItem): void;
  setQuantity(key: string, quantity: number): void;
  remove(key: string): void;
  clear(): void;
}

const CartContext = createContext<CartApi | null>(null);

interface CartProviderProps {
  scene: string;
  menuVersion: number;
  children: ReactNode;
}

/** Holds the diner's cart for one table scene and menu version, saved in sessionStorage only. */
export function CartProvider({ scene, menuVersion, children }: CartProviderProps) {
  const store = useMemo(() => createCartStore(scene, menuVersion), [scene, menuVersion]);
  const state = useSyncExternalStore(store.subscribe, store.getSnapshot, store.getServerSnapshot);
  const add = useCallback((item: CartItem) => store.dispatch({ type: "add", item }), [store]);
  const setQuantity = useCallback((key: string, quantity: number) => store.dispatch({ type: "setQuantity", key, quantity }), [store]);
  const remove = useCallback((key: string) => store.dispatch({ type: "remove", key }), [store]);
  const clear = useCallback(() => store.dispatch({ type: "clear" }), [store]);
  const value = useMemo<CartApi>(() => {
    const { itemCount, totalCentavos } = cartTotals(state.items);
    return { items: state.items, itemCount, totalCentavos, add, setQuantity, remove, clear };
  }, [state, add, setQuantity, remove, clear]);
  return <CartContext.Provider value={value}>{children}</CartContext.Provider>;
}

export function useCart(): CartApi {
  const cart = useContext(CartContext);
  if (!cart) throw new Error("useCart must be used inside CartProvider.");
  return cart;
}
