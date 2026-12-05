import { z } from "zod";
import { safeProductImageUrl } from "../../lib/product-image";
import { MAX_NOTE_LENGTH, MAX_QUANTITY, MIN_QUANTITY } from "./cart-reducer";
import type { CartBundle, CartItem } from "./cart-reducer";

const KEY_PREFIX = "quickdish.cart.";

const centavos = z.number().int().min(0).max(Number.MAX_SAFE_INTEGER);

const cartItemSchema = z.object({
  productId: z.string().min(1).max(64),
  productName: z.string().min(1).max(500),
  imageUrl: z.string().max(2048).nullable().optional(),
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

const cartItemsSchema = z.array(cartItemSchema).max(200);

const cartBundleSchema = z.object({
  instanceId: z.string().min(1).max(64),
  promotionId: z.string().min(1).max(64),
  revision: z.number().int().min(1),
  name: z.string().min(1).max(500),
  priceCentavos: centavos,
  groups: z
    .array(
      z.object({
        groupPosition: z.number().int().min(0).max(99),
        items: z.array(cartItemSchema).min(1).max(99),
      }),
    )
    .min(1)
    .max(10),
});

/**
 * The saved cart. A cart saved before bundles existed is a bare array of items; it is read as items with no
 * bundles rather than discarded, so a diner who reloads the page keeps what they chose.
 */
const savedCartSchema = z.union([
  z.object({ items: cartItemsSchema, bundles: z.array(cartBundleSchema).max(10) }),
  cartItemsSchema.transform((items) => ({ items, bundles: [] as CartBundle[] })),
]);

/** What one scene's storage holds: the diner's own lines and the bundles they filled. */
export interface SavedCart {
  items: CartItem[];
  bundles: CartBundle[];
}

function sanitizeItem({ imageUrl, ...item }: CartItem, scene: string): CartItem {
  const safeImageUrl = safeProductImageUrl(imageUrl, scene);
  return safeImageUrl === null ? item : { ...item, imageUrl: safeImageUrl };
}

function sanitizeCart(cart: SavedCart, scene: string): SavedCart {
  return {
    items: cart.items.map((item) => sanitizeItem(item, scene)),
    bundles: cart.bundles.map((bundle) => ({
      ...bundle,
      groups: bundle.groups.map((group) => ({
        ...group,
        items: group.items.map((item) => sanitizeItem(item, scene)),
      })),
    })),
  };
}

/** The sessionStorage key of one scene at one menu version. */
export function cartStorageKey(scene: string, menuVersion: number): string {
  return `${KEY_PREFIX}${scene}.${menuVersion}`;
}

/**
 * Reads the cart saved for this scene and menu version. Carts the same scene saved under any other menu
 * version are stale and are deleted. Unreadable or invalid data is deleted and counts as an empty cart.
 */
export function loadCart(storage: Storage, scene: string, menuVersion: number): SavedCart {
  const currentKey = cartStorageKey(scene, menuVersion);
  try {
    const scenePrefix = `${KEY_PREFIX}${scene}.`;
    for (let index = storage.length - 1; index >= 0; index -= 1) {
      const key = storage.key(index);
      if (key !== null && key.startsWith(scenePrefix) && key !== currentKey) storage.removeItem(key);
    }
    const raw = storage.getItem(currentKey);
    if (raw === null) return { items: [], bundles: [] };
    const parsed = savedCartSchema.safeParse(JSON.parse(raw));
    if (parsed.success) return sanitizeCart({ items: parsed.data.items, bundles: parsed.data.bundles }, scene);
    storage.removeItem(currentKey);
  } catch {
    try {
      storage.removeItem(currentKey);
    } catch {
      // Storage is unavailable; the cart simply lives in memory.
    }
  }
  return { items: [], bundles: [] };
}

/** Saves the cart, or removes the key when the cart is empty. Storage failures are ignored. */
export function saveCart(storage: Storage, scene: string, menuVersion: number, items: readonly CartItem[],
  bundles: readonly CartBundle[] = []): void {
  const key = cartStorageKey(scene, menuVersion);
  try {
    if (items.length === 0 && bundles.length === 0) storage.removeItem(key);
    else storage.setItem(key, JSON.stringify(sanitizeCart({ items: [...items], bundles: [...bundles] }, scene)));
  } catch {
    // Storage is full or unavailable; the cart simply lives in memory.
  }
}
