import type { components } from "@quickdish/api-client";
import { staffProductImageUrl } from "./product-image-url";

type Category = components["schemas"]["Category"];
type Product = components["schemas"]["Product"];

/** The pastel backdrop behind a category's food illustration. */
export type CategoryPalette = "peach" | "lime" | "lavender" | "yellow" | "green";

/** Limits the API enforces (CatalogRules); the form states them before a request is spent on them. */
export const CATEGORY_NAME_MAX = 80;
export const CATEGORY_POSITION_MIN = 0;
export const CATEGORY_POSITION_MAX = 10_000;

/** How many products a card previews before it summarises the rest. */
export const PREVIEW_LIMIT = 4;

export interface CategoryProductView {
  id: string;
  name: string;
  /** The uploaded product photo; `undefined` when the product has no photo. */
  imageUrl?: string;
  available: boolean;
}

export interface CategoryView {
  id: string;
  name: string;
  position: number;
  available: boolean;
  /** The station this category's dishes are made at; null prints on the default kitchen ticket. */
  stationId: string | null;
  stationName: string | null;
  /** Reading copy under the category name. The API stores no description, so it is derived from the name. */
  caption: string;
  palette: CategoryPalette;
  products: CategoryProductView[];
}

export interface CategorySummary {
  categories: number;
  products: number;
  /** Products whose category is missing. The API requires a category, so this is a safety net. */
  uncategorized: number;
}

/**
 * The look and the reading copy of a category, by what it holds. Captions are presentation only:
 * the catalog API stores a name, a position and a visibility flag, and nothing else.
 */
const CATEGORY_LOOKS = [
  { terms: ["main", "ulam", "entree", "entrée"], palette: "peach", caption: "Hearty favorites for every appetite." },
  { terms: ["side", "extra", "rice"], palette: "lime", caption: "Little extras that complete a meal." },
  { terms: ["drink", "beverage", "juice", "coffee", "shake"], palette: "lavender", caption: "Fresh sips and cool refreshers." },
  { terms: ["dessert", "sweet", "cake", "halo"], palette: "yellow", caption: "Sweet endings worth sharing." },
  { terms: ["breakfast", "silog", "merienda", "snack", "soup"], palette: "green", caption: "Early plates and in-between bites." },
] as const satisfies readonly { terms: readonly string[]; palette: CategoryPalette; caption: string }[];

const FALLBACK_PALETTES: readonly CategoryPalette[] = ["peach", "lime", "lavender", "yellow", "green"];
const FALLBACK_CAPTION = "A part of your menu guests can browse.";

function lookFor(name: string, index: number) {
  const normalized = name.trim().toLocaleLowerCase();
  const match = CATEGORY_LOOKS.find(({ terms }) => terms.some((term) => normalized.includes(term)));
  return match ?? { palette: FALLBACK_PALETTES[index % FALLBACK_PALETTES.length], caption: FALLBACK_CAPTION };
}

/** Guests browse by position, lowest first, so staff read the same order everywhere in the console. */
function byMenuOrder(left: { position: number; name: string }, right: { position: number; name: string }) {
  return left.position - right.position || left.name.localeCompare(right.name);
}

/** One card's worth of data per category, in the order guests see them. */
export function toCategoryViews(categories: readonly Category[], products: readonly Product[]): CategoryView[] {
  const grouped = new Map<string, CategoryProductView[]>();
  for (const product of [...products].sort(byMenuOrder)) {
    const list = grouped.get(product.categoryId) ?? [];
    list.push({
      id: product.id,
      name: product.name,
      imageUrl: staffProductImageUrl(product.imageId),
      available: product.available,
    });
    grouped.set(product.categoryId, list);
  }
  return [...categories].sort(byMenuOrder).map((category, index) => {
    const look = lookFor(category.name, index);
    return {
      id: category.id,
      name: category.name,
      position: category.position,
      available: category.available,
      stationId: category.stationId,
      stationName: category.stationName,
      caption: look.caption,
      palette: look.palette,
      products: grouped.get(category.id) ?? [],
    };
  });
}

export function summarizeCategories(categories: readonly Category[], products: readonly Product[]): CategorySummary {
  const known = new Set(categories.map(({ id }) => id));
  return {
    categories: categories.length,
    products: products.length,
    uncategorized: products.filter((product) => !known.has(product.categoryId)).length,
  };
}

/** Staff search for whatever they remember: the category, its copy, or a dish inside it. */
export function filterCategories(views: readonly CategoryView[], query: string): CategoryView[] {
  const needle = query.trim().toLocaleLowerCase();
  if (!needle) return [...views];
  return views.filter((view) =>
    [view.name, view.caption, ...view.products.map((product) => product.name)]
      .some((text) => text.toLocaleLowerCase().includes(needle)));
}

/** Moves one entry and keeps the rest in order. Out-of-range targets leave the list untouched. */
export function moveInOrder<T>(items: readonly T[], from: number, to: number): T[] {
  if (from === to || from < 0 || to < 0 || from >= items.length || to >= items.length) return [...items];
  const next = [...items];
  const [moved] = next.splice(from, 1);
  next.splice(to, 0, moved);
  return next;
}

export interface CategoryOrderChange {
  id: string;
  name: string;
  /**
   * The whole category, because updateCategory replaces the document: a field a body does not name is written
   * as its default, so omitting stationId would unassign the category's station.
   */
  body: { name: string; position: number; available: boolean; stationId: string | null };
}

/**
 * A category reorder that failed after at least one category's new position was already written, so the
 * menu now holds a mix of the old and new order. Lets the dialog tell the truth instead of claiming the
 * menu is untouched. `cause` is the error that stopped the loop.
 */
export class ReorderPartialError extends Error {
  readonly cause: unknown;

  constructor(cause: unknown) {
    super("Category reorder was only partly applied.");
    this.name = "ReorderPartialError";
    this.cause = cause;
  }
}

/**
 * The requests that make the drafted order real: position 1, 2, 3… top to bottom, and only for the
 * categories whose position actually moved.
 */
export function orderChanges(ordered: readonly CategoryView[]): CategoryOrderChange[] {
  return ordered
    .map((view, index) => ({ view, position: index + 1 }))
    .filter(({ view, position }) => view.position !== position)
    .map(({ view, position }) => ({
      id: view.id,
      name: view.name,
      body: { name: view.name, position, available: view.available, stationId: view.stationId },
    }));
}

/** The position a new category gets: after everything guests already see. */
export function nextPosition(categories: readonly Category[]): number {
  return categories.reduce((highest, item) => Math.max(highest, item.position), 0) + 1;
}

export function categoryCountLabel(count: number): string {
  return `${count} ${count === 1 ? "category" : "categories"}`;
}

export function productCountLabel(count: number): string {
  return `${count} ${count === 1 ? "product" : "products"}`;
}

/** What a reordering announcement says, so a screen reader follows a move it cannot see. */
export function moveAnnouncement(name: string, position: number, total: number): string {
  return `${name} moved to position ${position} of ${total}.`;
}

/** The API's name rule, checked here so staff see it before a request is spent on it. */
export function validateCategoryName(raw: string): string | undefined {
  const name = raw.trim();
  if (!name) return "Enter a category name, for example Mains.";
  if (name.length > CATEGORY_NAME_MAX) return `Use at most ${CATEGORY_NAME_MAX} characters.`;
  return undefined;
}

export function validatePosition(raw: string): string | undefined {
  const position = Number(raw);
  if (!/^\d+$/.test(raw.trim()) || !Number.isInteger(position)) return "Use a whole number, for example 1.";
  if (position < CATEGORY_POSITION_MIN || position > CATEGORY_POSITION_MAX) {
    return `Use a number between ${CATEGORY_POSITION_MIN} and ${CATEGORY_POSITION_MAX}.`;
  }
  return undefined;
}

/**
 * Two categories may share a name — the API allows it — but it is rarely what staff meant, so this
 * is a note beside the field and never a block on saving.
 */
export function duplicateNameNote(raw: string, categories: readonly Category[], editingId?: string): string | undefined {
  const name = raw.trim().toLocaleLowerCase();
  if (!name) return undefined;
  const clash = categories.some((item) => item.id !== editingId && item.name.trim().toLocaleLowerCase() === name);
  return clash ? `Another category is already called ${raw.trim()}. Guests will see both.` : undefined;
}
