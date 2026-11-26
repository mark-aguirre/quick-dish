import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CategoryManager } from "./CategoryManager";
const fetchMock = vi.fn<typeof fetch>();
const category = { id: "11111111-1111-4111-8111-111111111111", name: "Mains", position: 1, available: true };
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });
describe("CategoryManager", () => {
  it("shows loading, empty, error and retry states", async () => {
    let resolve!: (value: Response) => void;
    fetchMock.mockReturnValueOnce(new Promise((done) => (resolve = done)));
    render(<CategoryManager />);
    expect(screen.getByRole("status")).toHaveTextContent("Loading categories");
    resolve(new Response("bad", { status: 503 }));
    expect(await screen.findByRole("alert")).toHaveTextContent("couldn't load categories");
    fetchMock.mockImplementationOnce(() => json({ items: [], page: 0, size: 50, totalElements: 0, totalPages: 0 }));
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("No categories yet.")).toBeInTheDocument();
  });
  it("creates, edits and deletes categories", async () => {
    fetchMock.mockImplementationOnce(() => json({ items: [category], page: 0, size: 50, totalElements: 1, totalPages: 1 }));
    render(<CategoryManager />);
    expect(await screen.findByText("Mains")).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("Category name"), { target: { value: "Drinks" } });
    fireEvent.change(screen.getByLabelText("Category position"), { target: { value: "2" } });
    fetchMock.mockImplementationOnce(() => json({ ...category, id: "22222222-2222-4222-8222-222222222222", name: "Drinks", position: 2 }, 201));
    fireEvent.click(screen.getByRole("button", { name: "Add category" }));
    expect(await screen.findByText("Drinks")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Edit Mains" }));
    fireEvent.change(screen.getByLabelText("Category name"), { target: { value: "Main dishes" } });
    fetchMock.mockImplementationOnce(() => json({ ...category, name: "Main dishes" }));
    fireEvent.click(screen.getByRole("button", { name: "Save category" }));
    expect(await screen.findByText("Main dishes")).toBeInTheDocument();
    fetchMock.mockImplementationOnce(() => Promise.resolve(new Response(null, { status: 204 })));
    fireEvent.click(screen.getByRole("button", { name: "Delete Main dishes" }));
    await waitFor(() => expect(screen.queryByText("Main dishes")).not.toBeInTheDocument());
  });
});
