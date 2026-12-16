/* Temporary design harness: dumps the real component DOM so it can be screenshotted and reviewed. */
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { mkdirSync, writeFileSync } from "node:fs";
import { resolve } from "node:path";
import type { ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CategoriesWorkspace } from "./CategoriesWorkspace";

vi.mock("next/link", () => ({
  default: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>{children}</a>
  ),
}));

const fetchMock = vi.fn<typeof fetch>();
const OUT = resolve(process.cwd(), "visual-categories");

const CATEGORIES = [
  { id: "11111111-1111-4111-8111-111111111111", name: "Mains", position: 1, available: true, stationId: null, stationName: null },
  { id: "22222222-2222-4222-8222-222222222222", name: "Sides", position: 2, available: true, stationId: null, stationName: null },
  { id: "33333333-3333-4333-8333-333333333333", name: "Drinks", position: 3, available: true, stationId: null, stationName: null },
];

const DISHES: [string, number, string][] = [
  ["Chicken Adobo", 1, CATEGORIES[0].id],
  ["Pancit Canton", 2, CATEGORIES[0].id],
  ["Beef Tapa", 3, CATEGORIES[0].id],
  ["Pork Sisig", 4, CATEGORIES[0].id],
  ["Lumpiang Shanghai", 1, CATEGORIES[1].id],
  ["Garlic Rice", 2, CATEGORIES[1].id],
  ["Calamansi Juice", 1, CATEGORIES[2].id],
  ["Iced Tea", 2, CATEGORIES[2].id],
];

const PRODUCTS = DISHES.map(([name, position, categoryId], index) => ({
  id: `aaaaaaaa-0000-4000-8000-00000000000${index + 1}`,
  categoryId,
  name,
  description: null,
  priceCentavos: 18_000 + index * 1_000,
  currency: "PHP",
  position,
  available: true,
  chefRecommended: false,
  lowStock: false,
  soldOut: false,
  taxTreatment: "VATABLE" as const,
  statutoryDiscountEligible: true,
  imageId: null,
  imageUrl: null,
  modifierGroups: [],
}));

const page = (items: unknown[]) => ({ items, page: 0, size: 100, totalElements: items.length, totalPages: 1 });
const json = (body: unknown) =>
  Promise.resolve(new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json" } }));

beforeEach(() => {
  fetchMock.mockReset();
  fetchMock.mockImplementation((input) => {
    const url = String(input);
    if (url.startsWith("/api/catalog/categories")) return json(page(CATEGORIES));
    if (url.startsWith("/api/catalog/products")) return json(page(PRODUCTS));
    return json({ orders: [{}, {}], truncated: false });
  });
  vi.stubGlobal("fetch", fetchMock);
  mkdirSync(OUT, { recursive: true });
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function save(name: string, html: string) {
  writeFileSync(resolve(OUT, name), html, "utf8");
}

describe("visual harness", () => {
  it("dumps the categories workspace", async () => {
    const { container } = render(<CategoriesWorkspace />);
    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    save("categories-live.html", container.innerHTML);
  });

  it("dumps reorder mode and the add form", async () => {
    const { container } = render(<CategoriesWorkspace />);
    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Reorder" }));
    save("categories-reorder.html", screen.getByRole("dialog").outerHTML);
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

    fireEvent.click(screen.getByRole("button", { name: "Add category" }));
    save("categories-form.html", screen.getByRole("dialog").outerHTML);
    expect(container).toBeTruthy();
  });
});
