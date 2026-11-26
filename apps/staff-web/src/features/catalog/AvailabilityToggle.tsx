"use client";
export function AvailabilityToggle({ name, available, busy, onChange }: { name: string; available: boolean; busy: boolean; onChange: () => void }) {
  return <button type="button" disabled={busy} aria-label={`${available ? "Mark" : "Make"} ${name} ${available ? "unavailable" : "available"}`} onClick={onChange}>{available ? "Available" : "Unavailable"}</button>;
}
