export const MIN_QUANTITY = 1;
export const MAX_QUANTITY = 99;
export const MAX_NOTE_LENGTH = 500;

/** One chosen modifier option, copied from the menu when the line was added. */
export interface SelectedModifier {
  groupId: string;
  optionId: string;
  name: string;
  priceDeltaCentavos: number;
}

/** One cart line. `unitPriceCentavos` already includes the price of every selected modifier. */
export interface CartItem {
  productId: string;
  productName: string;
  /** Display-only, scene-scoped photo path. It is never sent in quote or checkout requests. */
  imageUrl?: string | null;
  unitPriceCentavos: number;
  quantity: number;
  note: string;
  selectedModifiers: SelectedModifier[];
}

/** What the diner chose inside one group of a bundle, named by the group's own position. */
export interface CartBundleGroup {
  groupPosition: number;
  items: readonly CartItem[];
}

/**
 * One bundle the diner filled. `priceCentavos` is the published bundle price, which covers the base prices of
 * the chosen items; a modifier chosen inside the bundle is charged on top of it. The server prices the bundle
 * again at checkout from the revision named here.
 */
export interface CartBundle {
  /** A local id, so two of the same bundle in one cart stay apart. */
  instanceId: string;
  promotionId: string;
  revision: number;
  name: string;
  priceCentavos: number;
  groups: readonly CartBundleGroup[];
}

export interface CartState {
  readonly items: readonly CartItem[];
  readonly bundles: readonly CartBundle[];
}

export type CartAction =
  | { type: "add"; item: CartItem }
  | { type: "setQuantity"; key: string; quantity: number }
  | { type: "remove"; key: string }
  | { type: "replace"; items: readonly CartItem[] }
  | { type: "addBundle"; bundle: CartBundle }
  | { type: "removeBundle"; instanceId: string }
  | { type: "clear" };

export interface CartTotals {
  itemCount: number;
  totalCentavos: number;
}

/**
 * Identifies a cart line. The same product with the same modifier options (in any order) and the same
 * note is one line; any difference makes a separate line.
 */
export function lineKey(item: Pick<CartItem, "productId" | "note" | "selectedModifiers">): string {
  const optionIds = item.selectedModifiers.map((modifier) => `${modifier.groupId}:${modifier.optionId}`).sort();
  return JSON.stringify([item.productId, optionIds, item.note.trim()]);
}

export function cartReducer(state: CartState, action: CartAction): CartState {
  switch (action.type) {
    case "add": {
      const item = normalize(action.item);
      if (!item) return state;
      const key = lineKey(item);
      const existing = state.items.find((line) => lineKey(line) === key);
      if (!existing) return { ...state, items: [...state.items, item] };
      return {
        ...state,
        items: state.items.map((line) => (line === existing ? { ...line, quantity: clampQuantity(line.quantity + item.quantity) } : line)),
      };
    }
    case "setQuantity": {
      if (!Number.isInteger(action.quantity)) return state;
      const quantity = clampQuantity(action.quantity);
      if (!state.items.some((line) => lineKey(line) === action.key)) return state;
      return { ...state, items: state.items.map((line) => (lineKey(line) === action.key ? { ...line, quantity } : line)) };
    }
    case "remove":
      return { ...state, items: state.items.filter((line) => lineKey(line) !== action.key) };
    case "replace":
      return { ...state, items: action.items };
    case "addBundle": {
      const bundle = normalizeBundle(action.bundle);
      if (!bundle) return state;
      return { ...state, bundles: [...state.bundles, bundle] };
    }
    case "removeBundle":
      return { ...state, bundles: state.bundles.filter((bundle) => bundle.instanceId !== action.instanceId) };
    case "clear":
      return state.items.length === 0 && state.bundles.length === 0 ? state : { items: [], bundles: [] };
  }
}

/**
 * Total units and total price in whole centavos. A bundle counts its own published price plus the modifiers
 * chosen inside it, because the bundle price covers the base prices of its items only. Every amount is
 * confirmed by the server before the diner pays.
 */
export function cartTotals(items: readonly CartItem[], bundles: readonly CartBundle[] = []): CartTotals {
  let itemCount = 0;
  let totalCentavos = 0;
  for (const line of items) {
    itemCount += line.quantity;
    totalCentavos += line.quantity * line.unitPriceCentavos;
  }
  for (const bundle of bundles) {
    for (const item of bundleItems(bundle)) itemCount += item.quantity;
    totalCentavos += bundleTotal(bundle);
  }
  return { itemCount, totalCentavos };
}

/** Every item of one bundle, in the order its groups arrange them. */
export function bundleItems(bundle: CartBundle): CartItem[] {
  return bundle.groups.flatMap((group) => [...group.items]);
}

/** What one bundle adds to the order: its published price plus the modifiers chosen inside it. */
export function bundleTotal(bundle: CartBundle): number {
  return bundleItems(bundle).reduce(
    (total, item) => total + item.quantity * item.selectedModifiers.reduce((sum, modifier) => sum + modifier.priceDeltaCentavos, 0),
    bundle.priceCentavos,
  );
}

function clampQuantity(quantity: number): number {
  return Math.min(MAX_QUANTITY, Math.max(MIN_QUANTITY, quantity));
}

function normalize(item: CartItem): CartItem | undefined {
  if (!Number.isInteger(item.quantity) || item.quantity < MIN_QUANTITY) return undefined;
  if (!Number.isSafeInteger(item.unitPriceCentavos) || item.unitPriceCentavos < 0) return undefined;
  return {
    ...item,
    quantity: clampQuantity(item.quantity),
    note: item.note.trim().slice(0, MAX_NOTE_LENGTH),
  };
}

/** A bundle is kept only when every group it carries holds at least one well-formed item. */
function normalizeBundle(bundle: CartBundle): CartBundle | undefined {
  if (bundle.instanceId === "" || bundle.groups.length === 0) return undefined;
  if (!Number.isInteger(bundle.revision) || bundle.revision < 1) return undefined;
  if (!Number.isSafeInteger(bundle.priceCentavos) || bundle.priceCentavos < 0) return undefined;
  const groups: CartBundleGroup[] = [];
  for (const group of bundle.groups) {
    const items = group.items.map(normalize).filter((item): item is CartItem => item !== undefined);
    if (items.length !== group.items.length || items.length === 0) return undefined;
    groups.push({ groupPosition: group.groupPosition, items });
  }
  return { ...bundle, groups };
}
