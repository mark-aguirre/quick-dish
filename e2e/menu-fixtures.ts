export interface MenuCategoryFixture {
  name: string;
  position: number;
}

export interface MenuModifierOptionFixture {
  name: string;
  priceDeltaCentavos: number;
  position: number;
  available: boolean;
}

export interface MenuModifierGroupFixture {
  name: string;
  minSelections: number;
  maxSelections: number;
  position: number;
  options: MenuModifierOptionFixture[];
}

export interface MenuProductFixture {
  category: string;
  name: string;
  description: string;
  priceCentavos: number;
  position: number;
  imageFile: string;
  modifierGroups: MenuModifierGroupFixture[];
}

export const MENU_CATEGORIES: MenuCategoryFixture[] = [
  { name: "Mains", position: 1 },
  { name: "Noodles", position: 2 },
  { name: "Sides", position: 3 },
  { name: "Drinks", position: 4 },
];

const sizeOptions = (largePriceCentavos: number): MenuModifierGroupFixture[] => [{
  name: "Size",
  minSelections: 1,
  maxSelections: 1,
  position: 1,
  options: [
    { name: "Regular", priceDeltaCentavos: 0, position: 1, available: true },
    { name: "Large", priceDeltaCentavos: largePriceCentavos, position: 2, available: true },
  ],
}];

export const MENU_PRODUCTS: MenuProductFixture[] = [
  {
    category: "Mains",
    name: "Chicken Adobo",
    description: "Classic chicken braised in soy sauce, vinegar and garlic.",
    priceCentavos: 25_000,
    position: 1,
    imageFile: "chicken-adobo.png",
    modifierGroups: [{
      name: "Rice",
      minSelections: 1,
      maxSelections: 1,
      position: 1,
      options: [{ name: "Steamed rice", priceDeltaCentavos: 5_000, position: 1, available: true }],
    }],
  },
  {
    category: "Mains",
    name: "Beef Tapa",
    description: "Sweet-savory marinated beef served with garlic rice.",
    priceCentavos: 28_000,
    position: 2,
    imageFile: "beef-tapa.png",
    modifierGroups: [{
      name: "Egg",
      minSelections: 0,
      maxSelections: 1,
      position: 1,
      options: [{ name: "Fried egg", priceDeltaCentavos: 3_500, position: 1, available: true }],
    }],
  },
  {
    category: "Mains",
    name: "Pork Sisig",
    description: "Sizzling chopped pork with calamansi, onions and chilies.",
    priceCentavos: 29_500,
    position: 3,
    imageFile: "pork-sisig.png",
    modifierGroups: [{
      name: "Heat",
      minSelections: 0,
      maxSelections: 1,
      position: 1,
      options: [
        { name: "Mild", priceDeltaCentavos: 0, position: 1, available: true },
        { name: "Spicy", priceDeltaCentavos: 0, position: 2, available: true },
        { name: "Extra spicy", priceDeltaCentavos: 0, position: 3, available: true },
      ],
    }],
  },
  {
    category: "Noodles",
    name: "Pancit Canton",
    description: "Stir-fried noodles with vegetables and savory sauce.",
    priceCentavos: 22_000,
    position: 1,
    imageFile: "pancit-canton.png",
    modifierGroups: sizeOptions(7_000),
  },
  {
    category: "Sides",
    name: "Lumpiang Shanghai",
    description: "Crisp pork spring rolls with sweet chili dip.",
    priceCentavos: 16_000,
    position: 1,
    imageFile: "lumpiang-shanghai.png",
    modifierGroups: [],
  },
  {
    category: "Sides",
    name: "Garlic Rice",
    description: "Fragrant rice tossed with toasted garlic.",
    priceCentavos: 6_000,
    position: 2,
    imageFile: "garlic-rice.png",
    modifierGroups: [],
  },
  {
    category: "Drinks",
    name: "Calamansi Juice",
    description: "A bright Philippine citrus cooler served over ice.",
    priceCentavos: 9_000,
    position: 1,
    imageFile: "calamansi-juice.png",
    modifierGroups: sizeOptions(3_000),
  },
  {
    category: "Drinks",
    name: "Iced Tea",
    description: "Chilled black tea with lemon.",
    priceCentavos: 8_000,
    position: 2,
    imageFile: "iced-tea.png",
    modifierGroups: sizeOptions(3_000),
  },
];
