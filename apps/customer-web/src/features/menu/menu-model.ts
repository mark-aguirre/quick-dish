import type { components } from "@quickdish/api-client";
import type { PublicMenu } from "../../lib/customer-api";
import { DEFAULT_ORDERING_PAUSED_MESSAGE, safePauseMessage } from "../../lib/ordering-paused";
import { safeProductImageUrl } from "../../lib/product-image";
import { MAX_NOTE_LENGTH } from "../cart/cart-reducer";
import type { CartItem, SelectedModifier } from "../cart/cart-reducer";

export type { PublicMenu };
export type PublicHours = components["schemas"]["PublicHours"];
export type PublicCategory = components["schemas"]["PublicCategory"];
export type PublicProduct = components["schemas"]["PublicProduct"];
export type PublicModifierGroup = components["schemas"]["PublicModifierGroup"];
export type PublicPromotion = components["schemas"]["PublicPromotion"];
export type PublicPrivacyNotice = components["schemas"]["PublicPrivacyNotice"];

/** Chosen option ids, keyed by modifier group id. */
export type Selection = Readonly<Record<string, readonly string[]>>;

export interface GroupLimits {
  min: number;
  /** Never above the number of options that can actually be picked. */
  max: number;
}

/** The smallest and largest number of options a diner may pick, given the options really offered. */
export function groupLimits(group: PublicModifierGroup): GroupLimits {
  const min = Math.max(0, group.minSelections);
  const max = Math.max(0, Math.min(group.maxSelections, group.options.length));
  return { min, max };
}

/** A required group that offers fewer options than it needs makes the whole product impossible to order. */
export function isOrderable(product: PublicProduct): boolean {
  return product.modifierGroups.every((group) => {
    const { min, max } = groupLimits(group);
    return min <= max;
  });
}

/** Names of the groups whose selection does not yet satisfy their minimum or maximum. */
export function unmetGroups(product: PublicProduct, selection: Selection): string[] {
  return product.modifierGroups
    .filter((group) => {
      const { min, max } = groupLimits(group);
      const count = selection[group.id]?.length ?? 0;
      return count < min || count > max;
    })
    .map((group) => group.name);
}

/** Toggles one option. At the maximum, a single-choice group swaps its pick and a multi-choice group refuses. */
export function toggleOption(group: PublicModifierGroup, selection: Selection, optionId: string): Selection {
  const current = selection[group.id] ?? [];
  const { max } = groupLimits(group);
  if (!group.options.some((option) => option.id === optionId)) return selection;
  if (current.includes(optionId)) return { ...selection, [group.id]: current.filter((id) => id !== optionId) };
  if (max === 1) return { ...selection, [group.id]: [optionId] };
  if (current.length >= max) return selection;
  return { ...selection, [group.id]: [...current, optionId] };
}

export function selectedModifiers(product: PublicProduct, selection: Selection): SelectedModifier[] {
  return product.modifierGroups.flatMap((group) =>
    group.options
      .filter((option) => selection[group.id]?.includes(option.id))
      .map((option) => ({ groupId: group.id, optionId: option.id, name: option.name, priceDeltaCentavos: option.priceDeltaCentavos })),
  );
}

export function unitPrice(product: PublicProduct, modifiers: readonly SelectedModifier[]): number {
  return modifiers.reduce((sum, modifier) => sum + modifier.priceDeltaCentavos, product.priceCentavos);
}

/** A cart line for the product with the given choices. */
export function buildCartItem(product: PublicProduct, selection: Selection, quantity: number, note: string, scene: string): CartItem {
  const modifiers = selectedModifiers(product, selection);
  return {
    productId: product.id,
    productName: product.name,
    imageUrl: safeProductImageUrl(product.imageUrl, scene),
    unitPriceCentavos: unitPrice(product, modifiers),
    quantity,
    note: note.trim().slice(0, MAX_NOTE_LENGTH),
    selectedModifiers: modifiers,
  };
}

/** A short cue for the dish row: what the diner must choose, or how many add-ons exist. */
export function modifierCue(product: PublicProduct): string | null {
  const required = product.modifierGroups.filter((group) => groupLimits(group).min > 0);
  if (required.length === 1 && required[0]) return `Choose ${required[0].name.toLocaleLowerCase("en")}`;
  if (required.length > 1) return `${required.length} choices needed`;
  const addOns = product.modifierGroups.reduce((sum, group) => sum + group.options.length, 0);
  if (addOns === 0) return null;
  return `${addOns} ${addOns === 1 ? "add-on" : "add-ons"}`;
}

/** Products of every category whose name or description contains the text, ignoring case. */
export function searchProducts(menu: PublicMenu, query: string): PublicProduct[] {
  const needle = query.trim().toLocaleLowerCase("en");
  if (needle === "") return [];
  return menu.categories.flatMap((category) =>
    category.products.filter((product) => `${product.name} ${product.description ?? ""}`.toLocaleLowerCase("en").includes(needle)),
  );
}

export interface MenuHighlights {
  mostOrdered: PublicProduct[];
  chefRecommended: PublicProduct[];
}

/** Merchant-scoped highlights from the already authorized public menu, without exposing sales totals. */
export function menuHighlights(menu: PublicMenu): MenuHighlights {
  const products = menu.categories.flatMap((category) => category.products);
  const unique = (items: PublicProduct[]) => {
    const seen = new Set<string>();
    return items.filter((product) => !seen.has(product.id) && seen.add(product.id));
  };
  const mostOrdered = unique(products.filter((product) => product.mostOrderedRank !== null))
    .sort((left, right) => (left.mostOrderedRank ?? Number.MAX_SAFE_INTEGER) - (right.mostOrderedRank ?? Number.MAX_SAFE_INTEGER));
  const chefRecommended = unique(products.filter((product) => product.chefRecommended));
  return { mostOrdered, chefRecommended };
}

/**
 * The restaurant's published deals for this table, the ones running now before the ones announced for later
 * today. Which deals exist at all is the server's decision; this only orders what it published.
 */
export function menuDeals(menu: PublicMenu): PublicPromotion[] {
  return [...menu.promotions].sort((left, right) => Number(right.activeNow) - Number(left.activeNow));
}

/** Whether the restaurant takes new orders right now, and the text to show the diner when it does not. */
export interface OrderingNotice {
  acceptingOrders: boolean;
  /** The restaurant's own message, or the default sentence. Rendered as text, never as markup. */
  message: string;
}

export function orderingNotice(menu: PublicMenu): OrderingNotice {
  return {
    acceptingOrders: menu.ordering.acceptingOrders,
    message: safePauseMessage(menu.ordering.message) ?? DEFAULT_ORDERING_PAUSED_MESSAGE,
  };
}

/** The restaurant's logo on this scene's own image route, or null when it set none. */
export function safeLogoUrl(menu: PublicMenu, scene: string): string | null {
  return safeProductImageUrl(menu.restaurant.logoUrl, scene);
}

/**
 * Today's published hours as one short line, or null when the restaurant publishes none. Whether it is open
 * is the server's answer; a closing time is only named when today has a single window, because with two the
 * line could not say which one without guessing at the diner's clock.
 */
export function todayHoursLabel(hours: PublicHours): string | null {
  const [only] = hours.today;
  if (!only) return null;
  if (!hours.openNow) return "Closed now";
  return hours.today.length === 1 ? `Open until ${formatClockLabel(only.closesAt)}` : "Open now";
}

/** A contract clock time ("21:00", "24:00") as a diner reads it. */
export function formatClockLabel(value: string): string {
  const match = /^([0-2][0-9]):([0-5][0-9])$/.exec(value);
  if (!match) return value;
  const hour = Number(match[1]);
  if (hour === 24 || hour === 0) return "midnight";
  const display = hour % 12 === 0 ? 12 : hour % 12;
  return `${display}:${match[2]} ${hour < 12 ? "AM" : "PM"}`;
}

/** Accepts only the contract's own image path for this scene, so nothing else can be loaded as a dish photo. */
export { safeProductImageUrl as safeImageUrl };
