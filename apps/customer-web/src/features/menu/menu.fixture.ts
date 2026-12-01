import type { PublicMenu } from "./menu-model";

export const SCENE = "Ab1_-".repeat(6) + "Ab";

const id = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;

export const SISIG_ID = id(1);
export const RICE_ID = id(2);
export const INASAL_ID = id(3);
export const TEA_ID = id(4);
export const SOUP_ID = id(5);

/** A small menu covering a required single choice, an optional multi choice, a plain dish and an unorderable dish. */
export const menu: PublicMenu = {
  restaurant: { name: "Mang Tomas Grill", slug: "mang-tomas-grill" },
  table: { label: "Table 12" },
  chair: { label: "Chair 03" },
  menuVersion: 7,
  promotions: [],
  categories: [
    {
      id: id(100),
      name: "Best sellers",
      products: [
        {
          id: SISIG_ID,
          name: "Pork sisig",
          description: "Sizzling chopped pork, onions, chili, and egg.",
          priceCentavos: 16500,
          currency: "PHP",
          imageUrl: `/api/public/v1/tables/${SCENE}/product-images/${id(900)}`,
          mostOrderedRank: null,
          chefRecommended: false,
          promotionBadges: [],
          modifierGroups: [
            {
              id: id(200),
              name: "Size",
              minSelections: 1,
              maxSelections: 1,
              required: true,
              options: [
                { id: id(201), name: "Regular", priceDeltaCentavos: 0 },
                { id: id(202), name: "Large", priceDeltaCentavos: 3000 },
              ],
            },
          ],
        },
        {
          id: RICE_ID,
          name: "Garlic fried rice",
          description: "Fragrant rice with toasted garlic.",
          priceCentavos: 5500,
          currency: "PHP",
          imageUrl: null,
          mostOrderedRank: null,
          chefRecommended: false,
          promotionBadges: [],
          modifierGroups: [],
        },
        {
          id: INASAL_ID,
          name: "Chicken inasal",
          description: null,
          priceCentavos: 15000,
          currency: "PHP",
          imageUrl: null,
          mostOrderedRank: null,
          chefRecommended: false,
          promotionBadges: [],
          modifierGroups: [
            {
              id: id(210),
              name: "Add-ons",
              minSelections: 0,
              maxSelections: 2,
              required: false,
              options: [
                { id: id(211), name: "Extra rice", priceDeltaCentavos: 2500 },
                { id: id(212), name: "Atchara", priceDeltaCentavos: 1000 },
                { id: id(213), name: "Egg", priceDeltaCentavos: 1500 },
              ],
            },
          ],
        },
      ],
    },
    {
      id: id(101),
      name: "Drinks",
      products: [
        { id: TEA_ID, name: "Iced tea", description: "House blend.", priceCentavos: 6000, currency: "PHP", imageUrl: null, mostOrderedRank: null, chefRecommended: false, promotionBadges: [], modifierGroups: [] },
        {
          id: SOUP_ID,
          name: "Mystery soup",
          description: "Needs two sides but only one is in stock.",
          priceCentavos: 9000,
          currency: "PHP",
          imageUrl: null,
          mostOrderedRank: null,
          chefRecommended: false,
          promotionBadges: [],
          modifierGroups: [
            {
              id: id(220),
              name: "Sides",
              minSelections: 2,
              maxSelections: 2,
              required: true,
              options: [{ id: id(221), name: "Bread", priceDeltaCentavos: 0 }],
            },
          ],
        },
      ],
    },
  ],
};
