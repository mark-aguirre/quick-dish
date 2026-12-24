import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";
import type { components } from "@quickdish/api-client";

export type AuditEvent = components["schemas"]["AuditEvent"];
export type AuditEventName = components["schemas"]["AuditEventName"];
export type AuditCategory = components["schemas"]["AuditCategory"];
export type AuditEventPage = components["schemas"]["AuditEventPage"];

export type AuditPreset = "today" | "7-days" | "this-month" | "custom";
export type AuditRange = { from: string; to: string };

/** The API's own window cap. A wider range is refused there, so the screen never asks for one. */
export const MAX_RANGE_DAYS = 92;

const TIME_ZONE = "Asia/Manila";

export const PRESET_LABELS: Readonly<Record<Exclude<AuditPreset, "custom">, string>> = {
  today: "Today",
  "7-days": "Last 7 days",
  "this-month": "This month",
};

export const CATEGORY_LABELS: Readonly<Record<AuditCategory, string>> = {
  MENU: "Menu",
  MONEY: "Money",
  SETTINGS: "Settings",
  STAFF: "Staff",
  SHIFT: "Shift",
  PRIVACY: "Privacy",
};

export const CATEGORIES: readonly AuditCategory[] = ["MENU", "MONEY", "SETTINGS", "STAFF", "SHIFT", "PRIVACY"];

/**
 * One label per name in the contract's whole catalog, including the names only later versions emit: the map is
 * typed over the generated enum, so a name added to the contract fails this file's build rather than reaching a
 * screen as raw upper snake case.
 */
export const AUDIT_EVENT_LABELS: Readonly<Record<AuditEventName, string>> = {
  MENU_CATEGORY_CREATED: "Category created",
  MENU_CATEGORY_UPDATED: "Category updated",
  MENU_CATEGORY_DELETED: "Category deleted",
  MENU_CATEGORY_REORDERED: "Categories reordered",
  MENU_ITEM_CREATED: "Item added",
  MENU_ITEM_UPDATED: "Item updated",
  MENU_ITEM_DELETED: "Item deleted",
  MENU_PRICE_CHANGED: "Price changed",
  MENU_AVAILABILITY_CHANGED: "Availability changed",
  MENU_STOCK_RESTOCKED: "Stock topped up",
  MENU_IMAGE_UPLOADED: "Photo uploaded",
  ORDER_CANCELLED: "Order cancelled",
  ORDER_REFUNDED: "Order refunded",
  TAB_CLOSED: "Tab closed",
  TAB_MOVED: "Tab moved",
  TAB_OPENED_BY_STAFF: "Tab opened by staff",
  TAB_ROUND_ADDED_BY_STAFF: "Round added by staff",
  TAB_SPLIT_PREPARED_BY_STAFF: "Bill split by staff",
  TAB_SHARE_VOIDED: "Share voided",
  TAB_SHARE_REFUNDED: "Share refunded",
  RECEIPT_REPRINTED: "Receipt reprinted",
  DISCOUNT_CLAIM_VERIFIED: "Discount claim verified",
  DISCOUNT_CLAIM_REJECTED: "Discount claim rejected",
  CLAIM_EVIDENCE_VIEWED: "Claim ID viewed",
  PROMOTION_CREATED: "Promotion created",
  PROMOTION_UPDATED: "Promotion updated",
  PROMOTION_PUBLISHED: "Promotion published",
  PROMOTION_PAUSED: "Promotion paused",
  PROMOTION_RESUMED: "Promotion resumed",
  PROMOTION_ARCHIVED: "Promotion archived",
  REPORT_EXPORTED: "Report exported",
  ORDER_CREATED_BY_STAFF: "Order taken by staff",
  CASH_PAYMENT_COLLECTED: "Cash collected",
  CASH_PAYMENT_VOIDED: "Cash payment voided",
  COUNTER_PAYMENT_RECORDED: "Counter payment recorded",
  ORDER_CORRECTED: "Order corrected",
  HELD_CART_DISCARDED: "Held order discarded",
  PAYMENT_RECOVERY_ACTED: "Stuck payment resolved",
  PAYMENT_ALLOCATION_ADDED: "Tender added",
  RECEIPT_PRINT_QUEUED: "Print queued",
  RECEIPT_PRINT_FAILED: "Print failed",
  SETTINGS_UPDATED: "Settings updated",
  TAX_IDENTITY_UPDATED: "Tax identity updated",
  PAYMENT_CREDENTIALS_UPDATED: "Payment credentials updated",
  ORDERING_PAUSED: "Ordering paused",
  ORDERING_RESUMED: "Ordering resumed",
  TABLE_CREATED: "Table created",
  TABLE_UPDATED: "Table updated",
  TABLE_TOKEN_REGENERATED: "Table QR code regenerated",
  CHAIR_TOKEN_REGENERATED: "Chair QR code regenerated",
  CHAIR_ARCHIVED: "Chair archived",
  KITCHEN_STATION_CREATED: "Station created",
  KITCHEN_STATION_UPDATED: "Station updated",
  KITCHEN_STATION_DELETED: "Station deleted",
  BIR_PERMIT_UPDATED: "BIR permit updated",
  RECEIPT_SERIES_CHANGED: "Receipt series changed",
  REGISTER_CREATED: "Register added",
  REGISTER_UPDATED: "Register updated",
  PRINTER_CONFIGURED: "Printer configured",
  STAFF_INVITED: "Staff invited",
  STAFF_INVITE_RESENT: "Invite resent",
  STAFF_ROLES_CHANGED: "Roles changed",
  STAFF_DEACTIVATED: "Access removed",
  STAFF_REACTIVATED: "Access restored",
  STAFF_PASSWORD_RESET_SENT: "Password reset sent",
  MANAGER_OVERRIDE_GRANTED: "Manager approval granted",
  MANAGER_OVERRIDE_USED: "Manager approval used",
  MANAGER_OVERRIDE_DENIED: "Manager approval refused",
  TERMINAL_PIN_SET: "Terminal code set",
  TERMINAL_UNLOCKED: "Terminal unlocked",
  TERMINAL_LOCKED_OUT: "Terminal locked out",
  SHIFT_OPENED: "Shift opened",
  SHIFT_CLOSED: "Shift closed",
  X_READ_TAKEN: "X-read taken",
  Z_READ_TAKEN: "Z-read taken",
  CASH_COUNT_RECORDED: "Drawer counted",
  CASH_VARIANCE_APPROVED: "Drawer variance approved",
  CASH_DRAWER_ADJUSTED: "Drawer adjusted",
  BUSINESS_DAY_LOCKED: "Business day locked",
  OFFLINE_MODE_ENTERED: "Offline mode entered",
  OFFLINE_MODE_EXITED: "Offline mode exited",
  OFFLINE_COMMAND_APPLIED: "Offline act applied",
  OFFLINE_COMMAND_REJECTED: "Offline act refused",
  CATALOG_SNAPSHOT_ISSUED: "Offline catalog issued",
  RETENTION_POLICY_CHANGED: "Retention policy changed",
  PRIVACY_NOTICE_PUBLISHED: "Privacy notice published",
  CLAIM_EVIDENCE_PURGED: "Claim ID purged",
  DSR_RECEIVED: "Data request received",
  DSR_FULFILLED: "Data request fulfilled",
  DSR_REFUSED: "Data request refused",
  STAFF_DATA_EXPORTED: "Staff data exported",
  STAFF_DATA_ERASED: "Staff data erased",
};

export function eventLabel(event: AuditEventName): string {
  return AUDIT_EVENT_LABELS[event];
}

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

/** The window a preset means right now, both ends inclusive, in the restaurant's own zone. */
export function rangeForPreset(preset: Exclude<AuditPreset, "custom">, now = new Date()): AuditRange {
  const today = manilaParts(now);
  const todayIso = isoDate(today.year, today.month, today.day);
  switch (preset) {
    case "today":
      return { from: todayIso, to: todayIso };
    case "7-days":
      return { from: shift(today, -6), to: todayIso };
    case "this-month":
      return { from: isoDate(today.year, today.month, 1), to: todayIso };
  }
}

/** Whether a window is one the API will accept: both dates present, in order, and at most 92 days wide. */
export function isUsableRange(range: AuditRange): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(range.from) || !/^\d{4}-\d{2}-\d{2}$/.test(range.to)) return false;
  const from = Date.parse(`${range.from}T00:00:00Z`);
  const to = Date.parse(`${range.to}T00:00:00Z`);
  if (Number.isNaN(from) || Number.isNaN(to) || to < from) return false;
  return (to - from) / 86_400_000 + 1 <= MAX_RANGE_DAYS;
}

/** The query one page of the trail is asked for with. Empty filters are left out rather than sent blank. */
export function auditQuery(range: AuditRange, filters: { category?: AuditCategory | ""; actorId?: string; page: number; size: number }): string {
  const query = new URLSearchParams({ from: range.from, to: range.to });
  if (filters.category) query.set("category", filters.category);
  if (filters.actorId) query.set("actorId", filters.actorId);
  query.set("page", String(filters.page));
  query.set("size", String(filters.size));
  return query.toString();
}

/** When an act happened, as a person at the restaurant reads it. */
export function formatOccurredAt(occurredAt: string): string {
  const value = new Date(occurredAt);
  if (Number.isNaN(value.getTime())) return occurredAt;
  return new Intl.DateTimeFormat("en-PH", { timeZone: TIME_ZONE, day: "numeric", month: "short", hour: "numeric", minute: "2-digit" }).format(value);
}

/** What the act was done to: the kind, and the name it had at the time when the server recorded one. */
export function subjectSentence(event: Pick<AuditEvent, "subjectType" | "subjectLabel">): string {
  const kind = event.subjectType.toLowerCase().replace(/_/g, " ");
  const kindSentence = kind.charAt(0).toUpperCase() + kind.slice(1);
  return event.subjectLabel ? `${kindSentence} · ${event.subjectLabel}` : kindSentence;
}

/** A `details` key as a label: `previousCentavos` reads "Previous", `changedFields` reads "Changed fields". */
export function detailLabel(key: string): string {
  const words = key.replace(/Centavos$/, "").replace(/([A-Z])/g, " $1").trim().toLowerCase();
  const spelled = words === "" ? key : words;
  return spelled.charAt(0).toUpperCase() + spelled.slice(1);
}

/** What staff read when the trail cannot be loaded. Backend wording is never shown. */
export function auditRefusalSentence(code: string | undefined, status: number): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  if (code === "audit-range-invalid") return `Choose a start date on or before the end date, and a range of ${MAX_RANGE_DAYS} days or fewer.`;
  if (status === 403) return "Your account can't read the audit log.";
  if (status === 429) return "That's too many requests just now. Try again in a moment.";
  return "The audit log could not be loaded. Check the connection and try again.";
}
