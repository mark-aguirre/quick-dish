import type { PublicMenu, PublicPrivacyNotice, PublicPromotion } from "./menu-model";

export const SCENE = "Ab1_-".repeat(6) + "Ab";

const id = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;

export const SISIG_ID = id(1);
export const RICE_ID = id(2);
export const INASAL_ID = id(3);
export const TEA_ID = id(4);
export const SOUP_ID = id(5);

/** A small menu covering a required single choice, an optional multi choice, a plain dish and an unorderable dish. */
/** One published automatic deal, in the shape the public menu carries it. */
export const deal: PublicPromotion = {
  name: "Merienda treat",
  type: "PERCENTAGE",
  offer: "20% off",
  appliesTo: "SELECTED_ITEMS",
  minimumSpendCentavos: 50000,
  maximumDiscountCentavos: 10000,
  activeNow: true,
  endsAt: "2026-12-31T16:00:00Z",
  windowsToday: [{ startsAt: "14:00:00", endsAt: "17:00:00" }],
  bundle: null,
};

/** The notice as the menu payload carries it: published, with a DPO block and this restaurant's own period. */
export const privacyNotice: PublicPrivacyNotice = {
  noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0",
  publishedAt: "2026-12-01T02:00:00Z",
  controllerName: "Mang Tomas Grill",
  retentionYears: 5,
  dpo: { name: "Ana Reyes", email: "dpo@mangtomas.example", phone: "+63 2 8123 4567" },
  sections: [
    { heading: "What we collect", paragraphs: ["Your full name and the number on your Senior Citizen or PWD card, and only when you claim that discount."] },
    { heading: "How long we keep it", paragraphs: ["Five years from the end of the year you ordered in, because the BIR can ask us to show the discount was granted lawfully."] },
  ],
};

export const menu: PublicMenu = {
  restaurant: { name: "Mang Tomas Grill", slug: "mang-tomas-grill", logoUrl: null },
  privacy: privacyNotice,
  orderingMode: "PAY_PER_ORDER",
  tax: { vatRegistered: true },
  table: { label: "Table 12" },
  chair: { label: "Chair 03" },
  ordering: { acceptingOrders: true, message: null },
  hours: { timeZone: "Asia/Manila", openNow: true, today: [{ opensAt: "11:00", closesAt: "22:00" }] },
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

/** The same menu as a restaurant running one deal that covers the sisig. */
export const dealMenu: PublicMenu = {
  ...menu,
  promotions: [deal],
  categories: menu.categories.map((category) => ({
    ...category,
    products: category.products.map((product) => (product.id === SISIG_ID ? { ...product, promotionBadges: [deal.offer] } : product)),
  })),
};
