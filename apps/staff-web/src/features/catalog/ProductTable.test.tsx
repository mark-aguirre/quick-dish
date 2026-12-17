import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { ProductTable } from "./ProductTable";

const fetchMock = vi.fn<typeof fetch>();

const mains = {
  id: "11111111-1111-4111-8111-111111111111",
  name: "Mains",
  position: 1,
  available: true,
  stationId: null,
  stationName: null,
};
const soups = {
  id: "22222222-2222-4222-8222-222222222222",
  name: "Soups",
  position: 2,
  available: true,
  stationId: null,
  stationName: null,
};
const adobo = {
  id: "44444444-4444-4444-8444-444444444444",
  categoryId: mains.id,
  name: "Chicken Adobo",
  description: "Soy, vinegar, and garlic",
  priceCentavos: 19950,
  currency: "PHP" as const,
  position: 1,
  available: true,
  chefRecommended: false,
  lowStock: false,
  soldOut: false,
  taxTreatment: "VATABLE" as const,
  statutoryDiscountEligible: true,
  imageId: "66666666-6666-4666-8666-666666666666",
  imageUrl: "https://images.example.test/adobo.webp",
  modifierGroups: [],
};
const sinigang = {
  id: "55555555-5555-4555-8555-555555555555",
  categoryId: soups.id,
  name: "Sinigang",
  description: "Tamarind soup",
  priceCentavos: 28000,
  currency: "PHP" as const,
  position: 2,
  available: false,
  chefRecommended: false,
  lowStock: false,
  soldOut: false,
  taxTreatment: "VATABLE" as const,
  statutoryDiscountEligible: true,
  imageId: null,
  imageUrl: null,
  modifierGroups: [],
};

const json = (body: unknown, status = 200) =>
  Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));

function productPage(items = [adobo, sinigang]) {
  return { items, page: 0, size: 100, totalElements: items.length, totalPages: items.length ? 1 : 0 };
}

function renderTable() {
  return render(<ProductTable categories={[mains, soups]} onEdit={vi.fn()} refreshKey={0} />);
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

it("summarizes loaded products and their availability", async () => {
  fetchMock.mockImplementationOnce(() => json(productPage()));

  renderTable();

  expect(await screen.findByText("Chicken Adobo")).toBeInTheDocument();
  const summary = screen.getByRole("region", { name: "Menu summary" });
  expect(within(summary).getByLabelText("2 products")).toBeInTheDocument();
  expect(within(summary).getByLabelText("1 available product")).toBeInTheDocument();
  expect(within(summary).getByLabelText("1 unavailable product")).toBeInTheDocument();
  expect(screen.queryByText(/Showing the first/)).not.toBeInTheDocument();
});

it("warns when more products exist than the first page shows", async () => {
  fetchMock.mockImplementationOnce(() => json({ items: [adobo, sinigang], page: 0, size: 100, totalElements: 142, totalPages: 2 }));

  renderTable();

  expect(await screen.findByText(/Showing the first 2 of 142 products/)).toBeInTheDocument();
});

it("filters products by a case-insensitive name search", async () => {
  fetchMock.mockImplementationOnce(() => json(productPage()));

  renderTable();
  await screen.findByText("Chicken Adobo");
  fireEvent.change(screen.getByRole("searchbox", { name: "Search products" }), { target: { value: "sINi" } });

  expect(screen.getByText("Sinigang")).toBeInTheDocument();
  expect(screen.queryByText("Chicken Adobo")).not.toBeInTheDocument();
});

it("filters products by category and exposes the selected category", async () => {
  fetchMock.mockImplementationOnce(() => json(productPage()));

  renderTable();
  await screen.findByText("Chicken Adobo");
  fireEvent.click(screen.getByRole("button", { name: "Mains" }));

  expect(screen.getByRole("button", { name: "Mains" })).toHaveAttribute("aria-pressed", "true");
  expect(screen.getByText("Chicken Adobo")).toBeInTheDocument();
  expect(screen.queryByText("Sinigang")).not.toBeInTheDocument();
});

it("clears a product filter that has no matches", async () => {
  fetchMock.mockImplementationOnce(() => json(productPage()));

  renderTable();
  await screen.findByText("Chicken Adobo");
  fireEvent.change(screen.getByRole("searchbox", { name: "Search products" }), { target: { value: "halo-halo" } });

  expect(screen.getByText("No matching products")).toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: "Clear filters" }));
  expect(screen.getByText("Chicken Adobo")).toBeInTheDocument();
  expect(screen.getByText("Sinigang")).toBeInTheDocument();
});

it("shows uploaded product photos and a stable missing-photo fallback", async () => {
  fetchMock.mockImplementationOnce(() => json(productPage()));

  renderTable();

  const photo = await screen.findByRole("img", { name: "Chicken Adobo product photo" });
  expect(photo).toHaveAttribute("src", `/api/catalog/product-images/${adobo.imageId}`);
  expect(photo).toHaveAttribute("loading", "lazy");
  expect(photo).toHaveAttribute("decoding", "async");
  const sinigangCard = screen.getByRole("article", { name: "Sinigang" });
  expect(within(sinigangCard).getByText("No photo")).toBeInTheDocument();

  fireEvent.error(photo);
  expect(within(screen.getByRole("article", { name: "Chicken Adobo" })).getByText("No photo")).toBeInTheDocument();
});

it("shows a replacement image after the previous product image failed", async () => {
  const replacement = { ...adobo, imageId: "77777777-7777-4777-8777-777777777777", imageUrl: "https://images.example.test/adobo-new.webp" };
  fetchMock
    .mockImplementationOnce(() => json(productPage([adobo])))
    .mockImplementationOnce(() => json(productPage([replacement])));

  const view = render(<ProductTable categories={[mains, soups]} onEdit={vi.fn()} refreshKey={0} />);
  const failedPhoto = await screen.findByRole("img", { name: "Chicken Adobo product photo" });
  fireEvent.error(failedPhoto);
  expect(within(screen.getByRole("article", { name: "Chicken Adobo" })).getByText("No photo")).toBeInTheDocument();

  view.rerender(<ProductTable categories={[mains, soups]} onEdit={vi.fn()} refreshKey={1} />);
  await waitFor(() => expect(screen.getByRole("img", { name: "Chicken Adobo product photo" })).toHaveAttribute("src", `/api/catalog/product-images/${replacement.imageId}`));
});

it("keeps each product busy until its own concurrent mutation finishes", async () => {
  let resolveAvailability!: (response: Response) => void;
  let resolveDelete!: (response: Response) => void;
  const availabilityResponse = new Promise<Response>((resolve) => { resolveAvailability = resolve; });
  const deleteResponse = new Promise<Response>((resolve) => { resolveDelete = resolve; });

  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    if (url.includes("/api/catalog/products?")) return json(productPage());
    if (url.endsWith(`/products/${adobo.id}/availability`) && init?.method === "PATCH") return availabilityResponse;
    if (url.endsWith(`/products/${sinigang.id}`) && init?.method === "DELETE") return deleteResponse;
    throw new Error(`Unexpected request: ${init?.method ?? "GET"} ${url}`);
  });

  renderTable();
  await screen.findByText("Chicken Adobo");
  const adoboCard = screen.getByRole("article", { name: "Chicken Adobo" });
  const sinigangCard = screen.getByRole("article", { name: "Sinigang" });

  fireEvent.click(within(adoboCard).getByRole("button", { name: "Mark Chicken Adobo unavailable" }));
  expect(within(adoboCard).getByRole("button", { name: "Edit" })).toBeDisabled();
  fireEvent.click(within(sinigangCard).getByLabelText("Actions for Sinigang"));
  fireEvent.click(within(sinigangCard).getByRole("button", { name: "Delete Sinigang" }));
  expect(screen.getByRole("dialog", { name: "Delete Sinigang?" })).toHaveTextContent("customer menu");
  fireEvent.click(screen.getByRole("button", { name: "Delete product" }));
  expect(sinigangCard).toHaveAttribute("aria-busy", "true");
  expect(within(sinigangCard).getByRole("button", { name: "Edit" })).toBeDisabled();

  resolveAvailability(new Response(JSON.stringify({ ...adobo, available: false }), { status: 200, headers: { "content-type": "application/json" } }));
  await waitFor(() => expect(within(adoboCard).getByText("Unavailable")).toBeInTheDocument());
  expect(sinigangCard).toHaveAttribute("aria-busy", "true");

  resolveDelete(new Response(null, { status: 204 }));
  await waitFor(() => expect(screen.queryByRole("article", { name: "Sinigang" })).not.toBeInTheDocument());
});

it("changes availability and deletes only the selected product", async () => {
  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    if (url.includes("/api/catalog/products?")) return json(productPage());
    if (url.endsWith(`/products/${adobo.id}/availability`) && init?.method === "PATCH") return json({ ...adobo, available: false });
    if (url.endsWith(`/products/${sinigang.id}`) && init?.method === "DELETE") return Promise.resolve(new Response(null, { status: 204 }));
    throw new Error(`Unexpected request: ${init?.method ?? "GET"} ${url}`);
  });

  renderTable();
  expect(await screen.findByText("₱199.50")).toBeInTheDocument();
  const availability = screen.getByRole("button", { name: "Mark Chicken Adobo unavailable" });
  expect(availability).toHaveAttribute("aria-pressed", "true");
  fireEvent.click(availability);

  const adoboCard = screen.getByRole("article", { name: "Chicken Adobo" });
  expect(await within(adoboCard).findByText("Unavailable")).toBeInTheDocument();
  expect(within(adoboCard).getByRole("button", { name: "Make Chicken Adobo available" })).toHaveAttribute("aria-pressed", "false");
  expect(within(screen.getByRole("article", { name: "Sinigang" })).getByText("Unavailable")).toBeInTheDocument();

  fireEvent.click(screen.getByLabelText("Actions for Sinigang"));
  fireEvent.click(screen.getByRole("button", { name: "Delete Sinigang" }));
  expect(screen.getByRole("dialog", { name: "Delete Sinigang?" })).toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: "Delete product" }));
  await waitFor(() => expect(screen.queryByRole("article", { name: "Sinigang" })).not.toBeInTheDocument());
  expect(screen.getByRole("article", { name: "Chicken Adobo" })).toBeInTheDocument();
});

it("shows error, retry, and empty states", async () => {
  fetchMock.mockImplementationOnce(() => json({}, 500));
  renderTable();

  expect(await screen.findByRole("alert")).toHaveTextContent("couldn't load products");
  fetchMock.mockImplementationOnce(() => json(productPage([])));
  fireEvent.click(screen.getByRole("button", { name: "Try again" }));

  expect(await screen.findByText("No products yet")).toBeInTheDocument();
});
