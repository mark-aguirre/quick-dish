"use client";

import { useEffect, useState } from "react";
import { adminRequestOrNone } from "../shared/admin-api";
import { currentShiftViewSchema } from "../shift/shift-schema";
import { TileIcon } from "./TileIcon";

type PillState = "checking" | "open" | "closed" | "unknown";

const LABELS: Readonly<Record<PillState, string>> = {
  checking: "Checking shift",
  open: "Shift open",
  closed: "No shift open",
  unknown: "Shift unknown",
};

/**
 * The drawer's real state, read from the same `GET /shifts/current` the shift screen uses: a 204 there means no
 * drawer is open, which is a fact about the counter rather than a failure. A request that cannot be answered says
 * so instead of claiming the shift is closed, because the two need different things from the cashier.
 */
export function ShiftStatusPill() {
  const [state, setState] = useState<PillState>("checking");

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      void adminRequestOrNone("/api/shifts/current", currentShiftViewSchema, { signal: controller.signal })
        .then((current) => setState(current?.shift.status === "OPEN" ? "open" : "closed"))
        .catch((error: unknown) => {
          if (!(error instanceof Error && error.name === "AbortError")) setState("unknown");
        });
    }, 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, []);

  return (
    <p className={`qh-shift qh-shift--${state}`} role="status" aria-live="polite">
      {state === "open" ? <TileIcon name="shift-open" size={20} /> : <span className="qh-shift__dot" aria-hidden="true" />}
      {LABELS[state]}
    </p>
  );
}
