"use client";

import { useDemoControlProps } from "../shared/demo";

interface AvailabilityToggleProps {
  name: string;
  available: boolean;
  busy: boolean;
  onChange: () => void;
  /** State text on the control. Defaults to the product wording, Available / Unavailable. */
  stateLabels?: { readonly on: string; readonly off: string };
  /** Accessible name of the control. Defaults to "Mark <name> unavailable" / "Make <name> available". */
  actionLabel?: string;
}

/** The console's availability switch, shared by the product and category cards. */
export function AvailabilityToggle({
  name,
  available,
  busy,
  onChange,
  stateLabels = { on: "Available", off: "Unavailable" },
  actionLabel,
}: AvailabilityToggleProps) {
  const demo = useDemoControlProps();
  return (
    <button
      className="qm-availability qd-focusable"
      type="button"
      disabled={busy}
      {...demo}
      aria-pressed={available}
      aria-label={actionLabel ?? `${available ? "Mark" : "Make"} ${name} ${available ? "unavailable" : "available"}`}
      onClick={onChange}
    >
      <span className="qm-availability__status">
        <span className="qm-availability__dot" aria-hidden="true" />
        {available ? stateLabels.on : stateLabels.off}
      </span>
      <span className="qm-availability__track" aria-hidden="true"><span /></span>
    </button>
  );
}
