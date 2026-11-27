"use client";

export function AvailabilityToggle({ name, available, busy, onChange }: { name: string; available: boolean; busy: boolean; onChange: () => void }) {
  return (
    <button
      className="qm-availability qd-focusable"
      type="button"
      disabled={busy}
      aria-pressed={available}
      aria-label={`${available ? "Mark" : "Make"} ${name} ${available ? "unavailable" : "available"}`}
      onClick={onChange}
    >
      <span className="qm-availability__status">
        <span className="qm-availability__dot" aria-hidden="true" />
        {available ? "Available" : "Unavailable"}
      </span>
      <span className="qm-availability__track" aria-hidden="true"><span /></span>
    </button>
  );
}
