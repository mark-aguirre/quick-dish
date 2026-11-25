import { z } from "zod";
import { MAX_NOTE_LENGTH, MAX_QUANTITY, MIN_QUANTITY } from "./cart-reducer";
import type { CartItem } from "./cart-reducer";

const KEY_PREFIX = "quickdish.cart.";

const centavos = z.number().int().min(0).max(Number.MAX_SAFE_INTEGER);

const cartItemSchema = z.object({
  productId: z.string().min(1).max(64),
  productName: z.string().min(1).max(500),
  unitPriceCentavos: centavos,
  quantity: z.number().int().min(MIN_QUANTITY).max(MAX_QUANTITY),
  note: z.string().max(MAX_NOTE_LENGTH),
  selectedModifiers: z
    .array(
      z.object({
        groupId: z.string().min(1).max(64),
        optionId: z.string().min(1).max(64),
        name: z.string().min(1).max(500),
        priceDeltaCentavos: centavos,
      }),
    )
    .max(100),
});

const cartSchema = z.array(cartItemSchema).max(200);

/** The sessionStorage key of one scene at one menu version. */
export function cartStorageKey(scene: string, menuVersion: number): string {
  return `${KEY_PREFIX}${scene}.${menuVersion}`;
}

/**
 * Reads the cart saved for this scene and menu version. Carts the same scene saved under any other menu
 * version are stale and are deleted. Unreadable or invalid data is deleted and counts as an empty cart.
 */
export function loadCart(storage: Storage, scene: string, menuVersion: number): CartItem[] {
  const currentKey = cartStorageKey(scene, menuVersion);
  try {
    const scenePrefix = `${KEY_PREFIX}${scene}.`;
    for (let index = storage.length - 1; index >= 0; index -= 1) {
      const key = storage.key(index);
      if (key !== null && key.startsWith(scenePrefix) && key !== currentKey) storage.removeItem(key);
    }
    const raw = storage.getItem(currentKey);
    if (raw === null) return [];
    const parsed = cartSchema.safeParse(JSON.parse(raw));
    if (parsed.success) return parsed.data;
    storage.removeItem(currentKey);
  } catch {
    try {
      storage.removeItem(currentKey);
    } catch {
      // Storage is unavailable; the cart simply lives in memory.
    }
  }
  return [];
}

/** Saves the cart, or removes the key when the cart is empty. Storage failures are ignored. */
export function saveCart(storage: Storage, scene: string, menuVersion: number, items: readonly CartItem[]): void {
  const key = cartStorageKey(scene, menuVersion);
  try {
    if (items.length === 0) storage.removeItem(key);
    else storage.setItem(key, JSON.stringify(items));
  } catch {
    // Storage is full or unavailable; the cart simply lives in memory.
  }
}
