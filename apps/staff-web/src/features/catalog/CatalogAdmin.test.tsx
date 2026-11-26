import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { CatalogAdmin } from "./CatalogAdmin";

const fetchMock = vi.fn<typeof fetch>();
const category = { id: "11111111-1111-4111-8111-111111111111", name: "Mains", position: 1, available: true };
const productA = { id: "44444444-4444-4444-8444-444444444444", categoryId: category.id, name: "Adobo", description: "Soy and vinegar", priceCentavos: 19950, currency: "PHP", position: 1, available: true, imageId: null, imageUrl: null, modifierGroups: [] };
const productB = { id: "55555555-5555-4555-8555-555555555555", categoryId: category.id, name: "Sinigang", description: "Tamarind soup", priceCentavos: 28000, currency: "PHP", position: 2, available: true, imageId: null, imageUrl: null, modifierGroups: [] };
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));

beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

it("loads the selected product draft before submitting an edit", async () => {
  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    if (url.includes("/api/catalog/categories")) return json({ items: [category], page: 0, size: 100, totalElements: 1, totalPages: 1 });
    if (url.includes("/api/catalog/products?")) return json({ items: [productA, productB], page: 0, size: 100, totalElements: 2, totalPages: 1 });
    if (url === `/api/catalog/products/${productB.id}` && init?.method === "PUT") {
      return json({ ...productB, ...JSON.parse(String(init.body)), currency: "PHP", imageUrl: null });
    }
    throw new Error(`Unexpected request: ${init?.method ?? "GET"} ${url}`);
  });

  render(<CatalogAdmin />);
  const editButtons = await screen.findAllByRole("button", { name: "Edit" });
  fireEvent.click(editButtons[0]);
  fireEvent.change(screen.getByLabelText("Product name"), { target: { value: "Unsaved Adobo" } });
  fireEvent.click(editButtons[1]);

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
