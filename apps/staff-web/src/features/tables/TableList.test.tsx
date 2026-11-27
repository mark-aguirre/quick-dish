import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { TableList } from "./TableList";
const fetchMock = vi.fn<typeof fetch>();
const table = { id: "55555555-5555-4555-8555-555555555555", label: "Patio 1", active: true, tokenIssuedAt: "2026-11-23T01:00:00Z", tokenExpiresAt: null, createdAt: "2026-11-23T01:00:00Z" };
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });
describe("TableList", () => {
  it("creates, renames, and changes table active state", async () => {
    fetchMock.mockImplementationOnce(() => json({ items: [table], page: 0, size: 50, totalElements: 1, totalPages: 1 }));
    render(<TableList />);
    expect(await screen.findByText("Patio 1")).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Table list" })).toBeInTheDocument();
    expect(screen.getByText("Active").closest(".qd-status")).toHaveClass("qd-status--success");
    fireEvent.change(screen.getByLabelText("Table label"), { target: { value: "Window 2" } });
    fetchMock.mockImplementationOnce(() => json({ ...table, id: "66666666-6666-4666-8666-666666666666", label: "Window 2" }, 201));
    fireEvent.click(screen.getByRole("button", { name: "Add table" }));
    expect(await screen.findByText("Window 2")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Edit Patio 1" }));
    fireEvent.change(screen.getAllByLabelText("Table label").at(-1)!, { target: { value: "Patio A" } });
    fetchMock.mockImplementationOnce(() => json({ ...table, label: "Patio A" }));
    fireEvent.click(screen.getByRole("button", { name: "Save table" }));
    expect(await screen.findByText("Patio A")).toBeInTheDocument();
    fetchMock.mockImplementationOnce(() => json({ ...table, label: "Patio A", active: false }));
    fireEvent.click(screen.getByRole("button", { name: "Deactivate Patio A" }));
    expect(await screen.findByText("Inactive")).toBeInTheDocument();
  });
  it("loads the selected table label before submitting an edit", async () => {
    const tableB = { ...table, id: "66666666-6666-4666-8666-666666666666", label: "Window 2" };
    fetchMock.mockImplementationOnce(() => json({ items: [table, tableB], page: 0, size: 50, totalElements: 2, totalPages: 1 }));
    render(<TableList />);
    fireEvent.click(await screen.findByRole("button", { name: "Edit Patio 1" }));
    fireEvent.change(screen.getAllByLabelText("Table label").at(-1)!, { target: { value: "Unsaved Patio" } });
    fireEvent.click(screen.getByRole("button", { name: "Edit Window 2" }));

    expect(screen.getAllByLabelText("Table label").at(-1)).toHaveValue("Window 2");
    fetchMock.mockImplementationOnce((_input, init) => json({ ...tableB, ...JSON.parse(String(init?.body)) }));
    fireEvent.click(screen.getByRole("button", { name: "Save table" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(`/api/tables/${tableB.id}`, expect.objectContaining({ method: "PATCH" })));
    const request = fetchMock.mock.calls.at(-1);
    expect(JSON.parse(String(request?.[1]?.body))).toEqual({ label: "Window 2" });
  });
  it("warns that regeneration invalidates the old QR and requires confirmation", async () => {
    fetchMock.mockImplementationOnce(() => json({ items: [table], page: 0, size: 50, totalElements: 1, totalPages: 1 }));
    render(<TableList />);
    fireEvent.click(await screen.findByRole("button", { name: "Regenerate QR for Patio 1" }));
    expect(screen.getByRole("dialog")).toHaveTextContent("old printed QR will stop working");
    fetchMock.mockImplementationOnce(() => json({ ...table, tokenIssuedAt: "2026-11-23T02:00:00Z" }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm regeneration" }));
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
  });
  it("prevents overlapping regeneration requests and retries errors inside the dialog", async () => {
    let resolveRegeneration: ((response: Response) => void) | undefined;
    fetchMock.mockImplementationOnce(() => json({ items: [table], page: 0, size: 50, totalElements: 1, totalPages: 1 }));
    render(<TableList />);
    fireEvent.click(await screen.findByRole("button", { name: "Regenerate QR for Patio 1" }));
    fetchMock.mockImplementationOnce(() => new Promise<Response>((resolve) => { resolveRegeneration = resolve; }));

    const confirm = screen.getByRole("button", { name: "Confirm regeneration" });
    fireEvent.click(confirm);
    fireEvent.click(confirm);

    expect(confirm).toBeDisabled();
    expect(fetchMock).toHaveBeenCalledTimes(2);
    resolveRegeneration?.(new Response(JSON.stringify({ title: "Unavailable" }), { status: 503, headers: { "content-type": "application/json" } }));
    const dialog = screen.getByRole("dialog");
    expect(await within(dialog).findByRole("alert")).toHaveTextContent("couldn't regenerate");
    fetchMock.mockImplementationOnce(() => json({ ...table, tokenIssuedAt: "2026-11-23T02:00:00Z" }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Try regeneration again" }));

    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(screen.getByRole("status")).toHaveTextContent("QR token regenerated");
  });
  it("keeps regeneration locked after dismissing and reopening the dialog", async () => {
    let resolveRegeneration: ((response: Response) => void) | undefined;
    fetchMock.mockImplementationOnce(() => json({ items: [table], page: 0, size: 50, totalElements: 1, totalPages: 1 }));
    render(<TableList />);
    fireEvent.click(await screen.findByRole("button", { name: "Regenerate QR for Patio 1" }));
    fetchMock.mockImplementationOnce(() => new Promise<Response>((resolve) => { resolveRegeneration = resolve; }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm regeneration" }));

    fireEvent.click(screen.getByRole("button", { name: "Keep current QR" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    fireEvent.click(screen.getByRole("button", { name: "Regenerate QR for Patio 1" }));

    const pending = await screen.findByRole("button", { name: "Regenerating…" });
    expect(pending).toBeDisabled();
    fireEvent.click(pending);
    expect(fetchMock).toHaveBeenCalledTimes(2);

    resolveRegeneration?.(await json({ ...table, tokenIssuedAt: "2026-11-23T02:00:00Z" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
  });
  it("shows loading, error, retry, and empty states", async () => {
    fetchMock.mockImplementationOnce(() => json({}, 503));
    render(<TableList />);
    expect(screen.getByRole("status")).toHaveTextContent("Loading tables");
    expect(await screen.findByRole("alert")).toHaveTextContent("couldn't load tables");
    fetchMock.mockImplementationOnce(() => json({ items: [], page: 0, size: 50, totalElements: 0, totalPages: 0 }));
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("No tables yet.")).toBeInTheDocument();
  });
});
