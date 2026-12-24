import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";
import type { components } from "@quickdish/api-client";

export type Category = components["schemas"]["Category"];
export type Product = components["schemas"]["Product"];
export type ModifierGroup = Product["modifierGroups"][number];
export type ModifierOption = ModifierGroup["options"][number];
export type StaffOrderChannel = components["schemas"]["StaffOrderChannel"];
export type CheckoutItemRequest = components["schemas"]["CheckoutItemRequest"];

/** The contract's own cap on one order. The dock stops adding at it rather than letting the API refuse the sale. */
export const MAX_LINES = 50;

/** What the channel switch calls each channel, and what it means for the bill. */
export const CHANNEL_LABELS: Readonly<Record<StaffOrderChannel, string>> = {
  DINE_IN_STAFF: "Dine-in",
  TAKEOUT: "Takeout",
};

export const CHANNEL_HINTS: Readonly<Record<StaffOrderChannel, string>> = {
  DINE_IN_STAFF: "Served at a table, so the restaurant's service charge applies.",
  TAKEOUT: "Carried out from the counter. No service charge.",
};

/** A chosen option as the dock remembers it: enough to price the line and to print it on the ticket. */
export interface ChosenModifier {
  id: string;
  group: string;
  name: string;
  priceDeltaCentavos: number;
}

/** One line of the order being keyed. Prices here are a preview; the server decides what the customer owes. */
export interface CartLine {
  key: string;
  productId: string;
  name: string;
  unitPriceCentavos: number;
  quantity: number;
  note: string;
  modifiers: readonly ChosenModifier[];
}

/** True when this channel is served at a table, so the screen asks which one. */
export function channelNeedsTable(channel: StaffOrderChannel): boolean {
  return channel === "DINE_IN_STAFF";
}

/**
 * What makes two keyed lines the same line: the product and the exact set of options. Two scoops of the same
 * flavour merge into a quantity of two; the same product with different options stays two lines, the way the
 * kitchen has to make them.
 */
export function lineKey(productId: string, modifierOptionIds: readonly string[]): string {
  return [productId, ...[...modifierOptionIds].sort()].join("|");
}

/** The preview price of one unit: the product's price plus every chosen option's delta. */
export function lineUnitPriceCentavos(product: Pick<Product, "priceCentavos">, modifiers: readonly ChosenModifier[]): number {
  return modifiers.reduce((total, modifier) => total + modifier.priceDeltaCentavos, product.priceCentavos);
}

/** What the dock shows as the running total. It knows nothing of promotions, discounts, VAT or service charge. */
export function cartPreviewCentavos(lines: readonly CartLine[]): number {
  return lines.reduce((total, line) => total + line.unitPriceCentavos * line.quantity, 0);
}

export function cartUnitCount(lines: readonly CartLine[]): number {
  return lines.reduce((total, line) => total + line.quantity, 0);
}

/**
 * How many of each product the cart holds, so a product's own tile can say it is already on the order. Two lines
 * of the same product with different options are the same product to a cashier looking at the menu, so they
 * count together.
 */
export function cartQuantityByProduct(lines: readonly CartLine[]): ReadonlyMap<string, number> {
  const counts = new Map<string, number>();
  for (const line of lines) counts.set(line.productId, (counts.get(line.productId) ?? 0) + line.quantity);
  return counts;
}

/**
 * Adds one keyed line, merging it into the matching line when there is one. A cart already at the 50-line cap
 * takes no new line, which is the contract's own limit rather than a screen's opinion.
 */
export function addCartLine(lines: readonly CartLine[], line: CartLine): CartLine[] {
  const existing = lines.findIndex((candidate) => candidate.key === line.key);
  if (existing >= 0) {
    return lines.map((candidate, index) => (index === existing ? { ...candidate, quantity: candidate.quantity + line.quantity } : candidate));
  }
  if (lines.length >= MAX_LINES) return [...lines];
  return [...lines, line];
}

/** Sets one line's quantity, dropping the line when it reaches zero. */
export function setCartLineQuantity(lines: readonly CartLine[], key: string, quantity: number): CartLine[] {
  if (quantity <= 0) return lines.filter((line) => line.key !== key);
  return lines.map((line) => (line.key === key ? { ...line, quantity } : line));
}

export function setCartLineNote(lines: readonly CartLine[], key: string, note: string): CartLine[] {
  return lines.map((line) => (line.key === key ? { ...line, note } : line));
}

/** The cart as the contract's checkout lines. An empty note is left out rather than sent as an empty string. */
export function toCheckoutItems(lines: readonly CartLine[]): CheckoutItemRequest[] {
  return lines.map((line) => ({
    productId: line.productId,
    quantity: line.quantity,
    ...(line.note.trim() ? { note: line.note.trim() } : {}),
    ...(line.modifiers.length > 0 ? { modifierOptionIds: line.modifiers.map((modifier) => modifier.id) } : {}),
  }));
}

/**
 * Where the cart in progress is kept so a reload, a mistap on Back or a shift to another tab does not lose what
 * the cashier has keyed. It is {@code sessionStorage}, not {@code localStorage}: a counter terminal is shared, and
 * a cart left behind for the next person to find tomorrow would be somebody else's sale.
 */
export const CART_STORAGE_KEY = "quickdish.pos.cart";

/**
 * What is kept between reloads: the lines and the two choices that frame them. The Senior Citizen or PWD claim is
 * deliberately not kept — it carries a person's name and ID reference, and no part of a customer's identification
 * is ever written to browser storage.
 */
export interface KeptCart {
  channel: StaffOrderChannel;
  tableId: string;
  promoCode: string;
  lines: readonly CartLine[];
}

/** The key one screen keeps its cart under: the counter's own, or one per tab in round mode. */
export function cartStorageKey(tabId: string | undefined): string {
  return tabId === undefined ? CART_STORAGE_KEY : `${CART_STORAGE_KEY}.${tabId}`;
}

function isCartLine(value: unknown): value is CartLine {
  if (typeof value !== "object" || value === null) return false;
  const line = value as Partial<CartLine>;
  return typeof line.key === "string" && typeof line.productId === "string" && typeof line.name === "string"
    && typeof line.unitPriceCentavos === "number" && typeof line.quantity === "number"
    && typeof line.note === "string" && Array.isArray(line.modifiers);
}

/**
 * The cart this terminal last kept, or undefined when there is none to restore. Anything that is not a cart this
 * version of the screen wrote reads as nothing at all: a half-understood cart would be worse than an empty one.
 */
export function readKeptCart(storage: Storage | undefined, key: string): KeptCart | undefined {
  if (!storage) return undefined;
  try {
    const raw = storage.getItem(key);
    if (!raw) return undefined;
    const value: unknown = JSON.parse(raw);
    if (typeof value !== "object" || value === null) return undefined;
    const kept = value as Partial<KeptCart>;
    if (!Array.isArray(kept.lines) || !kept.lines.every(isCartLine)) return undefined;
    if (kept.channel !== "DINE_IN_STAFF" && kept.channel !== "TAKEOUT") return undefined;
    return {
      channel: kept.channel,
      tableId: typeof kept.tableId === "string" ? kept.tableId : "",
      promoCode: typeof kept.promoCode === "string" ? kept.promoCode : "",
      lines: kept.lines,
    };
  } catch {
    return undefined;
  }
}

/** Keeps the cart, or clears the key when there is nothing left to keep. Storage failures are never fatal. */
export function writeKeptCart(storage: Storage | undefined, key: string, cart: KeptCart): void {
  if (!storage) return;
  try {
    if (cart.lines.length === 0) storage.removeItem(key);
    else storage.setItem(key, JSON.stringify(cart));
  } catch {
    // A full or blocked storage is not a reason to lose the sale on the screen.
  }
}

export function clearKeptCart(storage: Storage | undefined, key: string): void {
  if (!storage) return;
  try {
    storage.removeItem(key);
  } catch {
    // As above: the cart on the screen is the one that matters.
  }
}

/**
 * A recalled cart's lines as the dock holds them, priced again from the live menu. A line whose product is no
 * longer on the menu is left out rather than guessed at, which is the same answer the server would give when the
 * cart was placed.
 */
export function cartLinesFromItems(items: readonly CheckoutItemRequest[], products: readonly Product[]): CartLine[] {
  const byId = new Map(products.map((product) => [product.id, product]));
  const lines: CartLine[] = [];
  for (const item of items) {
    const product = byId.get(item.productId);
    if (!product) continue;
    const chosenIds = item.modifierOptionIds ?? [];
    const modifiers: ChosenModifier[] = [];
    for (const group of product.modifierGroups) {
      for (const option of group.options) {
        if (chosenIds.includes(option.id)) {
          modifiers.push({ id: option.id, group: group.name, name: option.name, priceDeltaCentavos: option.priceDeltaCentavos });
        }
      }
    }
    lines.push({
      key: lineKey(product.id, modifiers.map((modifier) => modifier.id)),
      productId: product.id,
      name: product.name,
      unitPriceCentavos: lineUnitPriceCentavos(product, modifiers),
      quantity: item.quantity,
      note: item.note ?? "",
      modifiers,
    });
  }
  return lines;
}

/** True when a product cannot be added with one tap, because a group of it must still be chosen from. */
export function needsModifierChoice(product: Pick<Product, "modifierGroups">): boolean {
  return product.modifierGroups.some((group) => group.required || group.minSelections > 0 || group.options.length > 0);
}

/**
 * What a modifier group still needs, or undefined when it is satisfied. These are the diner sheet's rules, read
 * from the group the API published: at least `minSelections` for a required group, never more than
 * `maxSelections`.
 */
export function modifierGroupError(group: ModifierGroup, selectedIds: readonly string[]): string | undefined {
  const chosen = group.options.filter((option) => selectedIds.includes(option.id)).length;
  const minimum = group.required ? Math.max(1, group.minSelections) : group.minSelections;
  if (chosen < minimum) return minimum === 1 ? "Choose one." : `Choose at least ${minimum}.`;
  if (chosen > group.maxSelections) return group.maxSelections === 1 ? "Choose only one." : `Choose at most ${group.maxSelections}.`;
  return undefined;
}

/** True when every group of this product is satisfied, so the line may be added. */
export function modifierSelectionComplete(product: Pick<Product, "modifierGroups">, selectedIds: readonly string[]): boolean {
  return product.modifierGroups.every((group) => modifierGroupError(group, selectedIds) === undefined);
}

/**
 * Toggling one option under its group's rules. A single-choice group replaces its selection rather than refusing
 * the tap, which is what a cashier correcting themselves expects; a group already at its maximum refuses the
 * extra one.
 */
export function toggleModifierOption(group: ModifierGroup, selectedIds: readonly string[], optionId: string): string[] {
  const groupOptionIds = group.options.map((option) => option.id);
  const others = selectedIds.filter((id) => !groupOptionIds.includes(id));
  const inGroup = selectedIds.filter((id) => groupOptionIds.includes(id));
  if (inGroup.includes(optionId)) return [...others, ...inGroup.filter((id) => id !== optionId)];
  if (group.maxSelections === 1) return [...others, optionId];
  if (inGroup.length >= group.maxSelections) return [...others, ...inGroup];
  return [...others, ...inGroup, optionId];
}

/** The products of the selected category, in the order the restaurant laid the menu out. */
export function productsInCategory(products: readonly Product[], categoryId: string | undefined): Product[] {
  const scoped = categoryId ? products.filter((product) => product.categoryId === categoryId) : [...products];
  return scoped.sort((left, right) => left.position - right.position || left.name.localeCompare(right.name));
}

/** What staff read when a round they keyed on a tab is refused. Backend wording is never shown. */
export function tabRoundRefusal(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "tab-settling":
      return "This table has asked for the bill. Pay the shares or cancel the split before adding more food.";
    case "tab-closed":
      return "This tab is closed. Start a new tab for the table.";
    case "ordering-paused":
      return "Ordering is paused. A manager has to resume it before this round can be sent.";
    case "product-sold-out":
      return "Something in this round is sold out. Take it off and try again.";
    case "not-found":
      return "This tab was not found. Go back to Tabs and open it again.";
    case "request-key-reused":
      return "This round was already sent with different items. Start it again.";
    case "staff-unavailable":
      return "The counter isn't available right now. Try again in a moment.";
    case "forbidden":
      return "Your account can't add rounds.";
    default:
      return "We couldn't send this round. Nothing was ordered. Try again.";
  }
}

/** What staff read when holding, recalling or discarding a cart is refused. Backend wording is never shown. */
export function heldCartRefusal(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "held-cart-recalled":
      return "Another terminal already picked this cart up.";
    case "held-cart-limit-reached":
      return "There are already twenty carts on hold. Place or discard one before holding another.";
    case "not-found":
      return "That cart is no longer here. Refresh the list.";
    case "request-key-reused":
      return "That was already done. Refresh the list.";
    case "forbidden":
      return "Your account can't hold carts.";
    default:
      return "We couldn't do that to the cart. Nothing was changed. Try again.";
  }
}

/** What staff read when correcting an unpaid counter sale is refused. Backend wording is never shown. */
export function orderCorrectionRefusal(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "order-not-correctable":
      return "This sale can no longer be corrected. It has been paid or sent to the kitchen, so refund it instead.";
    case "order-changed":
      return "This order changed while you were keying. Open it again before correcting it.";
    case "product-sold-out":
      return "Something on the corrected order is sold out. Take it off and try again. The original sale is untouched.";
    case "not-found":
      return "That order was not found. Nothing was changed.";
    case "request-key-reused":
      return "This correction was already made with different items. Start it again.";
    case "forbidden":
      return "Your account can't correct a sale.";
    default:
      return "We couldn't correct this sale. Nothing was changed. Try again.";
  }
}

/** What staff read when a counter order is refused. Backend wording is never shown. */
export function orderEntryRefusal(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "staff-order-not-available":
      return "This restaurant runs table tabs, so a dine-in order goes on the table's tab. Open the table's tab from Tabs and add a round to it, or sell this as takeout.";
    case "ordering-paused":
      return "Ordering is paused. A manager has to resume it before this can be taken.";
    case "product-sold-out":
      return "Something on this order is sold out. Take it off and try again.";
    // The API answers a plain 404 for a table that is unknown, inactive, another restaurant's or the counter
    // itself, so nothing is disclosed about which applied. On this screen a 404 can only be the table.
    case "not-found":
      return "That table isn't available. Pick another one.";
    case "request-key-reused":
      return "This order was already created with different items. Start it again.";
    case "staff-unavailable":
      return "The counter isn't available right now. Try again in a moment.";
    case "forbidden":
      return "Your account can't create orders.";
    default:
      return "We couldn't create this order. Nothing was charged. Try again.";
  }
}
