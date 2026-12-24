"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import { errorCodeOf } from "./device-transport";
import type { PrintDocument } from "./print-view";

/** How long one printed document keeps the print frame before the next job may load. */
export const PRINT_SETTLE_MS = 4_000;

/**
 * One thing to print. A browser task loads a page in the hidden frame, which prints itself; a device task is a
 * byte stream written straight to a paired printer. Both go through the one queue, so a receipt and five kitchen
 * tickets arriving together cannot stack six print dialogs.
 */
export type PrintTask =
  | { transport: "BROWSER"; src: string }
  | {
    transport: "DEVICE";
    document: PrintDocument;
    /** What the device did, once it is known. It is what the caller reports to the print job. */
    onSettled?: (result: { state: "PRINTED" | "FAILED"; errorCode?: string }) => void;
  };

/** A task with the identity the frame is keyed by, so the same page printing twice is two loads. */
export interface QueuedPrint {
  id: number;
  task: PrintTask;
}

export interface PrintQueue {
  /** Adds one task to the back of the queue and answers its job id. */
  enqueue(task: PrintTask): number;
  /**
   * Points the queue at the paired device, or at none. It is set after construction because a device is paired
   * while the screen is open, and rebuilding the queue would drop whatever is waiting in it.
   */
  setSender(send?: (document: PrintDocument) => Promise<void>): void;
  /** The browser task holding the frame right now, or undefined when nothing is. */
  frame(): QueuedPrint | undefined;
  /** How many tasks are still waiting, the one printing excluded. */
  waiting(): number;
  /**
   * Frees the frame once the browser has had the document for {@link PRINT_SETTLE_MS}. The browser tells a page
   * nothing about its own print dialog, so the frame keeps its slot for a few seconds after it loads rather than
   * being replaced under an open dialog.
   */
  release(): void;
  /** Drops everything waiting and frees the frame. A screen does this when it unmounts. */
  reset(): void;
  subscribe(listener: () => void): () => void;
}

/**
 * The print queue, framework-free: one FIFO, one slot, one settle timer. It is the kitchen board's own queue,
 * lifted out of the component so receipts and kitchen tickets share exactly one printing stack rather than
 * growing a second, incompatible one.
 *
 * @param send writes a device task to the paired printer. A queue created without one treats every device task
 *        as unprintable and reports it, which is what a screen with no pairing wants.
 */
export function createPrintQueue(options: {
  send?: (document: PrintDocument) => Promise<void>;
  settleMs?: number;
} = {}): PrintQueue {
  const settleMs = options.settleMs ?? PRINT_SETTLE_MS;
  let sender = options.send;
  const listeners = new Set<() => void>();
  const pending: QueuedPrint[] = [];
  let printing = false;
  let held: QueuedPrint | undefined;
  let nextId = 0;
  let timer: number | undefined;

  const announce = () => { listeners.forEach((listener) => listener()); };

  function pump(): void {
    if (printing) return;
    const next = pending.shift();
    if (!next) return;
    printing = true;
    if (next.task.transport === "BROWSER") {
      held = next;
      announce();
      return;
    }
    const task = next.task;
    const write = sender?.(task.document) ?? Promise.reject(new Error("No printer is paired."));
    void write
      .then(() => task.onSettled?.({ state: "PRINTED" }))
      .catch((error: unknown) => task.onSettled?.({ state: "FAILED", errorCode: errorCodeOf(error) }))
      .finally(() => { printing = false; announce(); pump(); });
    announce();
  }

  return {
    enqueue(task) {
      nextId += 1;
      pending.push({ id: nextId, task });
      pump();
      return nextId;
    },
    setSender(send) {
      sender = send;
    },
    frame: () => held,
    waiting: () => pending.length,
    release() {
      if (timer !== undefined) window.clearTimeout(timer);
      timer = window.setTimeout(() => {
        timer = undefined;
        printing = false;
        held = undefined;
        announce();
        pump();
      }, settleMs);
    },
    reset() {
      if (timer !== undefined) window.clearTimeout(timer);
      timer = undefined;
      pending.length = 0;
      printing = false;
      held = undefined;
      announce();
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
  };
}

/**
 * The same queue for a React screen: the frame it is holding, and the two calls that put work in and let it go.
 * The queue itself lives outside React, so a re-render never loses a job that is mid-print.
 */
export function usePrintQueue(send?: (document: PrintDocument) => Promise<void>): {
  frame: QueuedPrint | undefined;
  waiting: number;
  enqueue: (task: PrintTask) => number;
  release: () => void;
  reset: () => void;
} {
  const [, setTick] = useState(0);
  // Built once and pointed at the device afterwards, so pairing one while the screen is open never rebuilds the
  // queue and drops a job already waiting in it.
  const queue = useMemo(() => createPrintQueue(), []);

  useEffect(() => { queue.setSender(send); }, [queue, send]);

  useEffect(() => {
    const unsubscribe = queue.subscribe(() => setTick((count) => count + 1));
    return () => { unsubscribe(); queue.reset(); };
  }, [queue]);

  return {
    frame: queue.frame(),
    waiting: queue.waiting(),
    enqueue: useCallback((task: PrintTask) => queue.enqueue(task), [queue]),
    release: useCallback(() => queue.release(), [queue]),
    reset: useCallback(() => queue.reset(), [queue]),
  };
}
