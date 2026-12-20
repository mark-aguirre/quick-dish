import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import type { ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CategoriesWorkspace } from "./CategoriesWorkspace";

vi.mock("next/link", () => ({
  default: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>{children}</a>
  ),
}));

type Category = { id: string; name: string; position: number; available: boolean; stationId: string | null; stationName: string | null };

const fetchMock = vi.fn<typeof fetch>();
const mains: Category = { id: "11111111-1111-4111-8111-111111111111", name: "Mains", position: 1, available: true, stationId: null, stationName: null };
const sides: Category = { id: "22222222-2222-4222-8222-222222222222", name: "Sides", position: 2, available: true, stationId: null, stationName: null };
const drinks: Category = { id: "33333333-3333-4333-8333-333333333333", name: "Drinks", position: 3, available: true, stationId: null, stationName: null };

function product(id: string, categoryId: string, name: string, position: number) {
  return {
    id,
    categoryId,
    name,
    description: null,
    priceCentavos: 19_900,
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
  };
}

const PRODUCTS = [
  product("aaaaaaaa-0000-4000-8000-000000000001", mains.id, "Chicken Adobo", 1),
  product("aaaaaaaa-0000-4000-8000-000000000002", mains.id, "Pancit Canton", 2),
  product("aaaaaaaa-0000-4000-8000-000000000003", mains.id, "Beef Tapa", 3),
  product("aaaaaaaa-0000-4000-8000-000000000004", mains.id, "Pork Sisig", 4),
  product("aaaaaaaa-0000-4000-8000-000000000005", sides.id, "Lumpiang Shanghai", 1),
  product("aaaaaaaa-0000-4000-8000-000000000006", sides.id, "Garlic Rice", 2),
  product("aaaaaaaa-0000-4000-8000-000000000007", drinks.id, "Calamansi Juice", 1),
  product("aaaaaaaa-0000-4000-8000-000000000008", drinks.id, "Iced Tea", 2),
];

/** A standing-in catalog API: it holds state, so a saved order is still there on the next render. */
const db = {
  categories: [] as Category[],
  stations: [] as Array<{ id: string; name: string; displayPosition: number }>,
  products: [] as ReturnType<typeof product>[],
  faults: new Set<"categories" | "products" | "write">(),
  writes: [] as { method: string; url: string; body: unknown }[],
  /** 1-based PUT index from which writes start failing, so a reorder can fail part-way. */
  failPutFrom: 0,
  putCount: 0,
  /** How many times the category list has been read, so a reload after a partial write is observable. */
  categoryReads: 0,
};
let sequence = 0;

const json = (body: unknown, status = 200) =>
  Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const page = (items: unknown[]) => ({ items, page: 0, size: 100, totalElements: items.length, totalPages: 1 });
const newId = () => `${(0x44444440 + ++sequence).toString(16)}-4444-4444-8444-444444444444`;

/** The API resolves a category's station name on every read and write; the console never sends one. */
function stationNameOf(body: Record<string, unknown>): string | null {
  return db.stations.find((station) => station.id === body.stationId)?.name ?? null;
}

function catalogApi(input: RequestInfo | URL, init?: RequestInit): Promise<Response> {
  const url = String(input);
  const method = init?.method ?? "GET";
  const body: Record<string, never> = init?.body ? JSON.parse(String(init.body)) : {};
  if (method !== "GET") db.writes.push({ method, url, body });

  if (url.startsWith("/api/kitchen/orders")) return json({ orders: [], truncated: false });
  if (url.startsWith("/api/kitchen/stations")) return json({ stations: db.stations });
  if (url.startsWith("/api/catalog/products")) {
    return db.faults.has("products") ? json({}, 503) : json(page(db.products));
  }
  if (!url.startsWith("/api/catalog/categories")) return json({}, 404);
  if (method === "GET") {
    db.categoryReads++;
    return db.faults.has("categories") ? json({}, 503) : json(page(db.categories));
  }
  if (db.faults.has("write")) return json({}, 500);
  if (method === "PUT" && db.failPutFrom > 0 && ++db.putCount >= db.failPutFrom) return json({}, 500);
  if (method === "POST") {
    const created = { id: newId(), stationName: stationNameOf(body), ...body } as unknown as Category;
    db.categories.push(created);
    return json(created, 201);
  }

  const id = url.slice(url.lastIndexOf("/") + 1);
  if (method === "PUT") {
    const saved = { id, stationName: stationNameOf(body), ...body } as unknown as Category;
    db.categories = db.categories.map((item) => (item.id === id ? saved : item));
    return json(saved);
  }
  if (method === "DELETE") {
    // The API refuses to delete a category that still has products; it never deletes the products.
    if (db.products.some((item) => item.categoryId === id)) return json({ status: 409 }, 409);
    db.categories = db.categories.filter((item) => item.id !== id);
    return Promise.resolve(new Response(null, { status: 204 }));
  }
  return json({}, 405);
}

function given(categories: Category[], products = PRODUCTS) {
  db.categories = [...categories];
  db.products = products.filter((item) => categories.some(({ id }) => id === item.categoryId));
  fetchMock.mockImplementation(catalogApi);
}

const card = (name: string) => screen.getByRole("article", { name });

beforeEach(() => {
  sequence = 0;
  db.faults.clear();
  db.stations = [];
  db.writes = [];
  db.failPutFrom = 0;
  db.putCount = 0;
  db.categoryReads = 0;
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("CategoriesWorkspace", () => {
  it("leads with the page, its summary and every category in menu order", async () => {
    given([drinks, mains, sides]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 1, name: "Your categories" })).toBeInTheDocument();
    expect(screen.getByText("A little order for your delicious menu.")).toBeInTheDocument();
    expect(await screen.findByText("Menu ready")).toBeInTheDocument();
    expect(screen.getAllByRole("heading", { level: 3 }).map((heading) => heading.textContent))
      .toEqual(["Mains", "Sides", "Drinks"]);

    const summary = screen.getByLabelText("Category summary");
    expect(summary).toHaveTextContent("3categories");
    expect(summary).toHaveTextContent("8products");
    expect(summary).toHaveTextContent("0uncategorized");
  });

  it("counts and previews the products in each category", async () => {
    given([mains, sides, drinks]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    expect(within(card("Mains")).getByText("4 products")).toBeInTheDocument();
    expect(within(card("Mains")).getByText("Hearty favorites for every appetite.")).toBeInTheDocument();
    expect(within(card("Mains")).getAllByRole("listitem").map((item) => item.querySelector(".qc-preview__name")?.textContent))
      .toEqual(["Chicken Adobo", "Pancit Canton", "Beef Tapa", "Pork Sisig"]);
    expect(within(card("Sides")).getByText("2 products")).toBeInTheDocument();
    expect(within(card("Sides")).getAllByRole("listitem")).toHaveLength(2);
    expect(within(card("Drinks")).getByRole("img", { name: "Drinks, no dish illustration yet" }))
      .toBeInTheDocument();
  });

  it("opens the menu filtered to one category from its card", async () => {
    given([mains, sides, drinks]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    expect(within(card("Mains")).getByRole("link", { name: "View products in Mains" }))
      .toHaveAttribute("href", `/menu?category=${mains.id}`);
  });

  it("searches by category name and by a dish inside, and clears again", async () => {
    given([mains, sides, drinks]);
    render(<CategoriesWorkspace />);

    const search = await screen.findByRole("searchbox", { name: "Search categories" });
    fireEvent.change(search, { target: { value: "drink" } });
    expect(screen.getAllByRole("heading", { level: 3 }).map((heading) => heading.textContent)).toEqual(["Drinks"]);

    fireEvent.change(search, { target: { value: "lumpiang" } });
    expect(screen.getAllByRole("heading", { level: 3 }).map((heading) => heading.textContent)).toEqual(["Sides"]);

    fireEvent.change(search, { target: { value: "sushi" } });
    expect(screen.getByRole("heading", { name: "No categories found" })).toBeInTheDocument();
    expect(screen.getByText("Try another search or add a new category.")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Show all categories" }));
    expect(screen.getAllByRole("heading", { level: 3 })).toHaveLength(3);
    expect(screen.getByRole("searchbox", { name: "Search categories" })).toHaveValue("");
  });

  it("adds a category, and will not save a name that is only spaces", async () => {
    given([mains]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Add category" }));
    const dialog = screen.getByRole("dialog", { name: "Add category" });
    expect(within(dialog).getByLabelText(/Display order/)).toHaveValue(2);

    fireEvent.change(within(dialog).getByLabelText(/Category name/), { target: { value: "   " } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Add category" }));
    expect(within(dialog).getByText("Enter a category name, for example Mains.")).toBeInTheDocument();
    expect(db.categories).toHaveLength(1);

    fireEvent.change(within(dialog).getByLabelText(/Category name/), { target: { value: " Desserts " } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Add category" }));

    expect(await screen.findByRole("heading", { level: 3, name: "Desserts" })).toBeInTheDocument();
    expect(screen.getByRole("status")).toHaveTextContent("Category saved");
    expect(db.categories.at(-1)).toMatchObject({ name: "Desserts", position: 2, available: true });
  });

  it("keeps a category added while the first load is still in flight", async () => {
    given([mains]);
    let releaseStations!: () => void;
    const stationsHeld = new Promise<void>((done) => (releaseStations = done));
    let held = true;
    fetchMock.mockImplementation((input, init) => {
      if (held && String(input).startsWith("/api/kitchen/stations")) {
        held = false;
        return stationsHeld.then(() => json({ stations: [] }));
      }
      return catalogApi(input, init);
    });
    render(<CategoriesWorkspace />);
    await waitFor(() => expect(db.categoryReads).toBe(1));

    fireEvent.click(screen.getByRole("button", { name: "Add category" }));
    const dialog = screen.getByRole("dialog", { name: "Add category" });
    fireEvent.change(within(dialog).getByLabelText(/Category name/), { target: { value: "Desserts" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Add category" }));
    await waitFor(() => expect(db.categories).toHaveLength(2));

    releaseStations();
    expect(await screen.findByRole("heading", { level: 3, name: "Desserts" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
  });

  it("warns about a duplicate name without blocking it", async () => {
    given([mains]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Add category" }));
    const dialog = screen.getByRole("dialog", { name: "Add category" });
    fireEvent.change(within(dialog).getByLabelText(/Category name/), { target: { value: "mains" } });

    expect(within(dialog).getByText(/Another category is already called mains/)).toBeInTheDocument();
    expect(within(dialog).getByRole("button", { name: "Add category" })).toBeEnabled();
  });

  it("renames a category and keeps every product in it", async () => {
    given([mains, sides, drinks]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    fireEvent.click(within(card("Mains")).getByRole("button", { name: "Edit category" }));
    const dialog = screen.getByRole("dialog", { name: "Edit Mains" });
    fireEvent.change(within(dialog).getByLabelText(/Category name/), { target: { value: "Main dishes" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Save category" }));

    expect(await screen.findByRole("heading", { level: 3, name: "Main dishes" })).toBeInTheDocument();
    expect(within(card("Main dishes")).getByText("4 products")).toBeInTheDocument();
    expect(db.products.filter((item) => item.categoryId === mains.id)).toHaveLength(4);
    expect(db.writes).toEqual([
      { method: "PUT", url: `/api/catalog/categories/${mains.id}`, body: { name: "Main dishes", position: 1, available: true, stationId: null } },
    ]);
  });

  it("keeps a category with products until they are moved, and never deletes products with it", async () => {
    given([mains, sides, drinks]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    fireEvent.click(within(card("Mains")).getByLabelText("More actions for Mains"));
    fireEvent.click(within(card("Mains")).getByRole("button", { name: "Delete category" }));

    const blocked = screen.getByRole("dialog", { name: "Move the products in Mains first" });
    expect(blocked).toHaveTextContent("Mains still holds 4 products");
    expect(blocked).toHaveTextContent("never deletes products with a category");
    expect(within(blocked).getByRole("link", { name: "Open these products" }))
      .toHaveAttribute("href", `/menu?category=${mains.id}`);
    expect(within(blocked).queryByRole("button", { name: "Delete category" })).not.toBeInTheDocument();

    fireEvent.click(within(blocked).getByRole("button", { name: "Keep category" }));
    expect(screen.getByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    expect(db.writes).toEqual([]);
  });

  it("deletes an empty category after a confirmation", async () => {
    const empty = { id: "55555555-5555-4555-8555-555555555555", name: "Desserts", position: 4, available: true, stationId: null, stationName: null };
    given([mains, empty]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Desserts" })).toBeInTheDocument();
    fireEvent.click(within(card("Desserts")).getByLabelText("More actions for Desserts"));
    fireEvent.click(within(card("Desserts")).getByRole("button", { name: "Delete category" }));

    const dialog = screen.getByRole("dialog", { name: "Delete Desserts?" });
    expect(dialog).toHaveTextContent("No products are deleted.");
    fireEvent.click(within(dialog).getByRole("button", { name: "Delete category" }));

    await waitFor(() => expect(screen.queryByRole("heading", { level: 3, name: "Desserts" })).not.toBeInTheDocument());
    expect(screen.getByRole("status")).toHaveTextContent("Desserts is deleted. No products were deleted.");
    expect(db.categories.map(({ name }) => name)).toEqual(["Mains"]);
  });

  it("reorders with the keyboard, saves the new order, and keeps it on the next visit", async () => {
    given([mains, sides, drinks]);
    const view = render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Reorder" }));
    const dialog = screen.getByRole("dialog", { name: "Change menu order" });
    fireEvent.click(within(dialog).getByRole("button", { name: "Move Drinks up" }));
    expect(within(dialog).getAllByRole("listitem").map((item) => item.textContent))
      .toEqual(["1Mains", "2Drinks", "3Sides"]);

    fireEvent.click(within(dialog).getByRole("button", { name: "Save order" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(screen.getByRole("status")).toHaveTextContent("Menu order updated");
    expect(screen.getAllByRole("heading", { level: 3 }).map((heading) => heading.textContent))
      .toEqual(["Mains", "Drinks", "Sides"]);
    expect(db.writes.map(({ method, body }) => [method, body])).toEqual([
      ["PUT", { name: "Drinks", position: 2, available: true, stationId: null }],
      ["PUT", { name: "Sides", position: 3, available: true, stationId: null }],
    ]);

    view.unmount();
    render(<CategoriesWorkspace />);
    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    expect(screen.getAllByRole("heading", { level: 3 }).map((heading) => heading.textContent))
      .toEqual(["Mains", "Drinks", "Sides"]);
  });

  it("leaves the order alone when reordering is cancelled", async () => {
    given([mains, sides, drinks]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Reorder" }));
    const dialog = screen.getByRole("dialog", { name: "Change menu order" });
    fireEvent.click(within(dialog).getByRole("button", { name: "Move Sides up" }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Cancel" }));

    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(screen.getAllByRole("heading", { level: 3 }).map((heading) => heading.textContent))
      .toEqual(["Mains", "Sides", "Drinks"]);
    expect(db.writes).toEqual([]);
  });

  it("tells the truth and reloads when a reorder is only partly saved", async () => {
    given([mains, sides, drinks]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    const readsBefore = db.categoryReads;
    fireEvent.click(screen.getByRole("button", { name: "Reorder" }));
    const dialog = screen.getByRole("dialog", { name: "Change menu order" });
    // Moving Drinks up makes two position changes (Drinks, then Sides); fail on the second write.
    fireEvent.click(within(dialog).getByRole("button", { name: "Move Drinks up" }));
    db.failPutFrom = 2;
    fireEvent.click(within(dialog).getByRole("button", { name: "Save order" }));

    expect(await within(dialog).findByText(/saved only part of the new order/i)).toBeInTheDocument();
    expect(within(dialog).queryByText(/still shows the old one/i)).not.toBeInTheDocument();
    // The first write landed, so exactly one category position was saved before the failure.
    expect(db.writes.filter(({ method }) => method === "PUT")).toHaveLength(2);
    expect(db.categories.find(({ name }) => name === "Drinks")?.position).toBe(2);
    // The partial-write path reloaded the true order from the server.
    await waitFor(() => expect(db.categoryReads).toBeGreaterThan(readsBefore));
  });

  it("says the order guests see, and reorders from that panel too", async () => {
    given([mains, sides, drinks]);
    render(<CategoriesWorkspace />);

    const panel = await screen.findByRole("region", { name: "Menu display order" });
    expect(panel).toHaveTextContent("This is the order guests see when browsing your menu.");
    expect(within(panel).getAllByRole("listitem").map((item) => item.textContent)).toEqual(["1Mains", "2Sides", "3Drinks"]);

    fireEvent.click(within(panel).getByRole("button", { name: "Change order" }));
    expect(screen.getByRole("dialog", { name: "Change menu order" })).toBeInTheDocument();
  });

  it("shows a skeleton while loading and never a count it does not have", async () => {
    let release!: (value: Response) => void;
    fetchMock.mockImplementation((input) =>
      String(input).startsWith("/api/catalog/categories")
        ? new Promise((done) => (release = done))
        : json(page([])));
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("status")).toHaveTextContent("Loading categories");
    expect(screen.queryByLabelText("Category summary")).not.toBeInTheDocument();

    release(new Response(JSON.stringify(page([])), { status: 200, headers: { "content-type": "application/json" } }));
    expect(await screen.findByRole("heading", { name: "No categories yet" })).toBeInTheDocument();
  });

  it("keeps the page usable when products cannot be loaded", async () => {
    given([mains, sides, drinks]);
    db.faults.add("products");
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    expect(screen.getByText(/Products are unavailable right now/)).toBeInTheDocument();
    expect(within(card("Mains")).getByText("Product count unavailable")).toBeInTheDocument();
    expect(screen.queryByText("4 products")).not.toBeInTheDocument();
  });

  it("explains a failed load and tries again", async () => {
    given([mains]);
    db.faults.add("categories");
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("alert")).toHaveTextContent("We couldn't load your categories");
    db.faults.clear();
  db.stations = [];
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
  });

  it("keeps the entered details when saving fails", async () => {
    given([mains]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Mains" })).toBeInTheDocument();
    db.faults.add("write");
    fireEvent.click(screen.getByRole("button", { name: "Add category" }));
    const dialog = screen.getByRole("dialog", { name: "Add category" });
    fireEvent.change(within(dialog).getByLabelText(/Category name/), { target: { value: "Desserts" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Add category" }));

    expect(await within(dialog).findByRole("alert")).toHaveTextContent("We couldn't save the category");
    expect(within(dialog).getByLabelText(/Category name/)).toHaveValue("Desserts");
    expect(within(dialog).getByRole("button", { name: "Add category" })).toBeEnabled();
  });

  it("hides a category from guests without touching its products", async () => {
    given([mains, sides, drinks]);
    render(<CategoriesWorkspace />);

    expect(await screen.findByRole("heading", { level: 3, name: "Drinks" })).toBeInTheDocument();
    fireEvent.click(within(card("Drinks")).getByLabelText("More actions for Drinks"));
    fireEvent.click(within(card("Drinks")).getByRole("button", { name: "Hide from guests" }));

    expect(await screen.findByText(/Drinks is now hidden from guests/)).toBeInTheDocument();
    expect(within(card("Drinks")).getByText("Hidden from guests")).toBeInTheDocument();
    expect(within(card("Drinks")).getAllByRole("listitem")).toHaveLength(2);
    expect(db.writes).toEqual([
      { method: "PUT", url: `/api/catalog/categories/${drinks.id}`, body: { name: "Drinks", position: 3, available: false, stationId: null } },
    ]);
  });
});
