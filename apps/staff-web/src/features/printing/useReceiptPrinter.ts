"use client";

import { useCallback, useEffect, useState } from "react";
import { adminRequestOrNone } from "../shared/admin-api";
import { currentShiftViewSchema } from "../shift/shift-schema";
import { pairedPrinter, readPaper } from "./device-transport";
import type { PairedPrinter } from "./device-transport";
import { listPrinters } from "./print-api";
import type { PrinterPaper, RegisterPrinter } from "./print-view";

/**
 * The printer this terminal prints receipts on: the drawer it is working, the pairing that drawer has, and the
 * device this browser is already allowed to use.
 *
 * <p>None of the three is required. A terminal with no open shift has no drawer, a drawer with no pairing has no
 * configured printer, and a browser with no granted device prints through its own dialog — which is the declared
 * fallback, not a failure. Every receipt path therefore prints either way, and only the audited part of it, the
 * print record, is mandatory.
 */
export interface ReceiptPrinter {
  /** The drawer this terminal is working, or undefined when no shift is open on it. */
  registerId?: string;
  /** The register's receipt printer, or undefined when none is paired to it. */
  printer?: RegisterPrinter;
  /** The device this browser may write to, or undefined when none has been allowed. */
  device?: PairedPrinter;
  /** The roll width to build bytes for: the pairing's, or this device's own choice. */
  paper: PrinterPaper;
  /** Whether the three lookups have finished, so a screen does not flash "no printer" while reading. */
  ready: boolean;
  /** Reads all three again, which the settings screen does after pairing a device. */
  refresh: () => void;
}

export function useReceiptPrinter(): ReceiptPrinter {
  const [registerId, setRegisterId] = useState<string>();
  const [printer, setPrinter] = useState<RegisterPrinter>();
  const [device, setDevice] = useState<PairedPrinter>();
  const [paper, setPaper] = useState<PrinterPaper>("80MM");
  const [ready, setReady] = useState(false);
  const [attempt, setAttempt] = useState(0);

  const refresh = useCallback(() => setAttempt((count) => count + 1), []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      void (async () => {
        try {
          const current = await adminRequestOrNone("/api/shifts/current", currentShiftViewSchema, { signal: controller.signal });
          const drawer = current?.shift.registerId;
          if (controller.signal.aborted) return;
          setRegisterId(drawer);
          const paired = drawer
            ? (await listPrinters(drawer, controller.signal)).find((item) => item.active && item.role === "RECEIPT")
            : undefined;
          if (controller.signal.aborted) return;
          setPrinter(paired);
          setPaper(paired?.paper ?? readPaper());
        } catch {
          // A terminal that cannot read its drawer still prints through the browser, which is the fallback this
          // product declares rather than an error a cashier has to clear.
        }
        const granted = await pairedPrinter().catch(() => undefined);
        if (controller.signal.aborted) return;
        setDevice(granted);
        setReady(true);
      })();
    }, 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [attempt]);

  return { registerId, printer, device, paper, ready, refresh };
}
