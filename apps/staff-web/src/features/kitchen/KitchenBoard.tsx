"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { kitchenBoardSchema, kitchenOrderSchema } from "./kitchen-schema";
import type { KitchenBoardSnapshot, KitchenEventHint, KitchenOrder } from "./kitchen-schema";
import { OrderColumn } from "./OrderColumn";
import { useKitchenEvents } from "./useKitchenEvents";

type ViewState = "loading" | "ready" | "error";

function readyActionIndex(orderId: string) {
  return Array.from(document.querySelectorAll<HTMLElement>('[data-kitchen-column="ready"] [data-order-action]'))
    .findIndex((action) => action.dataset.orderAction === orderId);
}

function focusOrderAction(orderId: string) {
  window.setTimeout(() => {
    document.querySelector<HTMLButtonElement>(`[data-order-action="${orderId}"]`)?.focus();
  }, 0);
}

function focusReadyAfterRemoval(previousIndex: number) {
  window.setTimeout(() => {
    const actions = Array.from(
      document.querySelectorAll<HTMLButtonElement>('[data-kitchen-column="ready"] [data-order-action]'),
    );
    const next = actions[Math.min(Math.max(previousIndex, 0), actions.length - 1)];
    const fallback = document.querySelector<HTMLElement>("[data-ready-focus-fallback]")
      ?? document.getElementById("column-ready");
    (next ?? fallback)?.focus();
  }, 0);
}

export function KitchenBoard() {
  const [orders, setOrders] = useState<KitchenOrder[]>([]);
  const [truncated, setTruncated] = useState(false);
  const [state, setState] = useState<ViewState>("loading");
  const [busyId, setBusyId] = useState<string>();
  const [sound, setSound] = useState(false);
  const ordersRef = useRef<KitchenOrder[]>([]);
  const truncatedRef = useRef(false);
  const knownIds = useRef(new Set<string>());
  const loaded = useRef(false);
  const latestEvents = useRef(new Map<string, KitchenEventHint>());
  const loadInFlight = useRef<Promise<KitchenBoardSnapshot | undefined> | null>(null);
  const loadDirty = useRef(false);
  const soundEnabled = useRef(false);
  const audioContext = useRef<AudioContext | null>(null);

  const playNotification = useCallback(() => {
    const context = audioContext.current;
    if (!context) return;
    const oscillator = context.createOscillator();
    oscillator.connect(context.destination);
    oscillator.start();
    oscillator.stop(context.currentTime + 0.08);
  }, []);

  useEffect(() => () => {
    soundEnabled.current = false;
    const context = audioContext.current;
    audioContext.current = null;
    if (context) void context.close().catch(() => undefined);
  }, []);

  const applyBoard = useCallback((board: KitchenBoardSnapshot) => {
    const currentById = new Map(ordersRef.current.map((order) => [order.id, order]));
    const reconciled = board.orders.flatMap((snapshot) => {
      const hint = latestEvents.current.get(snapshot.id);
      if (hint && hint.version > snapshot.version) {
        if (hint.status === "COMPLETED") return [];
        const hinted = { ...snapshot, status: hint.status, version: hint.version };
        const current = currentById.get(snapshot.id);
        return [current && current.version > hinted.version ? current : hinted];
      }
      const current = currentById.get(snapshot.id);
      return [current && current.version > snapshot.version ? current : snapshot];
    });

    if (soundEnabled.current && loaded.current
      && reconciled.some((order) => order.status === "NEW" && !knownIds.current.has(order.id))) {
      playNotification();
    }
    knownIds.current = new Set(reconciled.map((order) => order.id));
    ordersRef.current = reconciled;
    truncatedRef.current = board.truncated;
    setOrders(reconciled);
    setTruncated(board.truncated);
    setState("ready");
    loaded.current = true;
  }, [playNotification]);

  const load = useCallback((): Promise<KitchenBoardSnapshot | undefined> => {
    if (loadInFlight.current) {
      loadDirty.current = true;
      return loadInFlight.current;
    }

    const task = (async () => {
      try {
        let board: KitchenBoardSnapshot;
        do {
          loadDirty.current = false;
          board = await adminRequest("/api/kitchen/orders", kitchenBoardSchema);
        } while (loadDirty.current);
        applyBoard(board);
        return board;
      } catch {
        setState("error");
        return undefined;
      } finally {
        loadInFlight.current = null;
      }
    })();
    loadInFlight.current = task;
    return task;
  }, [applyBoard]);

  useEffect(() => {
    const timer = window.setTimeout(() => void load(), 0);
    return () => window.clearTimeout(timer);
  }, [load]);

  const changed = useCallback((event: KitchenEventHint) => {
    const current = ordersRef.current.find((order) => order.id === event.orderId);
    if (current && event.version <= current.version) return;
    const previousHint = latestEvents.current.get(event.orderId);
    if (previousHint && event.version <= previousHint.version) return;

    latestEvents.current.set(event.orderId, event);
    if (loadInFlight.current) loadDirty.current = true;
    if (!current) {
      void load();
      return;
    }

    const focusIndex = readyActionIndex(event.orderId);
    const restoreFocus = document.activeElement === document.querySelector(`[data-order-action="${event.orderId}"]`);
    let next: KitchenOrder[];
    if (event.status === "COMPLETED") {
      next = ordersRef.current.filter((order) => order.id !== event.orderId);
    } else {
      const status: KitchenOrder["status"] = event.status;
      next = ordersRef.current.map((order) => order.id === event.orderId
        ? { ...order, status, version: event.version }
        : order);
    }
    ordersRef.current = next;
    setOrders(next);

    if (event.status === "COMPLETED") {
      const refreshed = truncatedRef.current ? load() : Promise.resolve(undefined);
      if (restoreFocus) void refreshed.then(() => focusReadyAfterRemoval(focusIndex));
    }
  }, [load]);

  const connection = useKitchenEvents(load, changed);

  async function advance(order: KitchenOrder, target: string) {
    const focusIndex = readyActionIndex(order.id);
    setBusyId(order.id);
    try {
      const response = await fetch(`/api/kitchen/orders/${order.id}/transitions`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ expectedVersion: order.version, targetStatus: target }),
      });
      if (!response.ok) {
        if (response.status !== 409) throw new AdminApiError(response.status);
        const board = await load();
        if (board?.orders.some((item) => item.id === order.id)) focusOrderAction(order.id);
        else focusReadyAfterRemoval(focusIndex);
      } else if (target === "COMPLETED") {
        const next = ordersRef.current.filter((item) => item.id !== order.id);
        ordersRef.current = next;
        setOrders(next);
        if (truncatedRef.current) await load();
        focusReadyAfterRemoval(focusIndex);
      } else {
        const data: unknown = await response.json();
        const parsed = kitchenOrderSchema.safeParse(data);
        if (!parsed.success) throw new AdminApiError(502);
        const next = ordersRef.current.map((item) => item.id === order.id
          ? (item.version > parsed.data.version ? item : parsed.data)
          : item);
        ordersRef.current = next;
        setOrders(next);
        focusOrderAction(order.id);
      }
    } catch {
      setState("error");
    } finally {
      setBusyId(undefined);
    }
  }

  async function toggleSound() {
    if (soundEnabled.current) {
      soundEnabled.current = false;
      setSound(false);
      const context = audioContext.current;
      audioContext.current = null;
      if (context) await context.close().catch(() => undefined);
      return;
    }

    const AudioContextClass = window.AudioContext;
    if (!AudioContextClass) return;
    const context = new AudioContextClass();
    audioContext.current = context;
    try {
      if (context.state === "suspended") await context.resume();
      soundEnabled.current = true;
      setSound(true);
      playNotification();
    } catch {
      audioContext.current = null;
      await context.close().catch(() => undefined);
    }
  }

  return (
    <section className="qk-board" aria-labelledby="kitchen-heading">
      <div className="qk-heading">
        <div>
          <h1 id="kitchen-heading" className="qs-page__title">Kitchen</h1>
          <p>Paid orders update live. Work each ticket in order.</p>
        </div>
        <button type="button" aria-pressed={sound} onClick={() => void toggleSound()}>
          {sound ? "New-order sound on" : "Turn on new-order sound"}
        </button>
      </div>
      {connection === "reconnecting" && (
        <p className="qk-reconnect" role="status">Connection lost. Reconnecting and refreshing orders…</p>
      )}
      {truncated && (
        <p className="qk-warning" role="alert">
          This snapshot was limited to 300 orders. Complete visible orders while the board refreshes.
        </p>
      )}
      {state === "loading" && <p role="status">Loading kitchen orders…</p>}
      {state === "error" && (
        <div className="qa-state" role="alert">
          <p>We couldn&apos;t load kitchen orders.</p>
          <button type="button" onClick={() => { setState("loading"); void load(); }}>Try again</button>
        </div>
      )}
      {state === "ready" && orders.length === 0 && (
        <p className="qa-state" tabIndex={-1} data-ready-focus-fallback>No paid orders are waiting.</p>
      )}
      {state === "ready" && orders.length > 0 && (
        <div className="qk-columns">
          <OrderColumn
            title="New"
            orders={orders.filter((order) => order.status === "NEW")}
            busyId={busyId}
            onAdvance={advance}
          />
          <OrderColumn
            title="Preparing"
            orders={orders.filter((order) => order.status === "ACCEPTED" || order.status === "PREPARING")}
            busyId={busyId}
            onAdvance={advance}
          />
          <OrderColumn
            title="Ready"
            orders={orders.filter((order) => order.status === "READY")}
            busyId={busyId}
            onAdvance={advance}
          />
        </div>
      )}
    </section>
  );
}
