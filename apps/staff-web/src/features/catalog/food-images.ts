/**
 * The food illustrations shipped with the QuickDish asset pack, matched to the dishes they draw.
 * A product with its own uploaded photo always wins; this is the fallback so a menu looks complete
 * before staff upload anything, and it keeps the menu, category and customer screens drawing the
 * same dish the same way.
 */
const FOOD_IMAGES = [
  { terms: ["chicken adobo"], file: "chicken-adobo.webp" },
  { terms: ["pancit canton"], file: "pancit-canton.webp" },
  { terms: ["lumpiang shanghai"], file: "lumpiang-shanghai.webp" },
  { terms: ["calamansi"], file: "calamansi-juice.webp" },
  { terms: ["beef tapa", "tapsilog"], file: "beef-tapa.webp" },
  { terms: ["garlic rice"], file: "garlic-rice.webp" },
  { terms: ["iced tea"], file: "iced-tea.webp" },
  { terms: ["pork sisig", "sisig na baboy"], file: "pork-sisig.webp" },
] as const;

/** The illustration that matches this dish name, or nothing when none does. */
export function foodImageFor(name: string): string | undefined {
  const normalized = name.trim().toLocaleLowerCase();
  const match = FOOD_IMAGES.find(({ terms }) => terms.some((term) => normalized.includes(term)));
  return match ? `/assets/quickdish/menu/${match.file}` : undefined;
}
