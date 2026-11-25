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
  unitPriceCentavos: number;
  quantity: number;
  note: string;
  selectedModifiers: SelectedModifier[];
}

export interface CartState {
  readonly items: readonly CartItem[];
}

export type CartAction =
  | { type: "add"; item: CartItem }
  | { type: "setQuantity"; key: string; quantity: number }
  | { type: "remove"; key: string }
  | { type: "replace"; items: readonly CartItem[] }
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
      if (!existing) return { items: [...state.items, item] };
      return {
        items: state.items.map((line) => (line === existing ? { ...line, quantity: clampQuantity(line.quantity + item.quantity) } : line)),
      };
    }
    case "setQuantity": {
      if (!Number.isInteger(action.quantity)) return state;
      const quantity = clampQuantity(action.quantity);
      if (!state.items.some((line) => lineKey(line) === action.key)) return state;
      return { items: state.items.map((line) => (lineKey(line) === action.key ? { ...line, quantity } : line)) };
    }
    case "remove":
      return { items: state.items.filter((line) => lineKey(line) !== action.key) };
    case "replace":
      return { items: action.items };
    case "clear":
      return state.items.length === 0 ? state : { items: [] };
  }
}

/** Total units and total price in whole centavos. */
export function cartTotals(items: readonly CartItem[]): CartTotals {
  let itemCount = 0;
  let totalCentavos = 0;
  for (const line of items) {
    itemCount += line.quantity;
    totalCentavos += line.quantity * line.unitPriceCentavos;
  }
  return { itemCount, totalCentavos };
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
