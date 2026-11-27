import { act, renderHook } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { useKitchenEvents } from "./useKitchenEvents";

class Events {
  static instance: Events;
  listeners = new Map<string, (event: MessageEvent) => void>();
  onerror: (() => void) | null = null;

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

beforeEach(() => vi.stubGlobal("EventSource", Events));
afterEach(() => vi.unstubAllGlobals());

it("requires a snapshot on connect and after disconnect", () => {
  const snapshot = vi.fn();
  const changed = vi.fn();
  const { result } = renderHook(() => useKitchenEvents(snapshot, changed));

  expect(result.current).toBe("connecting");
  act(() => Events.instance.emit("snapshot-required"));
  expect(snapshot).toHaveBeenCalledOnce();
  expect(result.current).toBe("connected");

  act(() => Events.instance.onerror?.());
  expect(result.current).toBe("reconnecting");
  act(() => Events.instance.emit("snapshot-required"));
  expect(snapshot).toHaveBeenCalledTimes(2);
});

it("reports browser offline and reconnecting states truthfully", () => {
  const { result } = renderHook(() => useKitchenEvents(vi.fn(), vi.fn()));

  act(() => window.dispatchEvent(new Event("offline")));
  expect(result.current).toBe("offline");

  act(() => window.dispatchEvent(new Event("online")));
  expect(result.current).toBe("reconnecting");
});

it("forwards versioned active and completed events and ignores malformed events", () => {
  const changed = vi.fn();
  renderHook(() => useKitchenEvents(vi.fn(), changed));

  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10",
    status: "READY",
    version: 3,
  })));
  act(() => Events.instance.emit("order-status-changed", JSON.stringify({
    orderId: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10",
    status: "COMPLETED",
    version: 4,
  })));
  act(() => Events.instance.emit("order-status-changed", "bad"));

  expect(changed).toHaveBeenCalledTimes(2);
  expect(changed).toHaveBeenLastCalledWith(expect.objectContaining({ status: "COMPLETED", version: 4 }));
});
