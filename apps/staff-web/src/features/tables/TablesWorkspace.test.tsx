import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { TablesWorkspace } from "./TablesWorkspace";

vi.mock("next/navigation", async () => (await import("../../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();
const TABLE_1 = "11111111-1111-4111-8111-111111111111";
const TABLE_2 = "22222222-2222-4222-8222-222222222222";
const CHAIR_1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1";
const CHAIR_2 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa2";
const CHAIR_3 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa3";
const CHAIR_4 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa4";

function chair(label: string, id: string, displayOrder: number, orderingEnabled = true) {
  return {
    id,
    label,
    displayOrder,
    orderingEnabled,
    internalNote: null,
    archived: false,
    tokenIssuedAt: "2026-11-27T01:00:00Z",
    tokenExpiresAt: null,
    createdAt: "2026-11-27T01:00:00Z",
  };
}

const chairs = [
  chair("Chair 01", CHAIR_1, 0),
  chair("Chair 02", CHAIR_2, 1),
  chair("Chair 03", CHAIR_3, 2),
  chair("Chair 04", CHAIR_4, 3),
];

function table(label: string, id: string, tableChairs = chairs, active = true) {
  return {
    id,
    label,
    active,
    tokenIssuedAt: tableChairs[0]?.tokenIssuedAt ?? "2026-11-27T01:00:00Z",
    tokenExpiresAt: null,
    createdAt: "2026-11-27T01:00:00Z",
    chairCount: tableChairs.length,
    enabledChairCount: tableChairs.filter((item) => item.orderingEnabled).length,
    chairs: tableChairs,
  };
}

const TABLES = [table("Table 01", TABLE_1), table("Table 02", TABLE_2, [chair("Chair 01", "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1", 0)])];
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const svg = () => Promise.resolve(new Response("<svg xmlns='http://www.w3.org/2000/svg'></svg>", { headers: { "content-type": "image/svg+xml" } }));

function routeFetch() {
  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    if (url.startsWith("/api/tables/list")) return json({ items: TABLES, page: 0, size: 100, totalElements: 2, totalPages: 1 });
    if (url === "/api/kitchen/orders") return json({ orders: [], truncated: false });
    if (url.endsWith("/qr.svg")) return svg();
    if (url.endsWith("/ordering-link")) return json({ url: "https://order.quickdish.test/t/opaque-chair-token" });
    if (url === "/api/tables/create" && init?.method === "POST") {
      const body = JSON.parse(String(init.body)) as { label: string; chairLabels: string[] };
      return json(table(body.label, "33333333-3333-4333-8333-333333333333", body.chairLabels.map((label, index) => chair(label, `cccccccc-cccc-4ccc-8ccc-ccccccccccc${index}`, index))), 201);
    }
    if (url.includes("/chairs/reorder")) return json([...chairs].reverse().map((item, index) => ({ ...item, displayOrder: index })));
    if (url.endsWith("/chairs/archive")) return json(chairs.slice(0, 2));
    if (url === `/api/tables/${TABLE_1}` && init?.method === "PATCH") return json(table("Table 01", TABLE_1, chairs.slice(0, 2)));
    if (url.includes(`/chairs/${CHAIR_1}`) && init?.method === "PATCH") return json({ ...chairs[0], orderingEnabled: false });
    return json({ title: "unexpected" }, 500);
  });
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  URL.createObjectURL = vi.fn(() => "blob:chair-qr");
  URL.revokeObjectURL = vi.fn();
  window.print = vi.fn();
  Object.assign(navigator, { clipboard: { writeText: vi.fn().mockResolvedValue(undefined) } });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("TablesWorkspace chair management", () => {
  it("shows chair totals on table cards and an accessible selected-table chair workspace", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);

    const card = await screen.findByRole("article", { name: "Table 01" });
    expect(within(card).getByText("4 chairs · 4 enabled")).toBeInTheDocument();
    expect(within(card).getByRole("button", { name: "Select Table 01" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 2, name: "Table 01" })).toBeInTheDocument();
    expect(screen.getByText("Manage chairs and ordering QR codes.")).toBeInTheDocument();
    const map = screen.getByRole("group", { name: "Chair map for Table 01" });
    expect(within(map).getAllByRole("button", { name: /Chair 0[1-4]/ })).toHaveLength(4);
    expect(screen.getByRole("list", { name: "Chairs at Table 01" })).toBeInTheDocument();
    expect(screen.queryByText(/Showing the first/)).not.toBeInTheDocument();
  });

  it("warns when more tables exist than the first page shows", async () => {
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.startsWith("/api/tables/list")) return json({ items: TABLES, page: 0, size: 100, totalElements: 130, totalPages: 2 });
      if (url === "/api/kitchen/orders") return json({ orders: [], truncated: false });
      return json({ title: "unexpected" }, 500);
    });
    render(<TablesWorkspace restaurant="Casa Verde" />);

    await screen.findByRole("article", { name: "Table 01" });
    expect(screen.getByText(/Showing the first 2 of 130 tables/)).toBeInTheDocument();
  });

  it("selects an individual chair and opens only that chair QR", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByRole("heading", { level: 2, name: "Table 01" });

    fireEvent.click(screen.getByRole("button", { name: "View QR for Chair 03" }));

    expect(await screen.findByRole("heading", { name: "Table 01 · Chair 03" })).toBeInTheDocument();
    expect(await screen.findByAltText("QR code for Table 01 · Chair 03")).toBeInTheDocument();
    expect(fetchMock).toHaveBeenCalledWith(`/api/tables/${TABLE_1}/chairs/${CHAIR_3}/qr.svg`, expect.objectContaining({ cache: "no-store" }));
  });

  it("previews and edits four default chair labels before atomic table creation", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByRole("article", { name: "Table 01" });

    fireEvent.click(screen.getByRole("button", { name: "Add table" }));
    const dialog = screen.getByRole("dialog");
    expect(within(dialog).getByLabelText("Number of chairs")).toHaveValue(4);
    expect(within(dialog).getByText("Each chair will receive its own ordering QR code.")).toBeInTheDocument();
    expect(within(dialog).getByDisplayValue("Chair 04")).toBeInTheDocument();
    fireEvent.change(within(dialog).getByLabelText("Table number"), { target: { value: "Patio 03" } });
    fireEvent.change(within(dialog).getByLabelText("Chair 03 label"), { target: { value: "Window Seat" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "Create table and 4 chairs" }));

    await screen.findByText("Patio 03 and 4 chairs created");
    const request = fetchMock.mock.calls.find(([input]) => String(input) === "/api/tables/create");
    expect(JSON.parse(String(request?.[1]?.body))).toEqual({
      label: "Patio 03",
      chairLabels: ["Chair 01", "Chair 02", "Window Seat", "Chair 04"],
    });
  });

  it("prints one readable card per chair with both table and chair labels", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByRole("article", { name: "Table 01" });

    fireEvent.click(screen.getByRole("button", { name: "Print all QR codes" }));

    const sheet = await screen.findByRole("region", { name: "Print preview for 4 chairs" });
    expect(within(sheet).getAllByText("Table 01")).toHaveLength(4);
    expect(within(sheet).getByText("Chair 03")).toBeInTheDocument();
    expect(within(sheet).getAllByText("Scan to order from this seat.")).toHaveLength(4);
  });

  it("disables only the selected chair after confirmation", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByAltText("QR code for Table 01 · Chair 01");

    fireEvent.click(screen.getByLabelText("More actions for Chair 01"));
    fireEvent.click(screen.getByRole("button", { name: "Disable ordering" }));
    fireEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Disable chair" }));

    expect(await screen.findByText("Chair 01 ordering disabled")).toBeInTheDocument();
    expect(within(screen.getByRole("article", { name: "Table 01" })).getByText(/3 enabled/)).toBeInTheDocument();
    expect(screen.getAllByText("Ordering enabled").length).toBeGreaterThan(0);
  });

  it("requires explicit chair selection before reducing table capacity", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    const card = await screen.findByRole("article", { name: "Table 01" });

    fireEvent.click(within(card).getByLabelText("More actions for Table 01"));
    fireEvent.click(within(card).getByRole("button", { name: "Edit table" }));
    const dialog = screen.getByRole("dialog");
    fireEvent.click(within(dialog).getByRole("button", { name: "Remove one chair" }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Remove one chair" }));
    expect(within(dialog).getByText("Choose which chairs to keep")).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole("button", { name: "Save table" }));
    expect(within(dialog).getByRole("alert")).toHaveTextContent("Choose exactly 2 chairs to keep");
    expect(fetchMock.mock.calls.some(([input]) => String(input).endsWith("/chairs/archive"))).toBe(false);

    fireEvent.click(within(dialog).getByLabelText("Chair 01", { exact: true }));
    fireEvent.click(within(dialog).getByLabelText("Chair 02", { exact: true }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Save table" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(
      `/api/tables/${TABLE_1}/chairs/archive`,
      expect.objectContaining({ method: "POST", body: JSON.stringify({ chairIds: [CHAIR_3, CHAIR_4] }) }),
    ));
  });

  it("offers keyboard-accessible chair reordering and saves the complete order", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByRole("list", { name: "Chairs at Table 01" });

    fireEvent.click(screen.getByRole("button", { name: "Move Chair 01 down" }));
    fireEvent.click(screen.getByRole("button", { name: "Save layout" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(
      `/api/tables/${TABLE_1}/chairs/reorder`,
      expect.objectContaining({ method: "POST", body: JSON.stringify({ chairIds: [CHAIR_2, CHAIR_1, CHAIR_3, CHAIR_4] }) }),
    ));
  });
});
