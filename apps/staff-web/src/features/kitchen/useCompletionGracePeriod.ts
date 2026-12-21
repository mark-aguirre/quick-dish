"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import type { KitchenOrder } from "./kitchen-schema";

export const COMPLETION_GRACE_MS = 6_000;

export interface PendingCompletion {
  order: KitchenOrder;
  originalIndex: number;
  /** Which ticket of the order the cook completed; null is the kitchen board's. */
  stationId: string | null;
}

interface CompletionGracePeriod {
  pending: readonly PendingCompletion[];
  schedule: (order: KitchenOrder, originalIndex: number, stationId: string | null) => void;
  undo: (orderId: string) => PendingCompletion | undefined;
  settle: (orderId: string) => void;
  isPending: (orderId: string) => boolean;
}

export function useCompletionGracePeriod(
  onExpire: (pending: PendingCompletion) => void,
): CompletionGracePeriod {
  const records = useRef(new Map<string, PendingCompletion>());
  const timers = useRef(new Map<string, number>());
  const onExpireRef = useRef(onExpire);
  const [pending, setPending] = useState<readonly PendingCompletion[]>([]);

  useEffect(() => {
    onExpireRef.current = onExpire;
  }, [onExpire]);

  const publish = useCallback(() => {
    setPending(Array.from(records.current.values()));
  }, []);

  const remove = useCallback((orderId: string): PendingCompletion | undefined => {
    const timer = timers.current.get(orderId);
    if (timer !== undefined) window.clearTimeout(timer);
    timers.current.delete(orderId);
    const record = records.current.get(orderId);
    if (!record) return undefined;
    records.current.delete(orderId);
    publish();
    return record;
  }, [publish]);

  const schedule = useCallback((order: KitchenOrder, originalIndex: number, stationId: string | null) => {
    remove(order.id);
    const record = { order, originalIndex, stationId };
    records.current.set(order.id, record);
    const timer = window.setTimeout(() => {
      if (!records.current.has(order.id)) return;
      records.current.delete(order.id);
      timers.current.delete(order.id);
      publish();
      onExpireRef.current(record);
    }, COMPLETION_GRACE_MS);
    timers.current.set(order.id, timer);
    publish();
  }, [publish, remove]);

  const undo = useCallback((orderId: string) => remove(orderId), [remove]);
  const settle = useCallback((orderId: string) => { remove(orderId); }, [remove]);
  const isPending = useCallback((orderId: string) => records.current.has(orderId), []);

  useEffect(() => () => {
    timers.current.forEach((timer) => window.clearTimeout(timer));
    timers.current.clear();
    records.current.clear();
  }, []);

  return { pending, schedule, undo, settle, isPending };
}
