import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { TablesWorkspace } from "./TablesWorkspace";

vi.mock("next/navigation", async () => (await import("../../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();

function table(label: string, id: string, active = true) {
  return { id, label, active, tokenIssuedAt: "2026-11-23T01:00:00Z", tokenExpiresAt: null, createdAt: "2026-11-23T01:00:00Z" };
}

const TABLES = [
  table("Table 01", "11111111-1111-4111-8111-111111111111"),
  table("Table 02", "22222222-2222-4222-8222-222222222222"),
  table("Table 03", "33333333-3333-4333-8333-333333333333"),
];

const KITCHEN_ORDER = {
  id: "99999999-9999-4999-8999-999999999999",
  orderNumber: "20261123-0001",
  tableNumber: "Table 02",
  status: "PREPARING",
  version: 1,
  totalCentavos: 25050,
  currency: "PHP",
  releasedAt: "2026-11-23T01:00:00Z",
  statusChangedAt: "2026-11-23T01:05:00Z",
  items: [{ name: "Adobo", quantity: 1, note: null, modifiers: [] }],
};

const json = (body: unknown, status = 200) =>
  Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const svg = () =>
  Promise.resolve(new Response("<svg xmlns='http://www.w3.org/2000/svg'></svg>", { headers: { "content-type": "image/svg+xml" } }));

interface RouteOverrides {
  tables?: () => Promise<Response>;
  kitchen?: () => Promise<Response>;
  qr?: () => Promise<Response>;
}

function routeFetch(overrides: RouteOverrides = {}) {
  fetchMock.mockImplementation((input) => {
    const url = String(input);
    if (url.startsWith("/api/tables/list")) {
      return (overrides.tables ?? (() => json({ items: TABLES, page: 0, size: 100, totalElements: 3, totalPages: 1 })))();
    }
    if (url === "/api/kitchen/orders") {
      return (overrides.kitchen ?? (() => json({ orders: [KITCHEN_ORDER], truncated: false })))();
    }
    if (url.endsWith("/qr.svg")) return (overrides.qr ?? svg)();
    return json({ title: "unexpected" }, 500);
  });
}

function card(label: string) {
  return screen.getByRole("article", { name: label });
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  URL.createObjectURL = vi.fn(() => "blob:qr-preview");
  URL.revokeObjectURL = vi.fn();
  window.print = vi.fn();
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("TablesWorkspace", () => {
  it("shows every table with the state the floor is in and spells each state out", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);

    expect(await screen.findByRole("article", { name: "Table 01" })).toBeInTheDocument();
    expect(within(card("Table 01")).getByText("Available")).toBeInTheDocument();
    expect(within(card("Table 02")).getByText("Occupied")).toBeInTheDocument();
    expect(within(card("Table 03")).getByText("Available")).toBeInTheDocument();
    expect(screen.getByText("Restaurant open")).toBeInTheDocument();
    const summary = screen.getByLabelText("Table summary");
    expect(within(summary).getByLabelText("3 tables")).toBeInTheDocument();
    expect(within(summary).getByLabelText("2 available")).toBeInTheDocument();
    expect(within(summary).getByLabelText("1 occupied")).toBeInTheDocument();
    expect(within(summary).getByLabelText("0 reserved")).toBeInTheDocument();
    expect(screen.queryByRole("switch")).not.toBeInTheDocument();
  });

  it("keeps the first table selected and puts its real QR code in the panel", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);

    expect(await screen.findByRole("heading", { level: 2, name: "Table 01" })).toBeInTheDocument();
    expect(await screen.findByAltText("QR code for Table 01")).toBeInTheDocument();
    expect(within(card("Table 01")).getByRole("button", { name: "View QR" })).toHaveAttribute("aria-pressed", "true");
    expect(within(card("Table 02")).getByRole("button", { name: "View QR" })).toHaveAttribute("aria-pressed", "false");
    expect(fetchMock).toHaveBeenCalledWith(`/api/tables/${TABLES[0].id}/qr.svg`, expect.objectContaining({ cache: "no-store" }));
  });

  it("moves the panel to the table staff pick and announces the change", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByAltText("QR code for Table 01");

    fireEvent.click(within(card("Table 02")).getByRole("button", { name: "View QR" }));

    expect(await screen.findByAltText("QR code for Table 02")).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 2, name: "Table 02" })).toBeInTheDocument();
    expect(screen.getByText(/Table 02 selected\./)).toBeInTheDocument();
    expect(within(card("Table 02")).getByRole("button", { name: "View QR" })).toHaveAttribute("aria-pressed", "true");
  });

  it("searches by table name and offers a way back when nothing matches", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByAltText("QR code for Table 01");
    const search = screen.getByRole("searchbox", { name: "Search tables" });

    fireEvent.change(search, { target: { value: "03" } });
    expect(screen.getByRole("article", { name: "Table 03" })).toBeInTheDocument();
    expect(screen.queryByRole("article", { name: "Table 01" })).not.toBeInTheDocument();

    fireEvent.change(search, { target: { value: "patio" } });
    expect(screen.getByRole("heading", { name: /No table matches/ })).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Show all tables" }));
    expect(screen.getByRole("article", { name: "Table 01" })).toBeInTheDocument();
    expect(search).toHaveValue("");
  });

  it("keeps the search term when the status filter changes", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByAltText("QR code for Table 01");

    fireEvent.change(screen.getByRole("searchbox", { name: "Search tables" }), { target: { value: "Table" } });
    fireEvent.click(screen.getByRole("button", { name: "Occupied" }));

    expect(screen.getByRole("searchbox", { name: "Search tables" })).toHaveValue("Table");
    expect(screen.getByRole("article", { name: "Table 02" })).toBeInTheDocument();
    expect(screen.queryByRole("article", { name: "Table 01" })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Occupied" })).toHaveAttribute("aria-pressed", "true");
  });

  it("says plainly that no table is reserved instead of showing an empty grid", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByAltText("QR code for Table 01");

    fireEvent.click(screen.getByRole("button", { name: "Reserved" }));

    expect(screen.getByRole("heading", { name: "No table is reserved" })).toBeInTheDocument();
  });

  it("reports a failed table list with a retry and never replaces it with an empty floor", async () => {
    let attempt = 0;
    routeFetch({
      tables: () => (attempt++ === 0
        ? json({ title: "nope" }, 503)
        : json({ items: TABLES, page: 0, size: 100, totalElements: 3, totalPages: 1 })),
    });
    render(<TablesWorkspace restaurant="Casa Verde" />);

    expect(await screen.findByRole("alert")).toHaveTextContent("Tables could not load");
    expect(screen.queryByText("No tables yet")).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByRole("article", { name: "Table 01" })).toBeInTheDocument();
  });

  it("still lists tables when live occupancy is unavailable, and says so", async () => {
    routeFetch({ kitchen: () => json({ title: "nope" }, 503) });
    render(<TablesWorkspace restaurant="Casa Verde" />);

    expect(await screen.findByRole("article", { name: "Table 02" })).toBeInTheDocument();
    expect(within(card("Table 02")).getByText("Available")).toBeInTheDocument();
    expect(screen.getByText(/Live occupancy is unavailable/)).toBeInTheDocument();
  });

  it("shows a retry instead of a broken QR, and keeps the table selected", async () => {
    let attempt = 0;
    routeFetch({ qr: () => (attempt++ === 0 ? json({ title: "nope" }, 503) : svg()) });
    render(<TablesWorkspace restaurant="Casa Verde" />);

    const panel = await screen.findByRole("complementary");
    expect(await within(panel).findByRole("alert")).toHaveTextContent("prepare this QR code");
    expect(within(panel).getByText(/Table 01 is still selected/)).toBeInTheDocument();
    expect(within(panel).queryByRole("img")).not.toBeInTheDocument();
    expect(within(panel).getByRole("button", { name: "Print QR" })).toBeDisabled();

    fireEvent.click(within(panel).getByRole("button", { name: "Try again" }));

    expect(await screen.findByAltText("QR code for Table 01")).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 2, name: "Table 01" })).toBeInTheDocument();
  });

  it("adds a table and selects it so its QR code is ready to print", async () => {
    const created = table("Table 04", "44444444-4444-4444-8444-444444444444");
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByAltText("QR code for Table 01");

    fireEvent.click(screen.getByRole("button", { name: "Add table" }));
    fireEvent.change(screen.getByLabelText(/Table name/), { target: { value: "Table 04" } });
    fetchMock.mockImplementationOnce(() => json(created, 201));
    fireEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Add table" }));

    expect(await screen.findByText(/Table 04 added/)).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 2, name: "Table 04" })).toBeInTheDocument();
    const request = fetchMock.mock.calls.find(([input]) => String(input) === "/api/tables/create");
    expect(JSON.parse(String(request?.[1]?.body))).toEqual({ label: "Table 04" });
  });

  it("warns before replacing a printed QR code and only then regenerates it", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByAltText("QR code for Table 01");

    fireEvent.click(within(card("Table 02")).getByLabelText("More actions for Table 02"));
    fireEvent.click(within(card("Table 02")).getByRole("button", { name: "Regenerate QR code" }));

    const dialog = screen.getByRole("dialog");
    expect(dialog).toHaveTextContent("stops working immediately");
    expect(fetchMock).not.toHaveBeenCalledWith(expect.stringContaining("regenerate-token"), expect.anything());

    fetchMock.mockImplementationOnce(() => json({ ...TABLES[1], tokenIssuedAt: "2026-11-24T01:00:00Z" }));
    fireEvent.click(within(dialog).getByRole("button", { name: "Regenerate QR code" }));

    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(screen.getByText(/Table 02 has a new QR code/)).toBeInTheDocument();
  });

  it("keeps taking a table out of service behind a confirmation", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByAltText("QR code for Table 01");

    fireEvent.click(within(card("Table 03")).getByLabelText("More actions for Table 03"));
    fireEvent.click(within(card("Table 03")).getByRole("button", { name: "Take out of service" }));
    fetchMock.mockImplementationOnce(() => json({ ...TABLES[2], active: false }));
    fireEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Take out of service" }));

    expect(await screen.findByText(/Table 03 is out of service/)).toBeInTheDocument();
    expect(within(card("Table 03")).getByText("Out of service")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Out of service" })).toBeInTheDocument();
  });

  it("builds a print sheet for every table in service, with the restaurant and table names on it", async () => {
    routeFetch();
    render(<TablesWorkspace restaurant="Casa Verde" />);
    await screen.findByAltText("QR code for Table 01");

    fireEvent.click(screen.getByRole("button", { name: "Print QR codes" }));

    const sheet = await screen.findByRole("region", { name: /Print preview for 3 tables/ });
    expect(within(sheet).getAllByText("Casa Verde")).toHaveLength(3);
    expect(within(sheet).getByText("Table 02")).toBeInTheDocument();
    expect(within(sheet).getAllByText("Scan to see the menu and order from your seat.")).toHaveLength(3);
    await waitFor(() => expect(window.print).toHaveBeenCalled());

    fireEvent.click(within(sheet).getByRole("button", { name: "Close print view" }));
    await waitFor(() => expect(screen.queryByRole("region", { name: /Print preview/ })).not.toBeInTheDocument());
  });

  it("invites the first table when the floor is empty", async () => {
    routeFetch({ tables: () => json({ items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }) });
    render(<TablesWorkspace restaurant="Casa Verde" />);

    expect(await screen.findByText("No tables yet")).toBeInTheDocument();
    expect(screen.getByText("No table in service")).toBeInTheDocument();
    expect(screen.queryByRole("complementary")).not.toBeInTheDocument();
  });
});
