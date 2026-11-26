import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { KitchenBoard } from "./KitchenBoard";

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

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("EventSource", Events);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

it("renders three columns, complete paid tickets, legal actions, and truncation", async () => {
  fetchMock.mockImplementation(() => response(board([
    order("NEW"), order("ACCEPTED"), order("PREPARING"), order("READY"),
  ], true)));

  render(<KitchenBoard />);

  expect(await screen.findByRole("heading", { name: "New" })).toBeInTheDocument();
  expect(screen.getByRole("heading", { name: "Preparing" })).toBeInTheDocument();
  expect(screen.getByRole("heading", { name: "Ready" })).toBeInTheDocument();
  expect(screen.getAllByText(/Sinigang/)).toHaveLength(4);
  expect(screen.getAllByText(/No onions/)).toHaveLength(4);
  expect(screen.getByText(/snapshot was limited/i)).toBeInTheDocument();
  expect(screen.getByRole("button", { name: /Accept order/ })).toBeInTheDocument();
  expect(screen.getByRole("button", { name: /Start preparing/ })).toBeInTheDocument();
  expect(screen.getByRole("button", { name: /Mark ready/ })).toBeInTheDocument();
  expect(screen.getByRole("button", { name: /Complete order/ })).toBeInTheDocument();
  expect(document.body).not.toHaveTextContent("AWAITING_PAYMENT");
});

it("shows loading, error, retry and empty states", async () => {
  fetchMock.mockImplementationOnce(() => response({}, 503));
  render(<KitchenBoard />);

  expect(screen.getByRole("status")).toHaveTextContent("Loading");
  expect(await screen.findByRole("alert")).toHaveTextContent("couldn't load");

  fetchMock.mockImplementationOnce(() => response(board([])));
  fireEvent.click(screen.getByRole("button", { name: "Try again" }));
  expect(await screen.findByText(/No paid orders/)).toBeInTheDocument();
});

it("updates only after accepted transitions and refetches conflicts", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("NEW")])))
    .mockImplementationOnce(() => response(order("ACCEPTED", { id: ids.NEW, version: 2 })));
  render(<KitchenBoard />);

  const action = await screen.findByRole("button", { name: /Accept order/ });
  fireEvent.click(action);
  expect(await screen.findByRole("button", { name: /Start preparing/ })).toHaveFocus();

  fetchMock
    .mockImplementationOnce(() => response({}, 409))
    .mockImplementationOnce(() => response(board([])));
  fireEvent.click(screen.getByRole("button", { name: /Start preparing/ }));
  await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(4));
});

it("does not let a stale transition response regress a newer visible version", async () => {
  const transition = deferredResponse();
  fetchMock
    .mockImplementationOnce(() => response(board([order("NEW")])))
    .mockImplementationOnce(() => transition.promise);
  render(<KitchenBoard />);

  fireEvent.click(await screen.findByRole("button", { name: /Accept order/ }));
  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.NEW,
    status: "PREPARING",
    version: 3,
  })));
  expect(await screen.findByRole("button", { name: /Mark ready/ })).toBeInTheDocument();

  transition.resolve(order("ACCEPTED", { id: ids.NEW, version: 2 }));

  await waitFor(() => expect(screen.getByRole("button", { name: /Mark ready/ })).toBeInTheDocument());
  expect(screen.queryByRole("button", { name: /Start preparing/ })).not.toBeInTheDocument();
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
  expect(screen.queryByRole("button", { name: /Accept order/ })).not.toBeInTheDocument();
});

it("removes an order completed remotely only for a newer event version", async () => {
  fetchMock.mockImplementationOnce(() => response(board([order("READY")])))
  render(<KitchenBoard />);
  expect(await screen.findByRole("button", { name: /Complete order/ })).toBeInTheDocument();

  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: ids.READY,
    status: "COMPLETED",
    version: 2,
  })));

  expect(await screen.findByText(/No paid orders/)).toBeInTheDocument();
});

it("refills a truncated board after local completion and clears the warning", async () => {
  const replacement = order("NEW", { id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a20", orderNumber: "20261123-REPLACEMENT" });
  fetchMock
    .mockImplementationOnce(() => response(board([order("READY")], true)))
    .mockImplementationOnce(() => response({}))
    .mockImplementationOnce(() => response(board([replacement])));
  render(<KitchenBoard />);

  fireEvent.click(await screen.findByRole("button", { name: /Complete order/ }));

  expect(await screen.findByText("Order 20261123-REPLACEMENT")).toBeInTheDocument();
  expect(screen.queryByText(/snapshot was limited/i)).not.toBeInTheDocument();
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

  expect(await screen.findByText("Order 20261123-REMOTE")).toBeInTheDocument();
  expect(screen.queryByText(/snapshot was limited/i)).not.toBeInTheDocument();
});

it("moves focus to the next Ready action after completion", async () => {
  const next = order("READY", { id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a22", orderNumber: "20261123-NEXT" });
  fetchMock
    .mockImplementationOnce(() => response(board([order("READY"), next])))
    .mockImplementationOnce(() => response({}));
  render(<KitchenBoard />);

  fireEvent.click(await screen.findByRole("button", { name: "Complete order 20261123-READY" }));

  expect(await screen.findByRole("button", { name: "Complete order 20261123-NEXT" })).toHaveFocus();
});

it("moves focus to the Ready heading when conflict recovery removes the ticket", async () => {
  fetchMock
    .mockImplementationOnce(() => response(board([order("READY")])))
    .mockImplementationOnce(() => response({}, 409))
    .mockImplementationOnce(() => response(board([])));
  render(<KitchenBoard />);

  fireEvent.click(await screen.findByRole("button", { name: /Complete order/ }));

  expect(await screen.findByText(/No paid orders/)).toHaveFocus();
});

it("reuses one opted-in audio context for later new-order notifications and closes it", async () => {
  const close = vi.fn().mockResolvedValue(undefined);
  const resume = vi.fn().mockResolvedValue(undefined);
  const oscillators: Array<{ start: ReturnType<typeof vi.fn>; stop: ReturnType<typeof vi.fn> }> = [];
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
      const oscillator = { connect: vi.fn(), start: vi.fn(), stop: vi.fn() };
      oscillators.push(oscillator);
      return oscillator;
    };
  });
  vi.stubGlobal("AudioContext", AudioContext);
  fetchMock
    .mockImplementationOnce(() => response(board([])))
    .mockImplementationOnce(() => response(board([order("NEW")])));
  render(<KitchenBoard />);
  await screen.findByText(/No paid orders/);

  fireEvent.click(screen.getByRole("button", { name: /Turn on new-order sound/ }));
  await waitFor(() => expect(resume).toHaveBeenCalledOnce());
  act(() => Events.instance.emit("order-released"));
  await screen.findByRole("button", { name: /Accept order/ });

  expect(AudioContext).toHaveBeenCalledOnce();
  expect(oscillators).toHaveLength(2);
  fireEvent.click(screen.getByRole("button", { name: /New-order sound on/ }));
  expect(close).toHaveBeenCalledOnce();
});
