import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { KitchenTicket } from "./KitchenTicket";

const fetchMock = vi.fn<typeof fetch>();
const ORDER_ID = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
const BAR = "aaaaaaaa-1111-4111-8111-111111111111";

function line(name: string, stationId: string | null, overrides: Record<string, unknown> = {}) {
  return {
    name,
    quantity: 2,
    note: null,
    cancelledQuantity: 0,
    stationId,
    stationName: stationId === BAR ? "Bar" : null,
    // A line belongs to a station's own board only when it was routed there, which is the snapshot it carries.
    destination: stationId === null ? "KITCHEN_BOARD" : "SEPARATE_BOARD",
    modifiers: [],
    ...overrides,
  };
}

function ticket(overrides: Record<string, unknown> = {}) {
  return {
    id: ORDER_ID,
    orderNumber: "QD-1046",
    tableNumber: "Table 03",
    chairNumber: "Chair 01",
    status: "COMPLETED",
    version: 4,
    totalCentavos: 31000,
    currency: "PHP",
    releasedAt: "2026-11-23T01:00:00Z",
    statusChangedAt: "2026-11-23T01:40:00Z",
    items: [
      line("Sinigang", null, { note: "No onions", modifiers: [{ group: "Spice", name: "Extra hot" }] }),
      line("Iced tea", BAR, { cancelledQuantity: 1 }),
    ],
    ...overrides,
  };
}

function response(body: unknown, status = 200) {
  return Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
}

function serve(order: unknown) {
  fetchMock.mockImplementation((input) => String(input).includes("/stations")
    ? response({ stations: [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }] })
    : response(order));
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("print", vi.fn());
  window.localStorage.clear();
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  window.localStorage.clear();
});

it("prints a completed order with its table, time, items, modifiers and notes, and no money", async () => {
  serve(ticket());

  render(<KitchenTicket orderId={ORDER_ID} station="all" paper="80mm" autoPrint={false} restaurantLabel="lola-rosas" />);

  expect(await screen.findByTestId("kitchen-ticket-order")).toHaveTextContent("QD-1046");
  expect(screen.getByText("Table 03 · Chair 01")).toBeInTheDocument();
  expect(screen.getByText("Sinigang")).toBeInTheDocument();
  expect(screen.getByText("Spice: Extra hot")).toBeInTheDocument();
  expect(screen.getByText("Note: No onions")).toBeInTheDocument();
  expect(screen.getByText("CANCELLED ×1")).toBeInTheDocument();
  expect(screen.getByText("Received")).toBeInTheDocument();
  expect(screen.getByText("Printed")).toBeInTheDocument();
  // A kitchen ticket carries no price, no total and no currency.
  expect(document.body.textContent).not.toMatch(/₱|PHP|310/);
});

it("writes the @page rule for each paper size", async () => {
  for (const [paper, rule] of [["58mm", "58mm auto"], ["80mm", "80mm auto"], ["a4", "A4"]] as const) {
    serve(ticket());
    const view = render(<KitchenTicket orderId={ORDER_ID} station="all" paper={paper} autoPrint={false} restaurantLabel="lola-rosas" />);
    expect(await screen.findByTestId("kitchen-ticket")).toBeInTheDocument();
    expect(document.querySelector("style")?.textContent).toContain(`size: ${rule}`);
    view.unmount();
  }
});

it("filters the lines to one station and says so, and ignores a station this restaurant lacks", async () => {
  serve(ticket());
  const view = render(<KitchenTicket orderId={ORDER_ID} station={BAR} paper="80mm" autoPrint={false} restaurantLabel="lola-rosas" />);

  expect(await screen.findByTestId("kitchen-ticket-filter")).toHaveTextContent("Bar lines only");
  expect(screen.getByText("Iced tea")).toBeInTheDocument();
  expect(screen.queryByText("Sinigang")).not.toBeInTheDocument();
  view.unmount();

  serve(ticket());
  render(<KitchenTicket orderId={ORDER_ID} station="dddddddd-4444-4444-8444-444444444444" paper="80mm" autoPrint={false} restaurantLabel="lola-rosas" />);
  expect(await screen.findByText("Sinigang")).toBeInTheDocument();
  expect(screen.getByText("Iced tea")).toBeInTheDocument();
  expect(screen.queryByTestId("kitchen-ticket-filter")).not.toBeInTheDocument();
});

it("says No lines for this board when the order has none, and still names the order", async () => {
  serve(ticket({ items: [line("Sinigang", null)] }));

  render(<KitchenTicket orderId={ORDER_ID} station={BAR} paper="80mm" autoPrint={false} restaurantLabel="lola-rosas" />);

  expect(await screen.findByText("No lines for this board.")).toBeInTheDocument();
  expect(screen.getByTestId("kitchen-ticket-order")).toHaveTextContent("QD-1046");
});

it("marks the first visit a new ticket and every later one a reprint, and auto-prints on request", async () => {
  serve(ticket());
  const first = render(<KitchenTicket orderId={ORDER_ID} station="all" paper="80mm" autoPrint restaurantLabel="lola-rosas" />);

  expect(await screen.findByTestId("kitchen-ticket-banner")).toHaveTextContent("NEW TICKET");
  expect(window.print).toHaveBeenCalledOnce();
  first.unmount();

  serve(ticket());
  render(<KitchenTicket orderId={ORDER_ID} station="all" paper="80mm" autoPrint={false} restaurantLabel="lola-rosas" />);
  expect(await screen.findByTestId("kitchen-ticket-banner")).toHaveTextContent("REPRINT");
  expect(window.print).toHaveBeenCalledOnce();
});

it("says a 404 ticket is gone, and offers a retry that reloads after a server failure", async () => {
  fetchMock.mockImplementation((input) => String(input).includes("/stations")
    ? response({ stations: [] })
    : response({ title: "Not found" }, 404));
  const gone = render(<KitchenTicket orderId={ORDER_ID} station="all" paper="80mm" autoPrint={false} restaurantLabel="lola-rosas" />);

  expect(await screen.findByRole("alert")).toHaveTextContent("This ticket is no longer available");
  expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
  gone.unmount();

  fetchMock.mockImplementation((input) => String(input).includes("/stations")
    ? response({ stations: [] })
    : response({ title: "Unavailable" }, 503));
  render(<KitchenTicket orderId={ORDER_ID} station="all" paper="80mm" autoPrint={false} restaurantLabel="lola-rosas" />);

  expect(await screen.findByRole("alert")).toHaveTextContent("This ticket could not be loaded");
  serve(ticket());
  fireEvent.click(screen.getByRole("button", { name: "Retry" }));
  expect(await screen.findByTestId("kitchen-ticket-order")).toHaveTextContent("QD-1046");
});

it("keeps the console shell out of the printed sheet", () => {
  const stylesheet = readFileSync(resolve(process.cwd(), "src/styles/kitchen-ticket.css"), "utf8");
  const printRules = stylesheet.slice(stylesheet.indexOf("@media print"));

  for (const shellClass of [".qs-chrome", ".qs-skip", ".qs-sidebar-note", ".qs-shell-actions"]) {
    expect(printRules).toContain(shellClass);
  }
  expect(printRules).toContain("display: none");
});
