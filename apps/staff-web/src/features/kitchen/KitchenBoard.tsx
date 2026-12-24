"use client";

import { Lightbulb, RefreshCw, Search, WifiOff } from "lucide-react";
import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import {
  ALL_STATIONS,
  DEFAULT_STATION,
  prefsSnapshot,
  serverPrefsSnapshot,
  subscribePrefs,
  ticketHref,
  writePrefs,
  type KitchenPrefs,
  type PaperSize,
  type StationFilter,
} from "./kitchen-prefs";
import { kitchenBoardSchema, kitchenStationListSchema, kitchenTicketOrderSchema } from "./kitchen-schema";
import type {
  KitchenBoardSnapshot,
  KitchenEventHint,
  KitchenOrder,
  KitchenStation,
  KitchenTicketOrder,
} from "./kitchen-schema";
import { KitchenSummary } from "./KitchenSummary";
import { KitchenWorkspaceHeader } from "./KitchenWorkspaceHeader";
import { OrderColumn } from "./OrderColumn";
import {
  boardStations,
  KITCHEN_BOARD_NAME,
  lastUpdatedLabel,
  matchesKitchenOrder,
  servesStation,
  stageFor,
  ticketSelector,
  ticketsOf,
  transitionKey,
} from "./kitchen-view";
import type { FulfillmentFilter, KitchenStage } from "./kitchen-view";
import { useCompletionGracePeriod, type PendingCompletion } from "./useCompletionGracePeriod";
import { useKitchenAlerts } from "./useKitchenAlerts";
import { useKitchenEvents } from "./useKitchenEvents";

type ViewState = "loading" | "ready" | "error";

/** How long one auto-printed ticket keeps the print frame before the next job may load. */
const PRINT_SETTLE_MS = 4_000;

/** Units a refund has taken back across the whole order; a rise in this is what the cancellation alert reads. */
function cancelledUnits(order: KitchenOrder): number {
  return order.items.reduce((total, item) => total + item.cancelledQuantity, 0);
}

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

/**
 * The order as a board order, or nothing when it has left every board. A transition answers with the order's
 * whole view, and that view may read COMPLETED once the last of its tickets is done, which is the one status
 * no board carries.
 */
function boardOrder(order: KitchenTicketOrder): KitchenOrder | null {
  if (order.status === "COMPLETED") return null;
  return { ...order, status: order.status };
}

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
  const [busyKey, setBusyKey] = useState<string>();
  const [stations, setStations] = useState<readonly KitchenStation[]>([]);
  const [printJob, setPrintJob] = useState<{ id: number; src: string }>();
  const [query, setQuery] = useState("");
  const [fulfillment, setFulfillment] = useState<FulfillmentFilter>("all");
  const [selectedStage, setSelectedStage] = useState<KitchenStage>("new");
  const [now, setNow] = useState(() => Date.now());
  const [lastUpdatedAt, setLastUpdatedAt] = useState<number | null>(null);
  const [fullscreen, setFullscreen] = useState(false);
  const [announcement, setAnnouncement] = useState("");
  const [recentIds, setRecentIds] = useState<ReadonlySet<string>>(new Set());
  const [refreshError, setRefreshError] = useState(false);
  const [updateError, setUpdateError] = useState<
    { order: KitchenOrder; target: string; stationId: string | null } | null
  >(null);

  const ordersRef = useRef<KitchenOrder[]>([]);
  const truncatedRef = useRef(false);
  const knownIds = useRef(new Set<string>());
  const loaded = useRef(false);
  const latestEvents = useRef(new Map<string, KitchenEventHint>());
  const loadInFlight = useRef<Promise<KitchenBoardSnapshot | undefined> | null>(null);
  const loadDirty = useRef(false);
  const inFlight = useRef(new Set<string>());
  const printQueue = useRef<string[]>([]);
  const nextPrintJobId = useRef(0);
  const printing = useRef(false);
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
    completions.forEach(({ order, stationId }) => {
      void fetch(`/api/kitchen/orders/${order.id}/transitions`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          expectedVersion: order.version,
          ...ticketSelector(order, stationId),
          targetStatus: "COMPLETED",
        }),
        keepalive: true,
      }).catch(() => undefined);
    });
  }, []);

  const alerts = useKitchenAlerts();
  const { alertArrivals, alertCancelled, clearNewCount } = alerts;
  const prefs = useSyncExternalStore(subscribePrefs, prefsSnapshot, serverPrefsSnapshot);

  const applyPrefs = useCallback((change: Partial<KitchenPrefs>) => { writePrefs(change); }, []);

  // A station this device had picked that the restaurant has since removed, or that an admin has set to need no
  // ticket, falls back to every board rather than filtering the screen down to nothing a cook can see. Work
  // already on that board is still reachable there, which is why the fallback shows everything.
  useEffect(() => {
    const controller = new AbortController();
    void adminRequest("/api/kitchen/stations", kitchenStationListSchema, { signal: controller.signal })
      .then((list) => {
        setStations(list.stations);
        const selected = prefsSnapshot().stationId;
        const known = selected === ALL_STATIONS
          || selected === DEFAULT_STATION
          || boardStations(list.stations).some((station) => station.id === selected);
        if (!known) applyPrefs({ stationId: ALL_STATIONS });
      })
      .catch(() => undefined);
    return () => controller.abort();
  }, [applyPrefs]);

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
    if (recentTimer.current) window.clearTimeout(recentTimer.current);
    printQueue.current = [];
    printing.current = false;
  }, []);

  /**
   * Auto-print, one order at a time. Each job loads the ticket route in a hidden frame, which prints itself;
   * a queue stops five arrivals from stacking five dialogs. Without the browser's kiosk printing mode a
   * dialog always appears, which the header's hint says rather than pretending otherwise.
   */
  const pumpPrintQueue = useCallback(() => {
    if (printing.current) return;
    const next = printQueue.current.shift();
    if (!next) return;
    printing.current = true;
    nextPrintJobId.current += 1;
    setPrintJob({ id: nextPrintJobId.current, src: next });
  }, []);

  const enqueuePrint = useCallback((src: string) => {
    printQueue.current.push(src);
    pumpPrintQueue();
  }, [pumpPrintQueue]);

  /**
   * The next job waits for the frame that is printing. The browser tells a page nothing about its own print
   * dialog, so the frame keeps its slot for a few seconds after it loads rather than being replaced under an
   * open dialog.
   */
  const releasePrintSlot = useCallback(() => {
    window.setTimeout(() => {
      printing.current = false;
      pumpPrintQueue();
    }, PRINT_SETTLE_MS);
  }, [pumpPrintQueue]);

  const enqueuePrints = useCallback((arrivals: readonly KitchenOrder[]) => {
    const { autoPrint, stationId, paper } = prefsSnapshot();
    if (!autoPrint) return;
    for (const order of arrivals) {
      if (!servesStation(order, stationId)) continue;
      enqueuePrint(ticketHref(order.id, { station: stationId, paper, autoPrint: true }));
    }
  }, [enqueuePrint]);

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

    // Nothing alerts on the first load, nothing alerts twice: knownIds is replaced by every snapshot, so an
    // order this pass alerted on is known before the next one arrives, and an order can only move forward.
    const arrivals = loaded.current
      ? reconciled.filter((order) => order.status === "NEW" && !knownIds.current.has(order.id))
      : [];
    if (arrivals.length > 0) {
      alertArrivals(arrivals.length);
      enqueuePrints(arrivals);
      markRecent(arrivals.map((order) => order.id));
      setAnnouncement(arrivals.length === 1
        ? `New order ${arrivals[0].orderNumber} arrived`
        : `${arrivals.length} new orders arrived`);
    }

    // A refund never moves a paid order to CANCELLED, so the only signal that reaches both a staff
    // cancellation and a refund is an order's cancelled units rising. An order first seen already partly
    // refunded is not news, which is why a previous snapshot of it is required.
    const amended = reconciled.filter((order) => {
      const before = currentById.get(order.id);
      return before !== undefined && cancelledUnits(order) > cancelledUnits(before);
    });
    if (amended.length > 0) {
      alertCancelled();
      setAnnouncement(amended.length === 1
        ? `Order ${amended[0].orderNumber} was amended. Check its cancelled items.`
        : `${amended.length} orders were amended. Check their cancelled items.`);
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
  }, [alertArrivals, alertCancelled, enqueuePrints, isCompletionPending, markRecent]);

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
      if (event.status === "CANCELLED" && queued) {
        alertCancelled();
        setAnnouncement(`Order ${queued.orderNumber} was cancelled.`);
      }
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
      if (event.status === "CANCELLED") {
        alertCancelled();
        setAnnouncement(`Order ${current.orderNumber} was cancelled.`);
      }
    } else {
      // An order-level hint cannot say which ticket moved, so the board is read again rather than patched.
      // The existing coalescing turns a burst of hints into one request, not one each.
      void load();
      setLastUpdatedAt(Date.now());
      return;
    }
    ordersRef.current = next;
    setOrders(next);
    setLastUpdatedAt(Date.now());

    if (leavesBoard(event.status)) {
      const refreshed = truncatedRef.current ? load() : Promise.resolve(undefined);
      if (restoreFocus) void refreshed.then(() => focusPreparingAfterRemoval(focusIndex));
    }
  }, [alertCancelled, isCompletionPending, load, settleScheduledCompletion]);

  const connection = useKitchenEvents(load, changed);

  /**
   * Moves one ticket of one order. The board it leaves the order on follows the device's filter rather than the
   * order's status: completing the bar's ticket of an order the kitchen is still cooking must leave that order
   * on the kitchen board and on every board, so the response's own view decides what stays.
   */
  const advance = useCallback(async (
    order: KitchenOrder,
    target: string,
    stationId: string | null,
    pendingCompletion?: PendingCompletion,
  ) => {
    const key = transitionKey(order.id, stationId);
    if (inFlight.current.has(key)) return;
    inFlight.current.add(key);
    const focusIndex = preparingActionIndex(order.id);
    setBusyKey(key);
    setUpdateError(null);
    try {
      const response = await fetch(`/api/kitchen/orders/${order.id}/transitions`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          expectedVersion: order.version,
          ...ticketSelector(order, stationId),
          targetStatus: target,
        }),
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

      const data: unknown = await response.json();
      const parsed = kitchenTicketOrderSchema.safeParse(data);
      if (!parsed.success) throw new AdminApiError(502);
      const updated = boardOrder(parsed.data);
      const stays = updated !== null && servesStation(updated, prefs.stationId);
      if (stays) {
        const next = ordersRef.current.map((item) => item.id === order.id
          ? (item.version > updated.version ? item : updated)
          : item);
        ordersRef.current = next;
        setOrders(next);
        focusOrderAction(order.id);
      } else {
        const next = ordersRef.current.filter((item) => item.id !== order.id);
        ordersRef.current = next;
        setOrders(next);
        if (truncatedRef.current) await load();
        if (!pendingCompletion) focusPreparingAfterRemoval(focusIndex);
      }
      setAnnouncement(`Order ${order.orderNumber} moved to ${stageLabels[target] ?? target}`);
      setLastUpdatedAt(Date.now());
    } catch {
      if (pendingCompletion) restoreCompletion(pendingCompletion);
      setUpdateError({ order, target, stationId });
    } finally {
      inFlight.current.delete(key);
      setBusyKey(undefined);
    }
  }, [load, prefs.stationId, restoreCompletion]);

  useEffect(() => {
    commitCompletionRef.current = (completion) => {
      void advance(completion.order, "COMPLETED", completion.stationId, completion);
    };
  }, [advance]);

  const beginCompletion = useCallback((order: KitchenOrder, stationId: string | null) => {
    if (inFlight.current.has(transitionKey(order.id, stationId)) || isCompletionPending(order.id)) return;
    const originalIndex = ordersRef.current.findIndex((item) => item.id === order.id);
    if (originalIndex < 0) return;
    const focusIndex = preparingActionIndex(order.id);
    const next = ordersRef.current.filter((item) => item.id !== order.id);
    ordersRef.current = next;
    setOrders(next);
    setUpdateError(null);
    scheduleCompletion(order, originalIndex, stationId);
    setAnnouncement(`Order ${order.orderNumber} will complete shortly`);
    focusPreparingAfterRemoval(focusIndex);
  }, [isCompletionPending, scheduleCompletion]);

  const undoCompletion = useCallback((orderId: string) => {
    const completion = undoScheduledCompletion(orderId);
    if (!completion) return;
    restoreCompletion(completion);
    setAnnouncement(`Completion canceled for order ${completion.order.orderNumber}.`);
  }, [restoreCompletion, undoScheduledCompletion]);

  /** Looking at the new orders is what clears their badge and the title counter. */
  function selectStage(stage: KitchenStage) {
    setSelectedStage(stage);
    if (stage === "new") clearNewCount();
  }

  async function toggleFullscreen() {
    try {
      if (document.fullscreenElement) await document.exitFullscreen();
      else await boardRef.current?.requestFullscreen();
    } catch {
      // Fullscreen permission and availability are browser-controlled.
    }
  }

  /** The stations a device can pick as its board. A station that needs no ticket never has work to show. */
  const boards = useMemo(() => boardStations(stations), [stations]);
  const visibleOrders = useMemo(
    () => orders.filter((order) => matchesKitchenOrder(order, query, fulfillment, prefs.stationId)),
    [fulfillment, orders, prefs.stationId, query],
  );
  const byStage = useMemo(() => ({
    new: visibleOrders.filter((order) => stageFor(order, prefs.stationId) === "new"),
    preparing: visibleOrders.filter((order) => stageFor(order, prefs.stationId) === "preparing"),
  }), [prefs.stationId, visibleOrders]);
  const counts = { new: byStage.new.length, preparing: byStage.preparing.length };
  const transitionsDisabled = connection === "offline" || connection === "reconnecting";

  return (
    <section ref={boardRef} className="qk-board" aria-labelledby="kitchen-heading">
      <KitchenWorkspaceHeader
        connection={connection}
        updatedLabel={lastUpdatedLabel(lastUpdatedAt, now)}
        soundEnabled={alerts.sound}
        audioState={alerts.audioState}
        volume={alerts.volume}
        fullscreen={fullscreen}
        boards={boards}
        stationId={prefs.stationId}
        paper={prefs.paper}
        autoPrint={prefs.autoPrint}
        onToggleSound={() => void alerts.toggleSound()}
        onEnableSound={() => void alerts.enableSound()}
        onVolumeChange={alerts.setVolume}
        onToggleFullscreen={() => void toggleFullscreen()}
        onStationChange={(stationId: StationFilter) => applyPrefs({ stationId })}
        onPaperChange={(paper: PaperSize) => applyPrefs({ paper })}
        onAutoPrintChange={(autoPrint) => applyPrefs({ autoPrint })}
        onJumpToNew={() => {
          clearNewCount();
          document.getElementById("column-new")?.focus();
        }}
      />

      {printJob && (
        <iframe
          key={printJob.id}
          className="qk-print-frame"
          title="Kitchen ticket being printed"
          aria-hidden="true"
          src={printJob.src}
          onLoad={() => releasePrintSlot()}
        />
      )}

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
          <button
            type="button"
            onClick={() => void advance(updateError.order, updateError.target, updateError.stationId)}
          >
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
          <div className="qk-controls">
          <KitchenSummary counts={counts} selectedStage={selectedStage} onSelectStage={selectStage} />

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
                onClick={() => selectStage(stage)}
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
                busyKey={busyKey}
                transitionsDisabled={transitionsDisabled}
                selected={selectedStage === stage}
                now={now}
                recentIds={recentIds}
                newBadge={stage === "new" ? alerts.newCount : 0}
                showStations={stations.length > 0}
                board={prefs.stationId}
                onPrint={(order) => enqueuePrint(ticketHref(order.id, {
                  station: prefs.stationId,
                  paper: prefs.paper,
                  autoPrint: true,
                }))}
                onAdvance={(order, target, stationId) => {
                  if (target === "COMPLETED") beginCompletion(order, stationId);
                  else void advance(order, target, stationId);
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
                // Named only when the order has work on more than one board, where "order 12 will complete"
                // would not say which half of it a cook just finished.
                const boardName = ticketsOf(completion.order).length > 1
                  ? ticketsOf(completion.order)
                    .find((ticket) => ticket.stationId === completion.stationId)?.stationName ?? KITCHEN_BOARD_NAME
                  : null;
                return (
                  <div className="qk-completion-notice" key={completion.order.id}>
                    <span>
                      {boardName
                        ? `Order ${number} will complete on ${boardName} shortly.`
                        : `Order ${number} will complete shortly.`}
                    </span>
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
