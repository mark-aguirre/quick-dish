import type { components } from "@quickdish/api-client";
import type { PublicMenu } from "../../lib/customer-api";
import { MAX_NOTE_LENGTH } from "../cart/cart-reducer";
import type { CartItem, SelectedModifier } from "../cart/cart-reducer";

export type { PublicMenu };
export type PublicCategory = components["schemas"]["PublicCategory"];
export type PublicProduct = components["schemas"]["PublicProduct"];
export type PublicModifierGroup = components["schemas"]["PublicModifierGroup"];
export type PublicPromotion = components["schemas"]["PublicPromotion"];

/** Chosen option ids, keyed by modifier group id. */
export type Selection = Readonly<Record<string, readonly string[]>>;

export interface GroupLimits {
  min: number;
  /** Never above the number of options that can actually be picked. */
  max: number;
}

const IMAGE_URL = /^\/api\/public\/v1\/tables\/([A-Za-z0-9_-]{32})\/product-images\/[0-9a-f-]{36}$/;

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
export function buildCartItem(product: PublicProduct, selection: Selection, quantity: number, note: string): CartItem {
  const modifiers = selectedModifiers(product, selection);
  return {
    productId: product.id,
    productName: product.name,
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

/** Accepts only the contract's own image path for this scene, so nothing else can be loaded as a dish photo. */
export function safeImageUrl(url: string | null | undefined, scene: string): string | null {
  if (!url) return null;
  const match = IMAGE_URL.exec(url);
  return match && match[1] === scene ? url : null;
}
