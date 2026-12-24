import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { KitchenBoard } from "./KitchenBoard";
import { resetPrefsCache } from "./kitchen-prefs";
import { COMPLETION_GRACE_MS } from "./useCompletionGracePeriod";

const fetchMock = vi.fn<typeof fetch>();

class Events {
  static instance: Events;
  onopen: (() => void) | null = null;
  onerror: (() => void) | null = null;
  listeners = new Map<string, (event: MessageEvent) => void>();

  constructor(public url: string) {
    Events.instance = this;
  }

  addEventListener(type: string, listener: EventListener) {
    this.listeners.set(type, listener as (event: MessageEvent) => void);
  }

  close() {}

  emit(type: string, data = "{}") {
    this.listeners.get(type)?.(new MessageEvent(type, { data }));
  }
}

const ids = {
  NEW: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10",
  ACCEPTED: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a11",
  PREPARING: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a12",
  READY: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a13",
} as const;

type ActiveStatus = keyof typeof ids;
type TestOrder = ReturnType<typeof order>;

function order(status: ActiveStatus, overrides: Record<string, unknown> = {}) {
  return {
    id: ids[status],
    orderNumber: `20261123-${status}`,
    tableNumber: "Table 7",
    chairNumber: "Chair 01",
    status,
    version: 1,
    totalCentavos: 31000,
    currency: "PHP",
    releasedAt: "2026-11-23T01:00:00Z",
    statusChangedAt: "2026-11-23T01:05:00Z",
    items: [{ name: "Sinigang", quantity: 2, note: "No onions", modifiers: [{ group: "Spice", name: "Extra hot" }] }],
    ...overrides,
  };
}

function board(orders: TestOrder[], truncated = false) {
  return { orders, truncated };
}

/**
 * What a transition answers with once the last of an order's tickets is done: the order's own view, which the
 * board parses and then drops, because COMPLETED is the one status no board carries.
 */
function completedView(from: TestOrder) {
  return { ...from, status: "COMPLETED", version: Number(from.version) + 1 };
}

function response(body: unknown, status = 200) {
  return Promise.resolve(new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json" },
  }));
}

function deferredResponse() {
  let resolve!: (value: Response) => void;
  const promise = new Promise<Response>((done) => { resolve = done; });
  return { promise, resolve: (body: unknown) => resolve(new Response(JSON.stringify(body), { status: 200 })) };
}

/**
 * The board also reads the station list. It is answered outside `fetchMock` so that every board scenario can
 * keep queueing board snapshots by call order, which is what these tests assert on.
 */
let stations: Array<{ id: string; name: string; displayPosition: number; destination?: string }> = [];

beforeEach(() => {
  fetchMock.mockReset();
  stations = [];
  vi.stubGlobal("fetch", ((input: RequestInfo | URL, init?: RequestInit) => (
    String(input instanceof Request ? input.url : input).includes("/api/kitchen/stations")
      ? response({ stations })
      : fetchMock(input as Parameters<typeof fetch>[0], init)
  )) as typeof fetch);
  vi.stubGlobal("EventSource", Events);
  window.localStorage.clear();
  resetPrefsCache();
});

afterEach(() => {
  vi.useRealTimers();
  cleanup();
  vi.unstubAllGlobals();
});

async function inSettings() {
  if (!screen.queryByRole("dialog", { name: "Kitchen settings" })) {
    fireEvent.click(await screen.findByRole("button", { name: "Kitchen settings" }));
  }
  return screen;
}

it("renders the operational kitchen workspace with summary, search, filters, and stage guidance", async () => {
  fetchMock.mockImplementation(() => response(board([
    order("NEW", { orderNumber: "QD-1046", tableNumber: "Table 03" }),
    order("PREPARING", { orderNumber: "QD-1044", tableNumber: "Table 05" }),
    order("READY", { orderNumber: "QD-1041", tableNumber: "Table 01" }),
  ])));

  render(<KitchenBoard />);

  expect(await screen.findByRole("heading", { name: "Your kitchen" })).toBeInTheDocument();
  expect(screen.getByText("Fresh orders. Smooth service.")).toBeInTheDocument();
  expect(await screen.findByRole("searchbox", { name: "Search kitchen orders" }, { timeout: 5_000 })).toHaveAttribute("placeholder", "Search order or table...");
  expect(screen.getByRole("button", { name: "All orders" })).toHaveAttribute("aria-pressed", "true");
  expect(screen.getByRole("heading", { name: "New orders" })).toBeInTheDocument();
  expect(screen.getByRole("heading", { name: "Preparing" })).toBeInTheDocument();
  expect(screen.queryByRole("heading", { name: "Ready to serve" })).not.toBeInTheDocument();
  expect(screen.getByText("Only confirmed, paid orders appear here. New orders arrive automatically.")).toBeInTheDocument();
});

it("filters by order, table, product, and fulfillment without changing kitchen status", async () => {
  fetchMock.mockImplementation(() => response(board([
    order("NEW", { orderNumber: "QD-1046", tableNumber: "Table 03" }),
    order("NEW", {
      id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a90",
      orderNumber: "QD-1045",
      tableNumber: "Takeaway",
      items: [{ name: "Beef Tapa", quantity: 1, note: "Pack sauce separately", modifiers: [] }],
    }),
  ])));

  render(<KitchenBoard />);
  const search = await screen.findByRole("searchbox", { name: "Search kitchen orders" });

  fireEvent.change(search, { target: { value: "beef tapa" } });
  expect(screen.getByText("Order #QD-1045")).toBeInTheDocument();
  expect(screen.queryByText("Order #QD-1046")).not.toBeInTheDocument();

  fireEvent.change(search, { target: { value: "" } });
  fireEvent.click(screen.getByRole("button", { name: "Takeaway" }));
  expect(screen.getByText("Order #QD-1045")).toBeInTheDocument();
  expect(screen.queryByText("Order #QD-1046")).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole("button", { name: "Dine-in" }));
  expect(screen.getByText("Order #QD-1046")).toBeInTheDocument();
  expect(screen.queryByText("Order #QD-1045")).not.toBeInTheDocument();
});

it("renders two columns, complete paid tickets, simplified actions, and truncation", async () => {
  fetchMock.mockImplementation(() => response(board([
    order("NEW"), order("ACCEPTED"), order("PREPARING"), order("READY"),
  ], true)));

  render(<KitchenBoard />);

  expect(await screen.findByRole("heading", { name: "New orders" })).toBeInTheDocument();
  expect(screen.getByRole("heading", { name: "Preparing" })).toBeInTheDocument();
  expect(screen.queryByRole("heading", { name: "Ready to serve" })).not.toBeInTheDocument();
  expect(screen.getAllByText(/Sinigang/)).toHaveLength(4);
  expect(screen.getAllByText(/No onions/)).toHaveLength(4);
  expect(screen.getByText(/showing the 300 longest-waiting orders/i)).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Start order 20261123-NEW" })).toBeInTheDocument();
  expect(screen.getAllByRole("button", { name: /Complete order/ })).toHaveLength(3);
  expect(document.body).not.toHaveTextContent("AWAITING_PAYMENT");
});

it("shows loading, error, retry and empty states", async () => {
  fetchMock.mockImplementationOnce(() => response({}, 503));
  render(<KitchenBoard />);

  expect(screen.getByRole("status", { name: "Loading kitchen orders" })).toBeInTheDocument();
  expect(await screen.findByRole("alert")).toHaveTextContent("Kitchen orders could not be loaded");

  fetchMock.mockImplementationOnce(() => response(board([])));
  fireEvent.click(screen.getByRole("button", { name: "Retry" }));
  expect(await screen.findByText(/No new orders/)).toBeInTheDocument();
});

it("moves a new order to preparing and refetches completion conflicts", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("NEW")])))
    .mockImplementationOnce(() => response(order("PREPARING", { id: ids.NEW, version: 2 })));
  render(<KitchenBoard />);

  const action = await screen.findByRole("button", { name: /Start order/ });
  fireEvent.click(action);
  expect(await screen.findByRole("button", { name: /Complete order/ })).toHaveFocus();
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body))).toEqual({
    expectedVersion: 1,
    targetStatus: "PREPARING",
  });

  fetchMock
    .mockImplementationOnce(() => response({}, 409))
    .mockImplementationOnce(() => response(board([])));
  vi.useFakeTimers();
  fireEvent.click(screen.getByRole("button", { name: /Complete order/ }));
  expect(fetchMock).toHaveBeenCalledTimes(2);
  await act(async () => { await vi.advanceTimersByTimeAsync(COMPLETION_GRACE_MS); });
  vi.useRealTimers();
  await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(4));
});

it("prevents repeated taps from submitting the same transition twice", async () => {
  const transition = deferredResponse();
  fetchMock
    .mockImplementationOnce(() => response(board([order("NEW")])))
    .mockImplementationOnce(() => transition.promise);
  render(<KitchenBoard />);

  const action = await screen.findByRole("button", { name: /Start order/ });
  fireEvent.click(action);
  fireEvent.click(action);

  expect(fetchMock).toHaveBeenCalledTimes(2);
  transition.resolve(order("PREPARING", { id: ids.NEW, version: 2 }));
  expect(await screen.findByRole("button", { name: /Complete order/ })).toBeInTheDocument();
});

it("keeps a ticket in place and offers retry when a transition fails", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("NEW")])))
    .mockImplementationOnce(() => response({}, 503))
    .mockImplementationOnce(() => response(order("PREPARING", { id: ids.NEW, version: 2 })));
  render(<KitchenBoard />);

  fireEvent.click(await screen.findByRole("button", { name: /Start order/ }));
  expect(await screen.findByRole("alert")).toHaveTextContent("Order status could not be updated");
  expect(screen.getByRole("button", { name: /Start order/ })).toBeInTheDocument();

  fireEvent.click(screen.getByRole("button", { name: "Retry" }));
  expect(await screen.findByRole("button", { name: /Complete order/ })).toBeInTheDocument();
});

it("does not let a stale transition response regress a newer visible version", async () => {
  const transition = deferredResponse();
  fetchMock
    .mockImplementationOnce(() => response(board([order("NEW")])))
    .mockImplementationOnce(() => transition.promise)
    // An order-level hint cannot say which ticket moved, so the board is read again rather than patched.
    .mockImplementationOnce(() => response(board([order("PREPARING", { id: ids.NEW, version: 3 })])));
  render(<KitchenBoard />);

  fireEvent.click(await screen.findByRole("button", { name: /Start order/ }));
  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.NEW,
    status: "PREPARING",
    version: 3,
  })));
  expect(await screen.findByRole("button", { name: /Complete order/ })).toBeInTheDocument();

  transition.resolve(order("PREPARING", { id: ids.NEW, version: 2 }));

  await waitFor(() => expect(screen.getByRole("button", { name: /Complete order/ })).toBeInTheDocument());
  expect(screen.queryByRole("button", { name: /Start order/ })).not.toBeInTheDocument();
});

it("coalesces a snapshot dirtied by an event and applies the later response", async () => {
  const first = deferredResponse();
  fetchMock
    .mockImplementationOnce(() => first.promise)
    .mockImplementationOnce(() => response(board([order("READY", { id: ids.NEW, version: 3 })])));
  render(<KitchenBoard />);
  await waitFor(() => expect(fetchMock).toHaveBeenCalledOnce());

  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.NEW,
    status: "READY",
    version: 3,
  })));
  first.resolve(board([order("NEW")]));

  expect(await screen.findByRole("button", { name: /Complete order/ })).toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledTimes(2);
});

it("does not let a stale deferred snapshot regress a newer visible version", async () => {
  const stale = deferredResponse();
  fetchMock
    .mockImplementationOnce(() => response(board([order("READY", { id: ids.NEW, version: 3 })])))
    .mockImplementationOnce(() => stale.promise);
  render(<KitchenBoard />);
  expect(await screen.findByRole("button", { name: /Complete order/ })).toBeInTheDocument();

  act(() => Events.instance.emit("snapshot-required"));
  await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.NEW,
    status: "PREPARING",
    version: 2,
  })));
  stale.resolve(board([order("NEW", { id: ids.NEW, version: 1 })]));

  await waitFor(() => expect(screen.getByRole("button", { name: /Complete order/ })).toBeInTheDocument());
  expect(screen.queryByRole("button", { name: /Start order/ })).not.toBeInTheDocument();
});

it("undo restores the ticket without sending a completion request", async () => {
  fetchMock.mockImplementationOnce(() => response(board([order("PREPARING")])));
  render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: /Complete order/ });
  vi.useFakeTimers();
  fireEvent.click(complete);
  fireEvent.click(screen.getByRole("button", { name: "Undo completion for 20261123-PREPARING" }));
  act(() => vi.advanceTimersByTime(0));

  expect(screen.getByRole("button", { name: /Complete order/ })).toHaveFocus();
  expect(screen.getByText("Completion canceled for order 20261123-PREPARING.")).toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledOnce();
  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS));
  expect(fetchMock).toHaveBeenCalledOnce();
});

it("flushes a pending completion with keepalive when the board unmounts", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("PREPARING")])))
    .mockImplementationOnce(() => response({}));
  const view = render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: /Complete order/ });
  vi.useFakeTimers();
  fireEvent.click(complete);
  expect(fetchMock).toHaveBeenCalledOnce();

  view.unmount();

  expect(fetchMock).toHaveBeenCalledTimes(2);
  expect(String(fetchMock.mock.calls[1]?.[0])).toContain(ids.PREPARING);
  expect(fetchMock.mock.calls[1]?.[1]).toMatchObject({ keepalive: true });
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body))).toEqual({
    expectedVersion: 1,
    targetStatus: "COMPLETED",
  });
  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS));
  expect(fetchMock).toHaveBeenCalledTimes(2);
});

it("tracks several pending completions independently", async () => {
  const next = order("PREPARING", {
    id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a22",
    orderNumber: "20261123-NEXT",
  });
  fetchMock
    .mockImplementationOnce(() => response(board([order("PREPARING"), next])))
    .mockImplementationOnce(() => response(completedView(next)));
  render(<KitchenBoard />);

  const first = await screen.findByRole("button", { name: "Complete order 20261123-PREPARING" });
  vi.useFakeTimers();
  fireEvent.click(first);
  fireEvent.click(screen.getByRole("button", { name: "Complete order 20261123-NEXT" }));
  fireEvent.click(screen.getByRole("button", { name: "Undo completion for 20261123-PREPARING" }));

  await act(async () => { await vi.advanceTimersByTimeAsync(COMPLETION_GRACE_MS); });

  expect(screen.getByRole("button", { name: "Complete order 20261123-PREPARING" })).toBeInTheDocument();
  expect(screen.queryByText("Order #20261123-NEXT")).not.toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledTimes(2);
  expect(String(fetchMock.mock.calls[1]?.[0])).toContain(next.id);
});

it("settles a local grace period when another screen completes the order", async () => {
  fetchMock.mockImplementationOnce(() => response(board([order("PREPARING")])));
  render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: /Complete order/ });
  vi.useFakeTimers();
  fireEvent.click(complete);
  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.PREPARING,
    status: "COMPLETED",
    version: 2,
  })));

  expect(screen.queryByRole("button", { name: "Undo completion for 20261123-PREPARING" })).not.toBeInTheDocument();
  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS));
  expect(fetchMock).toHaveBeenCalledOnce();
});

it("keeps a pending completion hidden when a snapshot still contains it", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("PREPARING")])))
    .mockImplementationOnce(() => response(board([order("PREPARING")])))
    .mockImplementationOnce(() => response({}));
  render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: /Complete order/ });
  vi.useFakeTimers();
  fireEvent.click(complete);
  await act(async () => {
    Events.instance.emit("snapshot-required");
    await Promise.resolve();
    await Promise.resolve();
  });

  expect(fetchMock).toHaveBeenCalledTimes(2);
  expect(screen.queryByText("Order #20261123-PREPARING")).not.toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Undo completion for 20261123-PREPARING" })).toBeInTheDocument();
});

it("restores a ticket when the delayed completion fails and lets Retry complete it", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("PREPARING")])))
    .mockImplementationOnce(() => response({}, 503))
    .mockImplementationOnce(() => response(completedView(order("PREPARING"))));
  render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: /Complete order/ });
  vi.useFakeTimers();
  fireEvent.click(complete);
  await act(async () => { await vi.advanceTimersByTimeAsync(COMPLETION_GRACE_MS); });

  expect(screen.getByRole("button", { name: /Complete order/ })).toBeInTheDocument();
  expect(screen.getByRole("alert")).toHaveTextContent("Order status could not be updated");

  vi.useRealTimers();
  fireEvent.click(screen.getByRole("button", { name: "Retry" }));
  await waitFor(() => expect(screen.queryByText("Order #20261123-PREPARING")).not.toBeInTheDocument());
  expect(fetchMock).toHaveBeenCalledTimes(3);
});

it("restores a ticket when conflict reconciliation cannot refresh", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("PREPARING")])))
    .mockImplementationOnce(() => response({}, 409))
    .mockImplementationOnce(() => response({}, 503));
  render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: /Complete order/ });
  vi.useFakeTimers();
  fireEvent.click(complete);
  await act(async () => { await vi.advanceTimersByTimeAsync(COMPLETION_GRACE_MS); });
  vi.useRealTimers();

  expect(await screen.findByRole("button", { name: /Complete order/ })).toBeInTheDocument();
  expect(screen.getByText(/Kitchen updates could not be refreshed/)).toBeInTheDocument();
});

it("removes an order completed remotely only for a newer event version", async () => {
  fetchMock.mockImplementationOnce(() => response(board([order("PREPARING")])))
  render(<KitchenBoard />);
  expect(await screen.findByRole("button", { name: /Complete order/ })).toBeInTheDocument();

  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.PREPARING,
    status: "COMPLETED",
    version: 2,
  })));

  expect(await screen.findByText(/Nothing is being prepared/)).toBeInTheDocument();
});

it("hides a completed ticket during the grace period and refills a truncated board only after commit", async () => {
  const replacement = order("NEW", { id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a20", orderNumber: "20261123-REPLACEMENT" });
  fetchMock
    .mockImplementationOnce(() => response(board([order("PREPARING")], true)))
    .mockImplementationOnce(() => response(completedView(order("PREPARING"))))
    .mockImplementationOnce(() => response(board([replacement])));
  render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: /Complete order/ });
  vi.useFakeTimers();
  fireEvent.click(complete);

  expect(screen.queryByText("Order #20261123-PREPARING")).not.toBeInTheDocument();
  expect(screen.getByText("Order #20261123-PREPARING will complete shortly.")).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Undo completion for 20261123-PREPARING" })).toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledOnce();

  await act(async () => { await vi.advanceTimersByTimeAsync(COMPLETION_GRACE_MS - 1); });
  expect(fetchMock).toHaveBeenCalledOnce();
  expect(screen.getByText(/showing the 300 longest-waiting orders/i)).toBeInTheDocument();

  await act(async () => { await vi.advanceTimersByTimeAsync(1); });
  vi.useRealTimers();
  expect(await screen.findByText("Order #20261123-REPLACEMENT")).toBeInTheDocument();
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body))).toEqual({
    expectedVersion: 1,
    targetStatus: "COMPLETED",
  });
  expect(screen.queryByRole("button", { name: "Undo completion for 20261123-PREPARING" })).not.toBeInTheDocument();
  expect(screen.queryByText(/showing the 300 longest-waiting orders/i)).not.toBeInTheDocument();
});

it("refills a truncated board after remote completion", async () => {
  const replacement = order("NEW", { id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a21", orderNumber: "20261123-REMOTE" });
  fetchMock
    .mockImplementationOnce(() => response(board([order("READY")], true)))
    .mockImplementationOnce(() => response(board([replacement])));
  render(<KitchenBoard />);
  expect(await screen.findByRole("button", { name: /Complete order/ })).toBeInTheDocument();

  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.READY,
    status: "COMPLETED",
    version: 2,
  })));

  expect(await screen.findByText("Order #20261123-REMOTE")).toBeInTheDocument();
  expect(screen.queryByText(/snapshot was limited/i)).not.toBeInTheDocument();
});

it("moves focus to the next Preparing action during the grace period", async () => {
  const next = order("PREPARING", { id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a22", orderNumber: "20261123-NEXT" });
  fetchMock
    .mockImplementationOnce(() => response(board([order("PREPARING"), next])))
    .mockImplementationOnce(() => response(completedView(next)));
  render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: "Complete order 20261123-PREPARING" });
  vi.useFakeTimers();
  fireEvent.click(complete);
  act(() => vi.advanceTimersByTime(0));

  expect(screen.getByRole("button", { name: "Complete order 20261123-NEXT" })).toHaveFocus();
  expect(fetchMock).toHaveBeenCalledOnce();
});

it("moves focus to the Preparing empty state when conflict recovery removes the ticket", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("PREPARING")])))
    .mockImplementationOnce(() => response({}, 409))
    .mockImplementationOnce(() => response(board([])));
  render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: /Complete order/ });
  vi.useFakeTimers();
  fireEvent.click(complete);
  await act(async () => { await vi.advanceTimersByTimeAsync(COMPLETION_GRACE_MS); });
  act(() => vi.advanceTimersByTime(0));

  const emptyPreparing = screen.getByText(/Nothing is being prepared/);
  expect(emptyPreparing.closest("[data-preparing-focus-fallback]")).toHaveFocus();
});

it("disables both actions while kitchen events reconnect", async () => {
  fetchMock.mockImplementationOnce(() => response(board([order("NEW"), order("PREPARING")])));
  render(<KitchenBoard />);

  const start = await screen.findByRole("button", { name: /Start order/ });
  const complete = screen.getByRole("button", { name: /Complete order/ });
  act(() => Events.instance.onerror?.());

  await waitFor(() => expect(start).toBeDisabled());
  expect(complete).toBeDisabled();
  expect(screen.getByText(/Reconnecting to kitchen updates/i)).toBeInTheDocument();
});

it("reuses one opted-in audio context for later new-order notifications and closes it", async () => {
  const close = vi.fn().mockResolvedValue(undefined);
  const resume = vi.fn(function resumeAudio(this: { state: string }) {
    this.state = "running";
    return Promise.resolve();
  });
  const oscillators: Array<{ frequency: { value: number }; start: ReturnType<typeof vi.fn>; stop: ReturnType<typeof vi.fn> }> = [];
  const AudioContext = vi.fn(function AudioContextMock(this: {
    state: string;
    currentTime: number;
    destination: object;
    resume: typeof resume;
    close: typeof close;
    createOscillator: () => object;
  }) {
    this.state = "suspended";
    this.currentTime = 0;
    this.destination = {};
    this.resume = resume;
    this.close = close;
    this.createOscillator = () => {
      const oscillator = { frequency: { value: 0 }, connect: vi.fn(), start: vi.fn(), stop: vi.fn() };
      oscillators.push(oscillator);
      return oscillator;
    };
  });
  vi.stubGlobal("AudioContext", AudioContext);
  fetchMock
    .mockImplementationOnce(() => response(board([])))
    .mockImplementationOnce(() => response(board([order("NEW")])));
  render(<KitchenBoard />);
  await screen.findByText(/No new orders/);

  fireEvent.click((await inSettings()).getByRole("button", { name: "Sound off" }));
  await waitFor(() => expect(resume).toHaveBeenCalledOnce());
  act(() => Events.instance.emit("order-released"));
  await screen.findByRole("button", { name: /Start order/ });

  expect(AudioContext).toHaveBeenCalledOnce();
  // Two notes per chime: one confirming the toggle, one for the arrival.
  expect(oscillators).toHaveLength(4);
  expect(oscillators.map((oscillator) => oscillator.frequency.value)).toEqual([880, 1320, 880, 1320]);
  fireEvent.click(screen.getByRole("button", { name: "Sound on" }));
  expect(close).toHaveBeenCalledOnce();
});

// ----------------------------------------------------------------- a cancelled ticket leaves the board (D46)

it("removes a cancelled ticket from the live list", async () => {
  fetchMock.mockImplementation(() => response(board([order("NEW"), order("PREPARING")])));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-NEW");

  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.NEW,
    status: "CANCELLED",
    version: 2,
  })));

  await waitFor(() => expect(screen.queryByText("Order #20261123-NEW")).not.toBeInTheDocument());
  expect(screen.getByText("Order #20261123-PREPARING")).toBeInTheDocument();
  expect(document.querySelector(".qk-sr-live")).toHaveTextContent("Order 20261123-NEW was cancelled.");
});

it("keeps a cancelled ticket off the board across a refetch that still contains it", async () => {
  // The hint is newer than the snapshot, which is the one case a board read can bring a dead ticket back.
  fetchMock.mockImplementation(() => response(board([order("NEW"), order("PREPARING")])));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-NEW");

  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.NEW,
    status: "CANCELLED",
    version: 9,
  })));
  await waitFor(() => expect(screen.queryByText("Order #20261123-NEW")).not.toBeInTheDocument());

  await act(async () => {
    Events.instance.emit("snapshot-required");
    await Promise.resolve();
    await Promise.resolve();
  });

  expect(screen.queryByText("Order #20261123-NEW")).not.toBeInTheDocument();
  expect(screen.getByText("Order #20261123-PREPARING")).toBeInTheDocument();
});

it("settles a queued completion when the order is cancelled, without restoring the ticket", async () => {
  fetchMock.mockImplementationOnce(() => response(board([order("PREPARING")])));
  render(<KitchenBoard />);

  const complete = await screen.findByRole("button", { name: /Complete order/ });
  vi.useFakeTimers();
  fireEvent.click(complete);
  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.PREPARING,
    status: "CANCELLED",
    version: 2,
  })));

  // The queued completion is dropped rather than sent: the order is terminal and the request would earn a 409.
  expect(screen.queryByRole("button", { name: "Undo completion for 20261123-PREPARING" })).not.toBeInTheDocument();
  expect(screen.queryByText("Order #20261123-PREPARING")).not.toBeInTheDocument();
  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS));
  expect(fetchMock).toHaveBeenCalledOnce();
  expect(document.querySelector(".qk-sr-live")).toHaveTextContent("was cancelled");
});

it("refills a truncated board after a cancellation", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("NEW"), order("PREPARING")], true)))
    .mockImplementationOnce(() => response(board([order("PREPARING"), order("READY")], false)));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-NEW");

  await act(async () => {
    Events.instance.emit("order-status-changed", JSON.stringify({
      orderId: ids.NEW,
      status: "CANCELLED",
      version: 2,
    }));
    await Promise.resolve();
    await Promise.resolve();
  });

  expect(fetchMock).toHaveBeenCalledTimes(2);
  await waitFor(() => expect(screen.getByText("Order #20261123-READY")).toBeInTheDocument());
  expect(screen.queryByText("Order #20261123-NEW")).not.toBeInTheDocument();
});

it("refetches the board when an order is amended, without moving any status", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("NEW")])))
    .mockImplementationOnce(() => response(board([order("NEW", {
      version: 2,
      items: [{ name: "Sinigang", quantity: 2, note: "No onions", cancelledQuantity: 1, modifiers: [] }],
    })])));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-NEW");

  await act(async () => {
    Events.instance.emit("order-amended");
    await Promise.resolve();
    await Promise.resolve();
  });

  expect(fetchMock).toHaveBeenCalledTimes(2);
  expect(await screen.findByText("(1 cancelled)")).toBeInTheDocument();
  expect(screen.getByText("Order #20261123-NEW")).toBeInTheDocument();
});

it("renders a line's cancelled units as text on the ticket", async () => {
  fetchMock.mockImplementation(() => response(board([order("NEW", {
    items: [
      { name: "Sinigang", quantity: 2, note: null, cancelledQuantity: 1, modifiers: [] },
      { name: "Lumpia", quantity: 3, note: null, cancelledQuantity: 0, modifiers: [] },
    ],
  })])));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-NEW");

  expect(screen.getByText("(1 cancelled)")).toBeInTheDocument();
  expect(screen.getByText("Lumpia")).toBeInTheDocument();
  expect(screen.queryByText("(0 cancelled)")).not.toBeInTheDocument();
  // Nothing about money is on a kitchen ticket.
  expect(document.body.textContent).not.toMatch(/refund|₱/i);
});

it("still runs the whole two-tap sequence, undo included, with the cancel predicate in place", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("NEW")])))
    .mockImplementationOnce(() => response(order("PREPARING", { id: ids.NEW, version: 2 })))
    .mockImplementationOnce(() => response(order("PREPARING", { id: ids.NEW, version: 3 })));
  render(<KitchenBoard />);

  fireEvent.click(await screen.findByRole("button", { name: /Start order/ }));
  await waitFor(() => expect(screen.getByRole("button", { name: /Complete order/ })).toBeInTheDocument());
  expect(String(fetchMock.mock.calls[1]?.[0])).toContain(ids.NEW);

  vi.useFakeTimers();
  act(() => { fireEvent.click(screen.getByRole("button", { name: /Complete order/ })); });
  expect(screen.queryByText("Order #20261123-NEW")).not.toBeInTheDocument();

  // Undo inside the grace period restores the ticket and sends nothing.
  const undo = screen.getByRole("button", { name: /^Undo completion for / });
  act(() => { fireEvent.click(undo); });
  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS));
  expect(screen.getByRole("button", { name: /Complete order/ })).toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledTimes(2);

  // Completing it again after the grace period does send the transition.
  act(() => { fireEvent.click(screen.getByRole("button", { name: /Complete order/ })); });
  await act(async () => { await vi.advanceTimersByTimeAsync(COMPLETION_GRACE_MS); });
  expect(fetchMock).toHaveBeenCalledTimes(3);
  expect(screen.queryByRole("button", { name: /Complete order/ })).not.toBeInTheDocument();
});

// ------------------------------------------------- alerts, the new-order badge and the station filter

it("raises no new-order badge for the orders already on the board at the first load", async () => {
  fetchMock.mockImplementation(() => response(board([order("NEW"), order("PREPARING")])));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-NEW");

  expect(document.querySelector("[data-new-badge]")).toBeNull();
  expect(document.title).not.toMatch(/^\(\d+\)/);
});

it("counts a batch of arrivals once, keeps a known order out of the count, and clears it when the cook looks", async () => {
  const second = order("NEW", { id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a30", orderNumber: "20261123-SECOND" });
  fetchMock
    .mockImplementationOnce(() => response(board([])))
    .mockImplementationOnce(() => response(board([order("NEW"), second])))
    .mockImplementationOnce(() => response(board([order("NEW"), second])));
  render(<KitchenBoard />);
  await screen.findByText(/No new orders/);

  await act(async () => { Events.instance.emit("order-released"); await Promise.resolve(); await Promise.resolve(); });
  await waitFor(() => expect(document.querySelector("[data-new-badge]")).toHaveTextContent("2"));
  expect(document.querySelector("[data-new-badge]")).toHaveAttribute("aria-label", "2 new orders");
  expect(document.querySelector(".qk-sr-live")).toHaveTextContent("2 new orders arrived");

  // A second snapshot carrying the same two orders is not news, so the badge does not grow.
  await act(async () => { Events.instance.emit("snapshot-required"); await Promise.resolve(); await Promise.resolve(); });
  expect(document.querySelector("[data-new-badge]")).toHaveTextContent("2");

  fireEvent.click(screen.getByRole("button", { name: "Jump to new orders" }));
  await waitFor(() => expect(document.querySelector("[data-new-badge]")).toBeNull());
});

it("announces an order whose cancelled units rose, and stays quiet about one already refunded when first seen", async () => {
  const refunded = (cancelled: number) => order("NEW", {
    version: cancelled + 1,
    items: [{ name: "Sinigang", quantity: 2, note: null, cancelledQuantity: cancelled, modifiers: [] }],
  });
  fetchMock
    .mockImplementationOnce(() => response(board([refunded(1)])))
    .mockImplementationOnce(() => response(board([refunded(2)])));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-NEW");

  // First sight of a partly refunded order says nothing: it is not news.
  expect(document.querySelector(".qk-sr-live")).not.toHaveTextContent("amended");

  await act(async () => { Events.instance.emit("order-amended"); await Promise.resolve(); await Promise.resolve(); });

  await waitFor(() => expect(document.querySelector(".qk-sr-live"))
    .toHaveTextContent("Order 20261123-NEW was amended. Check its cancelled items."));
});

it("states that alerts are muted, and remembers the sound preference on this device", async () => {
  fetchMock.mockImplementation(() => response(board([])));
  render(<KitchenBoard />);
  await screen.findByText(/No new orders/);

  expect(screen.getByText("Alerts muted")).toBeInTheDocument();

  fireEvent.click((await inSettings()).getByRole("button", { name: "Sound off" }));
  await waitFor(() => expect(screen.getByRole("button", { name: "Sound on" })).toBeInTheDocument());
  expect(JSON.parse(window.localStorage.getItem("qd.kitchen.prefs.v1") ?? "{}")).toMatchObject({ sound: true });
  // No AudioContext in this environment, so the honest state is that the browser is blocking the chime.
  expect(screen.getByText("Alerts blocked")).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Enable sound" })).toBeInTheDocument();
});

// ------------------------------------------------------------- a station that keeps a board of its own

const BAR = "aaaaaaaa-1111-4111-8111-111111111111";

/** A kitchen line and a bar line of one order, which is one ticket on each of the two boards. */
function splitOrder(overrides: Record<string, unknown> = {}) {
  return order("NEW", {
    id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a40",
    orderNumber: "20261123-SPLIT",
    items: [
      { name: "Sinigang", quantity: 1, note: null, cancelledQuantity: 0, destination: "KITCHEN_BOARD", stationId: null, stationName: null, modifiers: [] },
      { name: "Iced tea", quantity: 1, note: null, cancelledQuantity: 0, destination: "SEPARATE_BOARD", stationId: BAR, stationName: "Bar", modifiers: [] },
      { name: "Bottled water", quantity: 1, note: null, cancelledQuantity: 0, destination: "NO_TICKET", stationId: null, stationName: null, modifiers: [] },
    ],
    tickets: [
      { stationId: null, stationName: null, status: "NEW" },
      { stationId: BAR, stationName: "Bar", status: "NEW" },
    ],
    ...overrides,
  });
}

it("filters the board to one station's own board and keeps the choice on this device", async () => {
  stations = [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }];
  fetchMock.mockImplementation(() => response(board([order("NEW"), splitOrder()])));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-SPLIT");

  fireEvent.change(await (await inSettings()).findByLabelText("Board"), { target: { value: BAR } });

  expect(screen.getByRole("heading", { name: "Bar" })).toBeInTheDocument();
  expect(screen.getByText("Order #20261123-SPLIT")).toBeInTheDocument();
  expect(screen.queryByText("Order #20261123-NEW")).not.toBeInTheDocument();
  // Only the bar's own lines: the kitchen's dish and the drink that needs no ticket are not this board's work.
  expect(screen.getByText("Iced tea")).toBeInTheDocument();
  expect(screen.queryByText("Sinigang")).not.toBeInTheDocument();
  expect(screen.queryByText("Bottled water")).not.toBeInTheDocument();
  expect(JSON.parse(window.localStorage.getItem("qd.kitchen.prefs.v1") ?? "{}")).toMatchObject({ stationId: BAR });
});

it("keeps a station whose work stays on the kitchen board as a filter of that board", async () => {
  stations = [
    { id: BAR, name: "Bar", displayPosition: 1, destination: "KITCHEN_BOARD" },
    { id: "cccccccc-3333-4333-8333-333333333340", name: "Bottles", displayPosition: 2, destination: "NO_TICKET" },
  ];
  const grouped = order("PREPARING", {
    orderNumber: "20261123-GROUPED",
    items: [
      { name: "Sinigang", quantity: 1, note: null, cancelledQuantity: 0, destination: "KITCHEN_BOARD", stationId: null, stationName: null, modifiers: [] },
      { name: "Iced tea", quantity: 1, note: null, cancelledQuantity: 0, destination: "KITCHEN_BOARD", stationId: BAR, stationName: "Bar", modifiers: [] },
    ],
    tickets: [{ stationId: null, stationName: null, status: "PREPARING" }],
  });
  fetchMock.mockImplementation(() => response(board([order("NEW"), grouped])));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-GROUPED");

  // Every live station is pickable; only one that needs no ticket is left out, because no order reaches a cook
  // under it. The option says which kind of board picking it gives.
  const picker = await (await inSettings()).findByLabelText("Board");
  expect(Array.from(picker.querySelectorAll("option")).map((option) => option.textContent))
    .toEqual(["All boards", "Kitchen board", "Bar (kitchen board)"]);

  fireEvent.change(picker, { target: { value: BAR } });

  // The station filters the kitchen board down to its own lines, which is what a station has always done.
  expect(screen.getByText("Order #20261123-GROUPED")).toBeInTheDocument();
  expect(screen.queryByText("Order #20261123-NEW")).not.toBeInTheDocument();
  expect(screen.getByText("Iced tea")).toBeInTheDocument();
  expect(screen.queryByText("Sinigang")).not.toBeInTheDocument();
});

it("works each ticket of a split order from its own labelled action on every board", async () => {
  stations = [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }];
  fetchMock
    .mockImplementationOnce(() => response(board([splitOrder()])))
    .mockImplementationOnce(() => response(splitOrder({
      version: 2,
      tickets: [
        { stationId: null, stationName: null, status: "NEW" },
        { stationId: BAR, stationName: "Bar", status: "PREPARING" },
      ],
    })))
    .mockImplementation(() => response(board([splitOrder({ version: 2 })])));
  render(<KitchenBoard />);

  // One row per ticket, each naming its board, because a row that named no ticket would be refused.
  const bar = await screen.findByRole("button", { name: "Start order 20261123-SPLIT for Bar" });
  expect(screen.getByRole("button", { name: "Start order 20261123-SPLIT for Kitchen" })).toBeInTheDocument();

  fireEvent.click(bar);

  await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body))).toEqual({
    expectedVersion: 1,
    stationId: BAR,
    targetStatus: "PREPARING",
  });
  // The bar is now cooking and the kitchen has not started, so the order offers one action of each.
  expect(await screen.findByRole("button", { name: "Complete order 20261123-SPLIT for Bar" })).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Start order 20261123-SPLIT for Kitchen" })).toBeInTheDocument();
});

it("keeps a split order on the kitchen board when the bar completes its own ticket", async () => {
  stations = [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }];
  const barPreparing = splitOrder({
    tickets: [
      { stationId: null, stationName: null, status: "PREPARING" },
      { stationId: BAR, stationName: "Bar", status: "PREPARING" },
    ],
    status: "PREPARING",
  });
  const barDone = splitOrder({
    version: 2,
    status: "PREPARING",
    tickets: [
      { stationId: null, stationName: null, status: "PREPARING" },
      { stationId: BAR, stationName: "Bar", status: "COMPLETED" },
    ],
  });
  fetchMock
    .mockImplementationOnce(() => response(board([barPreparing])))
    .mockImplementationOnce(() => response(barDone))
    .mockImplementation(() => response(board([barDone])));
  render(<KitchenBoard />);
  fireEvent.change(await (await inSettings()).findByLabelText("Board"), { target: { value: BAR } });

  vi.useFakeTimers();
  fireEvent.click(screen.getByRole("button", { name: /Complete order/ }));
  expect(screen.getByText("Order #20261123-SPLIT will complete on Bar shortly.")).toBeInTheDocument();
  await act(async () => { await vi.advanceTimersByTimeAsync(COMPLETION_GRACE_MS); });
  vi.useRealTimers();

  await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body))).toEqual({
    expectedVersion: 1,
    stationId: BAR,
    targetStatus: "COMPLETED",
  });
  // The bar is done with it, so it leaves this board; the order itself is still being prepared, so the next
  // board read puts it in front of the kitchen, with the kitchen's own action on it.
  expect(screen.queryByText("Order #20261123-SPLIT")).not.toBeInTheDocument();
  fireEvent.change(screen.getByLabelText("Board"), { target: { value: "default" } });
  await act(async () => {
    Events.instance.emit("snapshot-required");
    await Promise.resolve();
    await Promise.resolve();
  });

  expect(await screen.findByText("Order #20261123-SPLIT")).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Complete order 20261123-SPLIT for Kitchen" })).toBeInTheDocument();
  expect(screen.getByText("Sinigang")).toBeInTheDocument();
  expect(screen.queryByText("Iced tea")).not.toBeInTheDocument();
});

it("restores a bar ticket when its queued completion is undone", async () => {
  stations = [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }];
  fetchMock.mockImplementationOnce(() => response(board([splitOrder({
    status: "PREPARING",
    tickets: [
      { stationId: null, stationName: null, status: "NEW" },
      { stationId: BAR, stationName: "Bar", status: "PREPARING" },
    ],
  })])));
  render(<KitchenBoard />);
  fireEvent.change(await (await inSettings()).findByLabelText("Board"), { target: { value: BAR } });

  vi.useFakeTimers();
  fireEvent.click(screen.getByRole("button", { name: /Complete order/ }));
  fireEvent.click(screen.getByRole("button", { name: "Undo completion for 20261123-SPLIT" }));
  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS));

  expect(screen.getByRole("button", { name: /Complete order/ })).toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledOnce();
});

it("flushes a bar-board completion with its station when the board unmounts", async () => {
  stations = [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }];
  fetchMock
    .mockImplementationOnce(() => response(board([splitOrder({
      status: "PREPARING",
      tickets: [
        { stationId: null, stationName: null, status: "NEW" },
        { stationId: BAR, stationName: "Bar", status: "PREPARING" },
      ],
    })])))
    .mockImplementationOnce(() => response({}));
  const view = render(<KitchenBoard />);
  fireEvent.change(await (await inSettings()).findByLabelText("Board"), { target: { value: BAR } });

  vi.useFakeTimers();
  fireEvent.click(screen.getByRole("button", { name: /Complete order/ }));
  view.unmount();

  // Without the station the request is answered "pick a board", and the cook's work would be silently lost.
  expect(fetchMock).toHaveBeenCalledTimes(2);
  expect(fetchMock.mock.calls[1]?.[1]).toMatchObject({ keepalive: true });
  expect(JSON.parse(String(fetchMock.mock.calls[1]?.[1]?.body))).toEqual({
    expectedVersion: 1,
    stationId: BAR,
    targetStatus: "COMPLETED",
  });
});

it("prints a ticket in the hidden frame when automatic printing is off", async () => {
  fetchMock.mockImplementation(() => response(board([order("NEW")])));
  render(<KitchenBoard />);

  const print = await screen.findByRole("button", { name: "Print ticket for 20261123-NEW" });
  expect(screen.queryByRole("link", { name: "Print ticket for 20261123-NEW" })).not.toBeInTheDocument();

  fireEvent.click(print);

  expect(screen.getByTitle("Kitchen ticket being printed")).toHaveAttribute(
    "src",
    `/kitchen/tickets/${ids.NEW}?station=all&paper=80mm&autoprint=1`,
  );
});

it("prints with the board and paper selected on this device", async () => {
  stations = [{ id: BAR, name: "Bar", displayPosition: 1, destination: "SEPARATE_BOARD" }];
  fetchMock.mockImplementation(() => response(board([splitOrder()])));
  render(<KitchenBoard />);
  await screen.findByText("Order #20261123-SPLIT");

  const settings = await inSettings();
  fireEvent.change(await settings.findByLabelText("Board"), { target: { value: BAR } });
  fireEvent.change(settings.getByLabelText("Paper"), { target: { value: "a4" } });
  fireEvent.click(screen.getByRole("button", { name: "Print ticket for 20261123-SPLIT" }));

  expect(screen.getByTitle("Kitchen ticket being printed")).toHaveAttribute(
    "src",
    `/kitchen/tickets/${splitOrder().id}?station=${BAR}&paper=a4&autoprint=1`,
  );
});

it("reloads the hidden frame when the same ticket is printed again", async () => {
  fetchMock.mockImplementation(() => response(board([order("NEW")])));
  render(<KitchenBoard />);

  const print = await screen.findByRole("button", { name: "Print ticket for 20261123-NEW" });
  fireEvent.click(print);
  const firstFrame = screen.getByTitle("Kitchen ticket being printed");

  vi.useFakeTimers();
  fireEvent.load(firstFrame);
  await act(async () => { await vi.advanceTimersByTimeAsync(4_000); });
  fireEvent.click(print);

  const secondFrame = screen.getByTitle("Kitchen ticket being printed");
  expect(secondFrame).not.toBe(firstFrame);
  expect(secondFrame).toHaveAttribute(
    "src",
    `/kitchen/tickets/${ids.NEW}?station=all&paper=80mm&autoprint=1`,
  );
});

it("queues a manual ticket behind the print job using the hidden frame", async () => {
  fetchMock.mockImplementation(() => response(board([order("NEW"), order("PREPARING")])));
  render(<KitchenBoard />);

  fireEvent.click(await screen.findByRole("button", { name: "Print ticket for 20261123-NEW" }));
  const firstFrame = screen.getByTitle("Kitchen ticket being printed");
  fireEvent.click(screen.getByRole("button", { name: "Print ticket for 20261123-PREPARING" }));
  expect(screen.getByTitle("Kitchen ticket being printed")).toBe(firstFrame);

  vi.useFakeTimers();
  fireEvent.load(firstFrame);
  await act(async () => { await vi.advanceTimersByTimeAsync(4_000); });

  expect(screen.getByTitle("Kitchen ticket being printed")).toHaveAttribute(
    "src",
    `/kitchen/tickets/${ids.PREPARING}?station=all&paper=80mm&autoprint=1`,
  );
});
