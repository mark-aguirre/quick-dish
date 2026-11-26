import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { ProductTable } from "./ProductTable";
const fetchMock = vi.fn<typeof fetch>();
const product = { id: "44444444-4444-4444-8444-444444444444", categoryId: "11111111-1111-4111-8111-111111111111", name: "Adobo", description: null, priceCentavos: 19950, currency: "PHP", position: 1, available: true, imageId: null, imageUrl: null, modifierGroups: [] };
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });
it("loads products, formats PHP, changes availability, and deletes", async () => {
  fetchMock.mockImplementationOnce(() => json({ items: [product], page: 0, size: 50, totalElements: 1, totalPages: 1 }));
  render(<ProductTable onEdit={vi.fn()} refreshKey={0} />);
  expect(await screen.findByText("₱199.50")).toBeInTheDocument();
  fetchMock.mockImplementationOnce(() => json({ ...product, available: false }));
  fireEvent.click(screen.getByRole("button", { name: "Mark Adobo unavailable" }));
  expect(await screen.findByText("Unavailable")).toBeInTheDocument();
  fetchMock.mockImplementationOnce(() => Promise.resolve(new Response(null, { status: 204 })));
  fireEvent.click(screen.getByRole("button", { name: "Delete Adobo" }));
  await waitFor(() => expect(screen.queryByText("Adobo")).not.toBeInTheDocument());
});
it("shows error, retry, and empty states", async () => {
  fetchMock.mockImplementationOnce(() => json({}, 500));
  render(<ProductTable onEdit={vi.fn()} refreshKey={0} />);
  expect(await screen.findByRole("alert")).toHaveTextContent("couldn't load products");
  fetchMock.mockImplementationOnce(() => json({ items: [], page: 0, size: 50, totalElements: 0, totalPages: 0 }));
  fireEvent.click(screen.getByRole("button", { name: "Try again" }));
  expect(await screen.findByText("No products yet.")).toBeInTheDocument();
});
