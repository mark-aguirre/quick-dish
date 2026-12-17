import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { CatalogAdmin } from "./CatalogAdmin";

const fetchMock = vi.fn<typeof fetch>();
const category = { id: "11111111-1111-4111-8111-111111111111", name: "Mains", position: 1, available: true, stationId: null, stationName: null };
const productA = {
  id: "44444444-4444-4444-8444-444444444444",
  categoryId: category.id,
  name: "Adobo",
  description: "Soy and vinegar",
  priceCentavos: 19950,
  currency: "PHP",
  position: 1,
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
const productB = {
  id: "55555555-5555-4555-8555-555555555555",
  categoryId: category.id,
  name: "Sinigang",
  description: "Tamarind soup",
  priceCentavos: 28000,
  currency: "PHP",
  position: 2,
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
const json = (body: unknown, status = 200) =>
  Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));

function successfulCatalog(input: RequestInfo | URL, init?: RequestInit) {
  const url = String(input);
  if (url.includes("/api/catalog/categories")) return json({ items: [category], page: 0, size: 100, totalElements: 1, totalPages: 1 });
  if (url.includes("/api/catalog/products?")) return json({ items: [productA, productB], page: 0, size: 100, totalElements: 2, totalPages: 1 });
  if (url === `/api/catalog/products/${productB.id}` && init?.method === "PUT") {
    return json({ ...productB, ...JSON.parse(String(init.body)), currency: "PHP", imageUrl: null });
  }
  throw new Error(`Unexpected request: ${init?.method ?? "GET"} ${url}`);
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

it("presents the menu workspace and opens an accessible add-product editor", async () => {
  fetchMock.mockImplementation(successfulCatalog);
  render(<CatalogAdmin />);

  expect(screen.getByRole("heading", { level: 1, name: "Your menu" })).toBeInTheDocument();
  expect(screen.getByText("Good food, ready to serve.")).toBeInTheDocument();
  const addButton = await screen.findByRole("button", { name: "Add product" });
  addButton.focus();
  fireEvent.click(addButton);

  expect(screen.getByRole("dialog", { name: "Add product" })).toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: "Close product editor" }));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  expect(addButton).toHaveFocus();
});

it("loads the selected product draft in the edit dialog before submitting", async () => {
  fetchMock.mockImplementation(successfulCatalog);
  render(<CatalogAdmin />);

  const editButtons = await screen.findAllByRole("button", { name: "Edit" });
  fireEvent.click(editButtons[0]);
  expect(screen.getByRole("dialog", { name: "Edit Adobo" })).toBeInTheDocument();
  expect(screen.getByLabelText("Product name")).toHaveValue("Adobo");
  fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
  await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());

  fireEvent.click(editButtons[1]);
  expect(screen.getByRole("dialog", { name: "Edit Sinigang" })).toBeInTheDocument();
  expect(screen.getByLabelText("Product name")).toHaveValue("Sinigang");
  expect(screen.getByLabelText("Price in pesos")).toHaveValue("280.00");
  fireEvent.click(screen.getByRole("button", { name: "Save product" }));

  await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(`/api/catalog/products/${productB.id}`, expect.objectContaining({ method: "PUT" })));
  const request = fetchMock.mock.calls.find(([input, init]) => String(input) === `/api/catalog/products/${productB.id}` && init?.method === "PUT");
  expect(JSON.parse(String(request?.[1]?.body))).toMatchObject({ name: "Sinigang", priceCentavos: 28000, position: 2 });
});

it("retries category loading in place after a bootstrap failure", async () => {
  let categoryRequests = 0;
  fetchMock.mockImplementation((input) => {
    const url = String(input);
    if (url.includes("/api/catalog/categories")) {
      categoryRequests += 1;
      return categoryRequests === 1
        ? json({}, 503)
        : json({ items: [category], page: 0, size: 100, totalElements: 1, totalPages: 1 });
    }
    if (url.includes("/api/catalog/products?")) return json({ items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 });
    throw new Error(`Unexpected request: GET ${url}`);
  });

  render(<CatalogAdmin />);
  expect(await screen.findByRole("alert")).toHaveTextContent("couldn't load categories");
  fireEvent.click(screen.getByRole("button", { name: "Try again" }));

  expect(await screen.findByRole("button", { name: "Add product" })).toBeInTheDocument();
  expect(categoryRequests).toBe(2);
});

it("warns when more categories exist than the first page shows", async () => {
  fetchMock.mockImplementation((input) => {
    const url = String(input);
    if (url.includes("/api/catalog/categories")) return json({ items: [category], page: 0, size: 100, totalElements: 118, totalPages: 2 });
    if (url.includes("/api/catalog/products?")) return json({ items: [productA], page: 0, size: 100, totalElements: 1, totalPages: 1 });
    throw new Error(`Unexpected request: GET ${url}`);
  });

  render(<CatalogAdmin />);

  expect(await screen.findByText(/Showing the first 1 of 118 categories/)).toBeInTheDocument();
});

it("does not warn when every category fits on the first page", async () => {
  fetchMock.mockImplementation(successfulCatalog);
  render(<CatalogAdmin />);

  await screen.findByRole("button", { name: "Add product" });
  expect(screen.queryByText(/Showing the first/)).not.toBeInTheDocument();
});
