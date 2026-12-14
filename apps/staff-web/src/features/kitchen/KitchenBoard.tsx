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
import { useCompletionGracePeriod, type PendingCompletion } from "./useCompletionGracePeriod";
import { useKitchenEvents } from "./useKitchenEvents";

let sessionSoundPreference = false;
type ViewState = "loading" | "ready" | "error";

/**
 * A status that is not a kitchen board status: the server's OrderStatus.isOnKitchenBoard, client side. One
 * predicate serves all four places that decide an order has left the board, so a cancelled ticket cannot stay on
 * a screen because one comparison was missed. For any status other than CANCELLED it is the old comparison.
 */
const leavesBoard = (status: KitchenEventHint["status"]): status is "COMPLETED" | "CANCELLED" =>
  status === "COMPLETED" || status === "CANCELLED";

const stageLabels: Record<string, string> = {
  PREPARING: "Preparing",
  COMPLETED: "Completed",
};

function preparingActionIndex(orderId: string) {
  return Array.from(document.querySelectorAll<HTMLElement>('[data-kitchen-column="preparing"] [data-order-action]'))
    .findIndex((action) => action.dataset.orderAction === orderId);
}

function focusOrderAction(orderId: string) {
  window.setTimeout(() => {
    document.querySelector<HTMLButtonElement>(`[data-order-action="${orderId}"]`)?.focus();
  }, 0);
}

function focusPreparingAfterRemoval(previousIndex: number) {
  window.setTimeout(() => {
    const actions = Array.from(
      document.querySelectorAll<HTMLButtonElement>('[data-kitchen-column="preparing"] [data-order-action]'),
    );
    const next = actions[Math.min(Math.max(previousIndex, 0), actions.length - 1)];
    const fallback = document.querySelector<HTMLElement>("[data-preparing-focus-fallback]")
      ?? document.getElementById("column-preparing");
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
  const commitCompletionRef = useRef<(completion: PendingCompletion) => void>(() => undefined);
  const pendingCompletionsRef = useRef<readonly PendingCompletion[]>([]);
  const {
    pending: pendingCompletions,
    schedule: scheduleCompletion,
    undo: undoScheduledCompletion,
    settle: settleScheduledCompletion,
    isPending: isCompletionPending,
  } = useCompletionGracePeriod((completion) => commitCompletionRef.current(completion));

  useEffect(() => {
    pendingCompletionsRef.current = pendingCompletions;
  }, [pendingCompletions]);

  useEffect(() => () => {
    const completions = pendingCompletionsRef.current;
    pendingCompletionsRef.current = [];
    completions.forEach(({ order }) => {
      void fetch(`/api/kitchen/orders/${order.id}/transitions`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ expectedVersion: order.version, targetStatus: "COMPLETED" }),
        keepalive: true,
      }).catch(() => undefined);
    });
  }, []);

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

  const restoreCompletion = useCallback((completion: PendingCompletion) => {
    if (ordersRef.current.some((order) => order.id === completion.order.id)) return;
    const next = [...ordersRef.current];
    const index = Math.min(Math.max(completion.originalIndex, 0), next.length);
    next.splice(index, 0, completion.order);
    ordersRef.current = next;
    setOrders(next);
    focusOrderAction(completion.order.id);
  }, []);

  const applyBoard = useCallback((board: KitchenBoardSnapshot) => {
    const currentById = new Map(ordersRef.current.map((order) => [order.id, order]));
    const reconciled = board.orders.flatMap((snapshot) => {
      if (isCompletionPending(snapshot.id)) return [];
      const hint = latestEvents.current.get(snapshot.id);
      if (hint && hint.version > snapshot.version) {
        if (leavesBoard(hint.status)) return [];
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
  }, [isCompletionPending, markRecent, playNotification]);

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
    const pendingCompletion = isCompletionPending(event.orderId);
    const current = ordersRef.current.find((order) => order.id === event.orderId);
    if (current && event.version <= current.version) return;
    const previousHint = latestEvents.current.get(event.orderId);
    if (previousHint && event.version <= previousHint.version) return;

    latestEvents.current.set(event.orderId, event);
    if (loadInFlight.current) loadDirty.current = true;
    // A cancel while a completion is queued settles that completion without restoring the ticket: the cook has
    // already tapped twice, the order is terminal, and the queued completion would earn a 409 nobody can act on.
    if (pendingCompletion && leavesBoard(event.status)) {
      const queued = pendingCompletionsRef.current.find((completion) => completion.order.id === event.orderId)?.order;
      settleScheduledCompletion(event.orderId);
      if (event.status === "CANCELLED" && queued) setAnnouncement(`Order ${queued.orderNumber} was cancelled.`);
      setLastUpdatedAt(Date.now());
      if (truncatedRef.current) void load();
      return;
    }
    if (!current) {
      void load();
      return;
    }

    const focusIndex = preparingActionIndex(event.orderId);
    const restoreFocus = document.activeElement === document.querySelector(`[data-order-action="${event.orderId}"]`);
    let next: KitchenOrder[];
    if (leavesBoard(event.status)) {
      next = ordersRef.current.filter((order) => order.id !== event.orderId);
      if (event.status === "CANCELLED") setAnnouncement(`Order ${current.orderNumber} was cancelled.`);
    } else {
      const status: KitchenOrder["status"] = event.status;
      next = ordersRef.current.map((order) => order.id === event.orderId
        ? { ...order, status, version: event.version }
        : order);
    }
    ordersRef.current = next;
    setOrders(next);
    setLastUpdatedAt(Date.now());

    if (leavesBoard(event.status)) {
      const refreshed = truncatedRef.current ? load() : Promise.resolve(undefined);
      if (restoreFocus) void refreshed.then(() => focusPreparingAfterRemoval(focusIndex));
    }
  }, [isCompletionPending, load, settleScheduledCompletion]);

  const connection = useKitchenEvents(load, changed);

  const advance = useCallback(async (
    order: KitchenOrder,
    target: string,
    pendingCompletion?: PendingCompletion,
  ) => {
    if (inFlight.current.has(order.id)) return;
    inFlight.current.add(order.id);
    const focusIndex = preparingActionIndex(order.id);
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
        if (!board && pendingCompletion) {
          restoreCompletion(pendingCompletion);
          return;
        }
        if (board?.orders.some((item) => item.id === order.id)) focusOrderAction(order.id);
        else focusPreparingAfterRemoval(focusIndex);
        return;
      }

      if (target === "COMPLETED") {
        const next = ordersRef.current.filter((item) => item.id !== order.id);
        ordersRef.current = next;
        setOrders(next);
        if (truncatedRef.current) await load();
        if (!pendingCompletion) focusPreparingAfterRemoval(focusIndex);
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
      if (pendingCompletion) restoreCompletion(pendingCompletion);
      setUpdateError({ order, target });
    } finally {
      inFlight.current.delete(order.id);
      setBusyId(undefined);
    }
  }, [load, restoreCompletion]);

  useEffect(() => {
    commitCompletionRef.current = (completion) => {
      void advance(completion.order, "COMPLETED", completion);
    };
  }, [advance]);

  const beginCompletion = useCallback((order: KitchenOrder) => {
    if (inFlight.current.has(order.id) || isCompletionPending(order.id)) return;
    const originalIndex = ordersRef.current.findIndex((item) => item.id === order.id);
    if (originalIndex < 0) return;
    const focusIndex = preparingActionIndex(order.id);
    const next = ordersRef.current.filter((item) => item.id !== order.id);
    ordersRef.current = next;
    setOrders(next);
    setUpdateError(null);
    scheduleCompletion(order, originalIndex);
    setAnnouncement(`Order ${order.orderNumber} will complete shortly`);
    focusPreparingAfterRemoval(focusIndex);
  }, [isCompletionPending, scheduleCompletion]);

  const undoCompletion = useCallback((orderId: string) => {
    const completion = undoScheduledCompletion(orderId);
    if (!completion) return;
    restoreCompletion(completion);
    setAnnouncement(`Completion canceled for order ${completion.order.orderNumber}.`);
  }, [restoreCompletion, undoScheduledCompletion]);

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
  }), [visibleOrders]);
  const counts = { new: byStage.new.length, preparing: byStage.preparing.length };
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
          <span /><span />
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
            {(["new", "preparing"] as const).map((stage) => (
              <OrderColumn
                key={stage}
                stage={stage}
                orders={byStage[stage]}
                busyId={busyId}
                transitionsDisabled={transitionsDisabled}
                selected={selectedStage === stage}
                now={now}
                recentIds={recentIds}
                onAdvance={(order, target) => {
                  if (target === "COMPLETED") beginCompletion(order);
                  else void advance(order, target);
                }}
              />
            ))}
          </div>

          {pendingCompletions.length > 0 && (
            <div className="qk-completion-notices" aria-label="Pending order completions" aria-live="polite">
              {pendingCompletions.map((completion) => {
                const number = completion.order.orderNumber.startsWith("#")
                  ? completion.order.orderNumber
                  : `#${completion.order.orderNumber}`;
                return (
                  <div className="qk-completion-notice" key={completion.order.id}>
                    <span>Order {number} will complete shortly.</span>
                    <button
                      type="button"
                      onClick={() => undoCompletion(completion.order.id)}
                      aria-label={`Undo completion for ${completion.order.orderNumber}`}
                    >
                      Undo
                    </button>
                  </div>
                );
              })}
            </div>
          )}

          <aside className="qk-help">
            <Lightbulb aria-hidden="true" />
            <p>Only confirmed, paid orders appear here. New orders arrive automatically.</p>
          </aside>
        </>
      )}
    </section>
  );
}
