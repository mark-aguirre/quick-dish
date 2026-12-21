import { act, cleanup, renderHook } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import type { KitchenOrder } from "./kitchen-schema";
import {
  COMPLETION_GRACE_MS,
  useCompletionGracePeriod,
  type PendingCompletion,
} from "./useCompletionGracePeriod";

function order(id: string, orderNumber: string): KitchenOrder {
  return {
    id,
    orderNumber,
    tableNumber: "Table 7",
    chairNumber: "Chair 01",
    roundLabel: null,
    channel: "DINE_IN_QR",
    status: "PREPARING",
    version: 2,
    totalCentavos: 31_000,
    currency: "PHP",
    releasedAt: "2026-11-23T01:00:00Z",
    statusChangedAt: "2026-11-23T01:05:00Z",
    items: [],
    tickets: [],
  };
}

const first = order("7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a12", "20261123-0012");
const second = order("7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a22", "20261123-0022");

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

it("expires a scheduled completion after exactly six seconds", () => {
  vi.useFakeTimers();
  const onExpire = vi.fn();
  const { result } = renderHook(() => useCompletionGracePeriod(onExpire));

  act(() => result.current.schedule(first, 3, null));
  expect(result.current.pending).toEqual([{ order: first, originalIndex: 3, stationId: null }]);

  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS - 1));
  expect(onExpire).not.toHaveBeenCalled();

  act(() => vi.advanceTimersByTime(1));
  expect(onExpire).toHaveBeenCalledOnce();
  expect(onExpire).toHaveBeenCalledWith({ order: first, originalIndex: 3, stationId: null });
  expect(result.current.pending).toEqual([]);
});

it("undo returns one completion and leaves another timer independent", () => {
  vi.useFakeTimers();
  const onExpire = vi.fn();
  const { result } = renderHook(() => useCompletionGracePeriod(onExpire));

  act(() => {
    result.current.schedule(first, 0, null);
    result.current.schedule(second, 1, null);
  });

  let undone: PendingCompletion | undefined;
  act(() => { undone = result.current.undo(first.id); });
  expect(undone).toEqual({ order: first, originalIndex: 0, stationId: null });
  expect(result.current.pending).toEqual([{ order: second, originalIndex: 1, stationId: null }]);

  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS));
  expect(onExpire).toHaveBeenCalledOnce();
  expect(onExpire).toHaveBeenCalledWith({ order: second, originalIndex: 1, stationId: null });
});

it("settles a remote completion without expiring or returning an undo", () => {
  vi.useFakeTimers();
  const onExpire = vi.fn();
  const { result } = renderHook(() => useCompletionGracePeriod(onExpire));

  act(() => result.current.schedule(first, 0, null));
  act(() => result.current.settle(first.id));
  expect(result.current.pending).toEqual([]);
  expect(result.current.undo(first.id)).toBeUndefined();

  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS));
  expect(onExpire).not.toHaveBeenCalled();
});

it("clears scheduled timers when the board unmounts", () => {
  vi.useFakeTimers();
  const onExpire = vi.fn();
  const { result, unmount } = renderHook(() => useCompletionGracePeriod(onExpire));

  act(() => result.current.schedule(first, 0, null));
  unmount();
  act(() => vi.advanceTimersByTime(COMPLETION_GRACE_MS));

  expect(onExpire).not.toHaveBeenCalled();
});
