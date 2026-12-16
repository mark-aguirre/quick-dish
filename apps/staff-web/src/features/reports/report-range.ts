import type { components } from "@quickdish/api-client";

export type ReportPreset = "today" | "yesterday" | "7-days" | "this-month" | "custom";
export type ReportRange = { from: string; to: string };
export type SalesDimension = components["schemas"]["SalesDimension"];

/**
 * The console's own date arithmetic for the Reports area, in the restaurant's time zone.
 *
 * <p>The payments screen has its own copy with its own presets. Hoisting them into a shared module would mean
 * editing a shipped screen for a new one's convenience, so the duplication is deliberate and small: two date
 * helpers and a switch.
 */
const TIME_ZONE = "Asia/Manila";

export const PRESET_LABELS: Readonly<Record<Exclude<ReportPreset, "custom">, string>> = {
  today: "Today",
  yesterday: "Yesterday",
  "7-days": "Last 7 days",
  "this-month": "This month",
};

export const DIMENSION_LABELS: Readonly<Record<SalesDimension, string>> = {
  ITEM: "Item",
  CATEGORY: "Category",
  HOUR: "Hour of day",
  TABLE: "Table",
  CHAIR: "Chair",
  PAYMENT_METHOD: "Payment method",
};

function manilaParts(value: Date): { year: number; month: number; day: number } {
  const parts = new Intl.DateTimeFormat("en-US", { timeZone: TIME_ZONE, year: "numeric", month: "2-digit", day: "2-digit" }).formatToParts(value);
  const part = (type: Intl.DateTimeFormatPartTypes) => Number(parts.find((item) => item.type === type)?.value);
  return { year: part("year"), month: part("month"), day: part("day") };
}

function isoDate(year: number, month: number, day: number): string {
  return `${year.toString().padStart(4, "0")}-${month.toString().padStart(2, "0")}-${day.toString().padStart(2, "0")}`;
}

function shift(parts: { year: number; month: number; day: number }, days: number): string {
  const value = new Date(Date.UTC(parts.year, parts.month - 1, parts.day + days));
  return isoDate(value.getUTCFullYear(), value.getUTCMonth() + 1, value.getUTCDate());
}

/** The window a preset means right now, both ends inclusive. */
export function rangeForPreset(preset: Exclude<ReportPreset, "custom">, now = new Date()): ReportRange {
  const today = manilaParts(now);
  const todayIso = isoDate(today.year, today.month, today.day);
  switch (preset) {
    case "today":
      return { from: todayIso, to: todayIso };
    case "yesterday": {
      const yesterday = shift(today, -1);
      return { from: yesterday, to: yesterday };
    }
    case "7-days":
      return { from: shift(today, -6), to: todayIso };
    case "this-month":
      return { from: isoDate(today.year, today.month, 1), to: todayIso };
  }
}

/** Whether a window is one the API will accept: both dates present, in order, and at most 366 days wide. */
export function isUsableRange(range: ReportRange): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(range.from) || !/^\d{4}-\d{2}-\d{2}$/.test(range.to)) return false;
  const from = Date.parse(`${range.from}T00:00:00Z`);
  const to = Date.parse(`${range.to}T00:00:00Z`);
  if (Number.isNaN(from) || Number.isNaN(to) || to < from) return false;
  return (to - from) / 86_400_000 + 1 <= 366;
}

/** The query string every report and every export of one window shares. */
export function rangeQuery(range: ReportRange): string {
  return `from=${encodeURIComponent(range.from)}&to=${encodeURIComponent(range.to)}`;
}

/** A date as a person reads it, in the restaurant's zone. A bare ISO date is read as that zone's own day. */
export function formatReportDate(date: string): string {
  return new Intl.DateTimeFormat("en-PH", { timeZone: "UTC", month: "short", day: "numeric" }).format(new Date(`${date}T00:00:00Z`));
}

/** The payment method's own name, matching the wording the payments screen uses. */
export function methodLabel(method: string | null): string {
  const labels: Record<string, string> = { card: "Card", gcash: "GCash", paymaya: "Maya", qrph: "QR Ph" };
  return method ? labels[method] ?? method : "Unrecorded";
}

/** A status the API spells in upper snake case, as a sentence-case label. */
export function statusLabel(status: string): string {
  const first = status.charAt(0) + status.slice(1).toLowerCase();
  return first.replace(/_/g, " ");
}
