"use client";

import { Delete } from "lucide-react";

const MAX_LENGTH = 9;

/** Applies one keypad press to the amount text: digits and one decimal point, two decimals at most. */
export function applyPadKey(current: string, key: string): string {
  if (key === "Backspace") return current.slice(0, -1);
  if (key === "Clear") return "";
  if (key === ".") {
    if (current.includes(".")) return current;
    return current === "" ? "0." : `${current}.`;
  }
  if (!/^\d+$/.test(key)) return current;
  if (current === "0" && !current.includes(".")) return key === "0" || key === "00" ? current : key;
  if (current === "" && key === "00") return "0";
  const next = `${current}${key}`;
  const [, decimals] = next.split(".");
  if (decimals !== undefined && decimals.length > 2) return current;
  return next.length > MAX_LENGTH ? current : next;
}

const KEYS = ["1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0"] as const;

/**
 * A touch number pad, so a cashier on a tablet never has the device keyboard cover the dialog.
 * The caller owns the text; every press is reported as the next full value.
 */
export function NumberPad({ value, onChange, disabled = false }: { value: string; onChange: (next: string) => void; disabled?: boolean }) {
  return (
    <div className="qnp" role="group" aria-label="Number pad">
      {KEYS.map((key) => (
        <button key={key} type="button" className="qnp__key qd-focusable" disabled={disabled} onClick={() => onChange(applyPadKey(value, key))}>
          {key}
        </button>
      ))}
      <button type="button" className="qnp__key qnp__key--muted qd-focusable" aria-label="Backspace" disabled={disabled} onClick={() => onChange(applyPadKey(value, "Backspace"))}>
        <Delete aria-hidden="true" />
      </button>
      <button type="button" className="qnp__clear qd-focusable" disabled={disabled} onClick={() => onChange("")}>
        Clear
      </button>    </div>
  );
}
