"use client";

import { Lightbulb, RefreshCw, Search, WifiOff } from "lucide-react";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { kitchenBoardSchema, kitchenOrderSchema } from "./kitchen-schema";
import type { KitchenBoardSnapshot, KitchenEventHint, KitchenOrder } from "./kitchen-schema";
import { KitchenSummary } from "./KitchenSummary";
import { KitchenWorkspaceHeader } from "./KitchenWorkspaceHeader";
import { OrderColumn } from "./OrderColumn";
import { lastUpdatedLabel, matchesKitchenOrder, stageFor } from "./kitchen-view";
import type { FulfillmentFilter, KitchenStage } from "./kitchen-view";
import { useKitchenEvents } from "./useKitchenEvents";

let sessionSoundPreference = false;
type ViewState = "loading" | "ready" | "error";

const stageLabels: Record<string, string> = {
  ACCEPTED: "Preparing",
  PREPARING: "Preparing",
  READY: "Ready to serve",
  COMPLETED: "Served",
};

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
  const boardRef = useRef<HTMLElement>(null);
  const [orders, setOrders] = useState<KitchenOrder[]>([]);
  const [truncated, setTruncated] = useState(false);
  const [state, setState] = useState<ViewState>("loading");
  const [busyId, setBusyId] = useState<string>();
  const [sound, setSound] = useState(sessionSoundPreference);
  const [query, setQuery] = useState("");
  const [fulfillment, setFulfillment] = useState<FulfillmentFilter>("all");
  const [selectedStage, setSelectedStage] = useState<KitchenStage>("new");
  const [now, setNow] = useState(() => Date.now());
  const [lastUpdatedAt, setLastUpdatedAt] = useState<number | null>(null);
  const [fullscreen, setFullscreen] = useState(false);
  const [announcement, setAnnouncement] = useState("");
  const [recentIds, setRecentIds] = useState<ReadonlySet<string>>(new Set());
  const [refreshError, setRefreshError] = useState(false);
  const [updateError, setUpdateError] = useState<{ order: KitchenOrder; target: string } | null>(null);

  const ordersRef = useRef<KitchenOrder[]>([]);
  const truncatedRef = useRef(false);
  const knownIds = useRef(new Set<string>());
  const loaded = useRef(false);
  const latestEvents = useRef(new Map<string, KitchenEventHint>());
  const loadInFlight = useRef<Promise<KitchenBoardSnapshot | undefined> | null>(null);
  const loadDirty = useRef(false);
  const soundEnabled = useRef(sessionSoundPreference);
  const audioContext = useRef<AudioContext | null>(null);
  const inFlight = useRef(new Set<string>());
  const recentTimer = useRef<number | undefined>(undefined);

  const playNotification = useCallback(() => {
    const context = audioContext.current;
    if (!context || context.state !== "running") return;
    const oscillator = context.createOscillator();
    oscillator.connect(context.destination);
    oscillator.start();
    oscillator.stop(context.currentTime + 0.08);
  }, []);

  const ensureAudio = useCallback(async () => {
    const AudioContextClass = window.AudioContext;
    if (!AudioContextClass) return false;
    let context = audioContext.current;
    if (!context) {
      context = new AudioContextClass();
      audioContext.current = context;
    }
    try {
      if (context.state === "suspended") await context.resume();
      return context.state === "running";
    } catch {
      audioContext.current = null;
      await context.close().catch(() => undefined);
      return false;
    }
  }, []);

  useEffect(() => {
    if (!sound || audioContext.current) return;
    const unlock = () => { void ensureAudio(); };
    window.addEventListener("pointerdown", unlock, { once: true });
    window.addEventListener("keydown", unlock, { once: true });
    return () => {
      window.removeEventListener("pointerdown", unlock);
      window.removeEventListener("keydown", unlock);
    };
  }, [ensureAudio, sound]);

  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 30_000);
    return () => window.clearInterval(timer);
  }, []);

  useEffect(() => {
    const onFullscreen = () => setFullscreen(document.fullscreenElement === boardRef.current);
    document.addEventListener("fullscreenchange", onFullscreen);
    return () => document.removeEventListener("fullscreenchange", onFullscreen);
  }, []);

  useEffect(() => () => {
    soundEnabled.current = false;
    if (recentTimer.current) window.clearTimeout(recentTimer.current);
    const context = audioContext.current;
    audioContext.current = null;
    if (context) void context.close().catch(() => undefined);
  }, []);

  const markRecent = useCallback((ids: string[]) => {
    if (ids.length === 0) return;
    setRecentIds(new Set(ids));
    if (recentTimer.current) window.clearTimeout(recentTimer.current);
    recentTimer.current = window.setTimeout(() => setRecentIds(new Set()), 5_000);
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

    const arrivals = loaded.current
      ? reconciled.filter((order) => order.status === "NEW" && !knownIds.current.has(order.id))
      : [];
    if (soundEnabled.current && arrivals.length > 0) playNotification();
    if (arrivals.length > 0) {
      markRecent(arrivals.map((order) => order.id));
      setAnnouncement(arrivals.length === 1
        ? `New order ${arrivals[0].orderNumber} arrived`
        : `${arrivals.length} new orders arrived`);
    }

    knownIds.current = new Set(reconciled.map((order) => order.id));
    ordersRef.current = reconciled;
    truncatedRef.current = board.truncated;
    setOrders(reconciled);
    setTruncated(board.truncated);
    setState("ready");
    setRefreshError(false);
    const updated = Date.now();
    setLastUpdatedAt(updated);
    setNow(updated);
    loaded.current = true;
  }, [markRecent, playNotification]);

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
        if (loaded.current) setRefreshError(true);
        else setState("error");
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
    setLastUpdatedAt(Date.now());

    if (event.status === "COMPLETED") {
      const refreshed = truncatedRef.current ? load() : Promise.resolve(undefined);
      if (restoreFocus) void refreshed.then(() => focusReadyAfterRemoval(focusIndex));
    }
  }, [load]);

  const connection = useKitchenEvents(load, changed);

  const advance = useCallback(async (order: KitchenOrder, target: string) => {
    if (inFlight.current.has(order.id)) return;
    inFlight.current.add(order.id);
    const focusIndex = readyActionIndex(order.id);
    setBusyId(order.id);
    setUpdateError(null);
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
        return;
      }

      if (target === "COMPLETED") {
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
      setAnnouncement(`Order ${order.orderNumber} moved to ${stageLabels[target] ?? target}`);
      setLastUpdatedAt(Date.now());
    } catch {
      setUpdateError({ order, target });
    } finally {
      inFlight.current.delete(order.id);
      setBusyId(undefined);
    }
  }, [load]);

  async function toggleSound() {
    if (soundEnabled.current) {
      soundEnabled.current = false;
      sessionSoundPreference = false;
      setSound(false);
      const context = audioContext.current;
      audioContext.current = null;
      if (context) await context.close().catch(() => undefined);
      return;
    }

    soundEnabled.current = true;
    sessionSoundPreference = true;
    setSound(true);
    if (await ensureAudio()) playNotification();
  }

  async function toggleFullscreen() {
    try {
      if (document.fullscreenElement) await document.exitFullscreen();
      else await boardRef.current?.requestFullscreen();
    } catch {
      // Fullscreen permission and availability are browser-controlled.
    }
  }

  const visibleOrders = useMemo(
    () => orders.filter((order) => matchesKitchenOrder(order, query, fulfillment)),
    [fulfillment, orders, query],
  );
  const byStage = useMemo(() => ({
    new: visibleOrders.filter((order) => stageFor(order) === "new"),
    preparing: visibleOrders.filter((order) => stageFor(order) === "preparing"),
    ready: visibleOrders.filter((order) => stageFor(order) === "ready"),
  }), [visibleOrders]);
  const counts = { new: byStage.new.length, preparing: byStage.preparing.length, ready: byStage.ready.length };
  const transitionsDisabled = connection === "offline" || connection === "reconnecting";

  return (
    <section ref={boardRef} className="qk-board" aria-labelledby="kitchen-heading">
      <KitchenWorkspaceHeader
        connection={connection}
        updatedLabel={lastUpdatedLabel(lastUpdatedAt, now)}
        soundEnabled={sound}
        fullscreen={fullscreen}
        onToggleSound={() => void toggleSound()}
        onToggleFullscreen={() => void toggleFullscreen()}
        onJumpToNew={() => document.getElementById("column-new")?.focus()}
      />

      <p className="qk-sr-live" aria-live="polite" aria-atomic="true">{announcement}</p>

      {connection === "offline" && (
        <div className="qk-connection qk-connection--offline" role="alert">
          <WifiOff aria-hidden="true" />
          <span><strong>Kitchen is offline</strong> New orders and status updates may be delayed.</span>
        </div>
      )}
      {connection === "reconnecting" && (
        <div className="qk-connection" role="status">
          <RefreshCw className="qk-spin" aria-hidden="true" />
          <span><strong>Reconnecting to kitchen updates...</strong> Status changes are paused until the connection returns.</span>
        </div>
      )}
      {refreshError && (
        <div className="qk-connection qk-connection--error" role="alert">
          <span><strong>Kitchen updates could not be refreshed.</strong> The current tickets remain visible.</span>
          <button type="button" onClick={() => void load()}><RefreshCw aria-hidden="true" /> Retry</button>
        </div>
      )}
      {updateError && (
        <div className="qk-connection qk-connection--error" role="alert">
          <span><strong>Order status could not be updated.</strong> The order remains in its original stage.</span>
          <button type="button" onClick={() => void advance(updateError.order, updateError.target)}>
            <RefreshCw aria-hidden="true" /> Retry
          </button>
        </div>
      )}
      {truncated && (
        <p className="qk-warning" role="alert">
          This board is showing the 300 longest-waiting orders. Complete visible orders while the board refreshes.
        </p>
      )}

      {state === "loading" && (
        <div className="qk-loading" role="status" aria-busy="true" aria-label="Loading kitchen orders">
          <span /><span /><span />
        </div>
      )}

      {state === "error" && (
        <div className="qk-load-error" role="alert">
          <h2>Kitchen orders could not be loaded</h2>
          <p>Check the connection, then try again.</p>
          <button type="button" onClick={() => { setState("loading"); void load(); }}>
            <RefreshCw aria-hidden="true" /> Retry
          </button>
        </div>
      )}

      {state === "ready" && (
        <>
          <KitchenSummary counts={counts} selectedStage={selectedStage} onSelectStage={setSelectedStage} />

          <div className="qk-toolbar" role="search">
            <label className="qk-search">
              <span className="qk-sr-only">Search kitchen orders</span>
              <Search aria-hidden="true" />
              <input
                type="search"
                aria-label="Search kitchen orders"
                placeholder="Search order or table..."
                value={query}
                onChange={(event) => setQuery(event.target.value)}
              />
            </label>
            <div className="qk-filters" aria-label="Filter by fulfillment type">
              {([
                ["all", "All orders"],
                ["dine-in", "Dine-in"],
                ["takeaway", "Takeaway"],
              ] as const).map(([value, label]) => (
                <button
                  key={value}
                  type="button"
                  aria-pressed={fulfillment === value}
                  onClick={() => setFulfillment(value)}
                >
                  {label}
                </button>
              ))}
            </div>
          </div>

          <div className="qk-stage-tabs" role="tablist" aria-label="Kitchen stages">
            {([
              ["new", "New"],
              ["preparing", "Preparing"],
              ["ready", "Ready"],
            ] as const).map(([stage, label]) => (
              <button
                key={stage}
                id={`stage-tab-${stage}`}
                type="button"
                role="tab"
                aria-selected={selectedStage === stage}
                aria-controls={`kitchen-stage-${stage}`}
                onClick={() => setSelectedStage(stage)}
              >
                {label} <span>{counts[stage]}</span>
              </button>
            ))}
          </div>

          <div className="qk-columns">
            {(["new", "preparing", "ready"] as const).map((stage) => (
              <OrderColumn
                key={stage}
                stage={stage}
                orders={byStage[stage]}
                busyId={busyId}
                transitionsDisabled={transitionsDisabled}
                selected={selectedStage === stage}
                now={now}
                recentIds={recentIds}
                onAdvance={(order, target) => void advance(order, target)}
              />
            ))}
          </div>

          <aside className="qk-help">
            <Lightbulb aria-hidden="true" />
            <p>Only confirmed, paid orders appear here. New orders arrive automatically.</p>
          </aside>
        </>
      )}
    </section>
  );
}
