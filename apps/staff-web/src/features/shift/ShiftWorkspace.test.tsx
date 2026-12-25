import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { StaffRole } from "../../lib/staff-access";
import { ShiftWorkspace } from "./ShiftWorkspace";
import { REGISTER_ID, SECOND_REGISTER_ID, SHIFT_ID, closedShift, currentShift, register, registerRead, zRead } from "./shift-fixtures";

const fetchMock = vi.fn<typeof fetch>();
const REQUEST_KEY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const noContent = () => Promise.resolve(new Response(null, { status: 204 }));
const problem = (code: string, status = 409) =>
  Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Refused", status }), { status, headers: { "content-type": "application/problem+json" } }));

const page = (items: unknown[]) => ({ items, page: 0, size: 10, totalElements: items.length, totalPages: 1 });

interface Routes {
  /** The answer to `GET /api/shifts/current`: an open drawer, or 204 when none is open. */
  open?: boolean;
  shifts?: unknown[];
  zReads?: unknown[];
  /** The restaurant's drawers, which the chooser at the top of the screen is drawn from. */
  registers?: unknown[];
}

function routeShifts({ open = true, shifts = [closedShift()], zReads = [zRead()], registers }: Routes = {}) {
  // The drawer list has to agree with the open shift: the day panel counts every register still trading, so a
  // register that still names an open shift would block a Z-read in a case that opened no shift at all.
  const drawers = registers ?? [register(open ? {} : { openShiftId: null })];
  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    const method = init?.method ?? "GET";
    // The screen reads the restaurant's drawers before anything else, then asks for the chosen one's open shift.
    if (url === "/api/shifts/registers" && method === "GET") return json({ items: drawers });
    if (url.startsWith("/api/shifts/current")) return open ? json(currentShift()) : noContent();
    if (url.startsWith("/api/shifts?") && method === "GET") return json(page(shifts));
    if (url.startsWith("/api/z-reads?") && method === "GET") return json(page(zReads));
    if (url.endsWith("/x-reads") && method === "POST") return json(registerRead());
    if (url.endsWith("/variance-approval") && method === "POST") return json(closedShift({ varianceApproved: true }));
    if (url === "/api/shifts" && method === "POST") return json(currentShift());
    if (url === "/api/z-reads" && method === "POST") return json(zRead());
    return json({ title: "unexpected" }, 500);
  });
}

async function openWorkspace(roles: StaffRole[] = ["MANAGER"], routes: Routes = {}) {
  routeShifts(routes);
  render(<ShiftWorkspace roles={roles} />);
  // The panel names the drawer it is showing once a shift is open on one, and is just "This shift" when none is.
  await screen.findByRole("heading", { name: /^This shift/, level: 2 });
}

function callsTo(path: string, method = "POST") {
  return fetchMock.mock.calls.filter(([input, init]) => String(input) === path && (init?.method ?? "GET") === method);
}

/** Makes one path answer a refusal, leaving every other route the workspace reads answering as it did. */
function refuse(path: string, code: string, method = "POST") {
  const answered = fetchMock.getMockImplementation()!;
  fetchMock.mockImplementation((input, init) =>
    String(input) === path && (init?.method ?? "GET") === method ? problem(code) : answered(input, init));
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => REQUEST_KEY) });
  // 22:00 in Manila: the trading day has started, so the Z-read card can default to today. Only the clock is
  // faked; the screen starts its own read on a real timer.
  vi.useFakeTimers({ toFake: ["Date"], now: new Date("2026-03-23T14:00:00Z") });
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); vi.useRealTimers(); });

describe("the shift screen", () => {
  it("shows the open drawer without ever stating what it should hold", async () => {
    await openWorkspace(["CASHIER"]);

    // Whose drawer this is: with several registers trading, a count means nothing without the name on it.
    expect(screen.getByRole("heading", { name: "This shift · Main register", level: 2 })).toBeInTheDocument();
    // One drawer needs no chooser: a restaurant with a single register sees the screen it always saw.
    expect(screen.queryByTestId("shift-register-chooser")).not.toBeInTheDocument();
    const drawer = screen.getByTestId("shift-live-drawer");
    expect(drawer).toHaveTextContent("Opening float");
    expect(drawer).toHaveTextContent("₱2,000.00");
    expect(drawer).toHaveTextContent("Cash sales (4)");
    expect(drawer).toHaveTextContent("Money out");
    // The blind count: the open panel carries no expected total and no variance at all.
    expect(drawer).not.toHaveTextContent("Expected");
    expect(screen.getByTestId("shift-open-since")).toHaveTextContent("Dina Santos");
    expect(screen.getByTestId("shift-movements")).toHaveTextContent("Bank deposit");
    expect(screen.getByTestId("shift-movements")).toHaveTextContent("approved by Cris Lim");
  });

  it("offers to open a drawer when none is open, and nothing else", async () => {
    await openWorkspace(["CASHIER"], { open: false });

    expect(screen.getByTestId("shift-none-open")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Open a shift" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Count and close" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Take X-read" })).not.toBeInTheDocument();
  });

  /**
   * A restaurant provisioned after registers existed has named no drawer, and `V41` only backfilled the ones that
   * existed then. The contract says an open that names no register means the restaurant's single live one, which
   * the server creates when it has none, so the dialog must ask for the float alone rather than treating an empty
   * list as every drawer being busy.
   */
  it("opens the first drawer of a restaurant that has never named one, naming no register", async () => {
    await openWorkspace(["CASHIER"], { open: false, registers: [] });
    fireEvent.click(screen.getByRole("button", { name: "Open a shift" }));

    expect(screen.queryByTestId("open-shift-no-register")).not.toBeInTheDocument();
    expect(screen.queryByTestId("open-shift-register")).not.toBeInTheDocument();
    // The hint lives inside the label, so the label's text is more than its name.
    const float = screen.getByLabelText(/Opening float/);
    expect(float).toBeEnabled();

    fireEvent.change(float, { target: { value: "2000" } });
    fireEvent.click(screen.getByRole("button", { name: "Open shift" }));

    await waitFor(() => expect(callsTo("/api/shifts")).toHaveLength(1));
    expect(JSON.parse(String(callsTo("/api/shifts")[0]![1]!.body)))
      .toEqual({ clientRequestId: REQUEST_KEY, registerId: null, openingFloatCentavos: 200_000 });
  });

  it("keeps the business day panel out of a cashier's screen", async () => {
    await openWorkspace(["CASHIER"]);

    expect(screen.queryByTestId("shift-business-day")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Take Z-read" })).not.toBeInTheDocument();
    expect(fetchMock.mock.calls.some(([input]) => String(input).startsWith("/api/z-reads"))).toBe(false);
  });

  it("gives a manager the business day panel, and says which date a read will lock", async () => {
    await openWorkspace(["MANAGER"]);

    expect(screen.getByTestId("shift-business-day")).toBeInTheDocument();
    expect(screen.getByLabelText(/Business date this read closes/)).toHaveValue("2026-03-23");
    expect(screen.getByText("This will lock Mar 23, 2026.")).toBeInTheDocument();
    expect(screen.getByTestId("shift-z-reads")).toHaveTextContent("Z 1");
    // A shift is still open, so the day cannot be closed yet and the screen says so.
    expect(screen.getByTestId("shift-day-blocked")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Take Z-read" })).toBeDisabled();
  });

  it("takes the Z-read once the drawer is closed, naming the date it locks", async () => {
    await openWorkspace(["MANAGER"], { open: false });

    fireEvent.click(screen.getByRole("button", { name: "Take Z-read" }));

    await waitFor(() => expect(callsTo("/api/z-reads")).toHaveLength(1));
    expect(JSON.parse(String(callsTo("/api/z-reads")[0]![1]!.body))).toEqual({ clientRequestId: REQUEST_KEY, businessDate: "2026-03-23" });
    expect(await screen.findByTestId("register-read-kind")).toHaveTextContent("Z-READ");
    expect(screen.getByRole("status")).toHaveTextContent("Z-read 1 closed");
  });

  it("explains a day that is already closed instead of numbering a second read", async () => {
    await openWorkspace(["MANAGER"], { open: false });
    // Refused by path rather than by call order: the screen reads its drawers as well as its shifts, so "the
    // next request" is no longer the same thing as "the read".
    refuse("/api/z-reads", "business-day-locked");

    fireEvent.click(screen.getByRole("button", { name: "Take Z-read" }));

    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent("That business day is already closed."));
  });

  it("takes an X-read of the open drawer and shows the document it answered", async () => {
    await openWorkspace(["CASHIER"]);

    fireEvent.click(screen.getByRole("button", { name: "Take X-read" }));

    expect(await screen.findByTestId("register-read-kind")).toHaveTextContent("X-READ");
    expect(callsTo(`/api/shifts/${SHIFT_ID}/x-reads`)).toHaveLength(1);
    expect(screen.getByTestId("register-read-notice")).toBeInTheDocument();
  });

  it("lets a manager approve a recorded variance and shows a cashier who is waiting on one", async () => {
    await openWorkspace(["MANAGER"]);

    fireEvent.click(screen.getByRole("button", { name: "Approve" }));

    await waitFor(() => expect(callsTo(`/api/shifts/${SHIFT_ID}/variance-approval`)).toHaveLength(1));
    expect(screen.getByRole("status")).toHaveTextContent("The variance is approved");

    cleanup();
    await openWorkspace(["CASHIER"]);
    expect(screen.queryByRole("button", { name: "Approve" })).not.toBeInTheDocument();
    expect(screen.getByTestId("shift-history")).toHaveTextContent("Waiting for a manager");
  });

  it("chooses between two drawers and reads the one the cashier picked", async () => {
    await openWorkspace(["CASHIER"], {
      registers: [register(), register({ id: SECOND_REGISTER_ID, name: "Kiosk register", openShiftId: null })],
    });

    const chooser = screen.getByTestId("shift-register-chooser");
    expect([...chooser.querySelectorAll("option")].map((option) => option.textContent)).toEqual(["Main register", "Kiosk register"]);
    // The drawer that is trading is the one the screen lands on, so a cashier joining mid-shift sees their own.
    expect(chooser).toHaveValue(REGISTER_ID);
    await waitFor(() =>
      expect(fetchMock.mock.calls.some(([input]) => String(input) === `/api/shifts/current?registerId=${REGISTER_ID}`)).toBe(true));

    fireEvent.change(chooser, { target: { value: SECOND_REGISTER_ID } });

    await waitFor(() =>
      expect(fetchMock.mock.calls.some(([input]) => String(input) === `/api/shifts/current?registerId=${SECOND_REGISTER_ID}`)).toBe(true));
  });

  it("blocks the day while a second drawer is still trading", async () => {
    await openWorkspace(["MANAGER"], {
      open: false,
      registers: [register({ openShiftId: null }), register({ id: SECOND_REGISTER_ID, name: "Kiosk register" })],
    });

    // Nothing is open on the chosen drawer, but the Z-read is the restaurant's: the other till holds the day.
    expect(screen.getByTestId("shift-day-blocked")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Take Z-read" })).toBeDisabled();
  });
});
