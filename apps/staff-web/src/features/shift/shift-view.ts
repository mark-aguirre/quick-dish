import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";
import type { components } from "@quickdish/api-client";
import type { StaffRole } from "../../lib/staff-access";

export type ShiftView = components["schemas"]["ShiftView"];
export type ShiftCloseView = components["schemas"]["ShiftCloseView"];
export type CurrentShiftView = components["schemas"]["CurrentShiftView"];
export type ShiftPage = components["schemas"]["ShiftPage"];
export type LiveDrawer = components["schemas"]["LiveDrawer"];
export type DrawerBlock = components["schemas"]["DrawerBlock"];
export type CashMovementView = components["schemas"]["CashMovementView"];
export type CashMovementKind = components["schemas"]["CashMovementKind"];
export type CashMovementReason = components["schemas"]["CashMovementReason"];
export type Register = components["schemas"]["Register"];
export type RegisterList = components["schemas"]["RegisterList"];
export type RegisterRead = components["schemas"]["RegisterReadView"];
export type ZRead = components["schemas"]["ZReadView"];
export type ZReadPage = components["schemas"]["ZReadPage"];

export const TIME_ZONE = "Asia/Manila";

/** The contract's own bounds, repeated here so the browser can explain a refusal before the server has to. */
export const MAX_FLOAT_CENTAVOS = 100_000_000;
export const MAX_COUNT_CENTAVOS = 1_000_000_000;
export const MAX_MOVEMENT_CENTAVOS = 100_000_000;
export const MIN_MOVEMENT_CENTAVOS = 1;
export const MAX_NOTE_LENGTH = 280;
export const MAX_REGISTER_NAME_LENGTH = 60;

/** The hour a trading day starts in Manila. Before it, a Z-read must name the date it closes (design D10). */
export const DAY_START_HOUR = 4;

export const MOVEMENT_KINDS: readonly CashMovementKind[] = ["PAID_IN", "PAID_OUT"];

export const MOVEMENT_KIND_LABELS: Readonly<Record<CashMovementKind, string>> = {
  PAID_IN: "Money in",
  PAID_OUT: "Money out",
};

export const MOVEMENT_REASONS: readonly CashMovementReason[] = [
  "BANK_DEPOSIT",
  "PETTY_CASH",
  "SUPPLIER_PAYMENT",
  "FLOAT_TOP_UP",
  "CORRECTION",
  "OTHER",
];

export const MOVEMENT_REASON_LABELS: Readonly<Record<CashMovementReason, string>> = {
  BANK_DEPOSIT: "Bank deposit",
  PETTY_CASH: "Petty cash",
  SUPPLIER_PAYMENT: "Supplier payment",
  FLOAT_TOP_UP: "Float top-up",
  CORRECTION: "Correcting an earlier movement",
  OTHER: "Something else",
};

/** The drawers a cashier may open a shift on: the live ones, in the order the API listed them. */
export function openableRegisters(registers: readonly Register[]): readonly Register[] {
  return registers.filter((register) => register.active);
}

/**
 * Which drawer a shift screen should be showing. The one already trading under this terminal's own choice wins,
 * then any drawer that is trading, then the first live drawer: a cashier who opens the screen mid-shift should
 * find the drawer they are standing at rather than an empty chooser.
 */
export function defaultRegisterId(registers: readonly Register[], chosen?: string): string | undefined {
  const live = openableRegisters(registers);
  const keep = live.find((register) => register.id === chosen);
  if (keep) return keep.id;
  return (live.find((register) => register.openShiftId !== null) ?? live[0])?.id;
}

/** Who may name, rename or retire a drawer. It changes where money is attributed, so the counter does not. */
export function canManageRegisters(roles: readonly StaffRole[]): boolean {
  return roles.includes("ADMIN") || roles.includes("MANAGER");
}

/** The first problem with a drawer's name, or undefined when it can be sent. */
export function registerNameError(name: string): string | undefined {
  const trimmed = name.trim();
  if (trimmed === "") return "Give the register a name, such as Register 2.";
  if (trimmed.length > MAX_REGISTER_NAME_LENGTH) return "Keep the name to 60 characters.";
  if (/[\u0000-\u001f\u007f]/.test(trimmed)) return "The name must not contain control characters.";
  return undefined;
}

/** This console's own sentence for a refused register act. */
export function registerRefusal(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "register-name-taken":
      return "Another register already has that name, including a retired one. Choose a different name.";
    case "register-has-open-shift":
      return "A shift is open on this register. Count and close it before retiring the register.";
    case "register-limit-reached":
      return "This restaurant already has the most registers it can have. Retire one before adding another.";
    case "register-name-invalid":
      return "Check the name and try again.";
    case "register-not-active":
      return "That register has been retired. Choose one that is still in use.";
    case "forbidden":
      return "Your account can't change the registers.";
    default:
      return "We couldn't save that register. Try again.";
  }
}

/** Who may close a business day: the Z-read is a manager's act, where a drawer count is a cashier's. */
export function canCloseBusinessDay(roles: readonly StaffRole[]): boolean {
  return roles.includes("ADMIN") || roles.includes("MANAGER");
}

/** Who may acknowledge a recorded over or short. It never changes the figure, only approves it. */
export function canApproveVariance(roles: readonly StaffRole[]): boolean {
  return canCloseBusinessDay(roles);
}

/**
 * What the drawer should hold, from the five terms that moved through it. The server computes the figure a
 * close is judged against; this mirror is for display only, and is never shown before a count is submitted,
 * because a count typed against a number on screen is not a count (design D4).
 */
export function expectedDrawerCentavos(drawer: LiveDrawer): number {
  return drawer.openingFloatCentavos + drawer.cashSalesCentavos - drawer.cashRefundedCentavos + drawer.paidInCentavos - drawer.paidOutCentavos;
}

/** `counted - expected`: positive is over, negative is short, zero is exact. */
export function varianceCentavos(countedCentavos: number, expectedCentavos: number): number {
  return countedCentavos - expectedCentavos;
}

export type VarianceTone = "success" | "warning" | "danger";

/** Exact or inside tolerance reads as settled; an over is a warning and a short is the one to chase. */
export function varianceTone(variance: number, withinTolerance: boolean): VarianceTone {
  if (variance === 0 || withinTolerance) return "success";
  return variance > 0 ? "warning" : "danger";
}

/** The over/short wording, in the words a cashier reads. Amounts are rendered by the caller. */
export function varianceWording(variance: number): "Exact" | "Over" | "Short" {
  if (variance === 0) return "Exact";
  return variance > 0 ? "Over" : "Short";
}

export function shiftStatusLabel(status: ShiftView["status"]): string {
  return status === "OPEN" ? "Open" : "Closed";
}

/** The paper a read is printed on: a thermal roll of either width, or an office sheet. */
export type ReadPaper = "58mm" | "80mm" | "a4";

export const READ_PAPERS: readonly ReadPaper[] = ["58mm", "80mm", "a4"];

export const DEFAULT_READ_PAPER: ReadPaper = "80mm";

export function readPaperOf(value: string | undefined): ReadPaper {
  return READ_PAPERS.find((paper) => paper === value) ?? DEFAULT_READ_PAPER;
}

/** A Z-read is the stored, numbered document; everything else on screen is an X-read of one drawer. */
export function isZRead(document: RegisterRead | ZRead): document is ZRead {
  return document.kind === "Z";
}

function manilaParts(value: Date): { year: number; month: number; day: number; hour: number } {
  const parts = new Intl.DateTimeFormat("en-GB", {
    timeZone: TIME_ZONE,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    hourCycle: "h23",
  }).formatToParts(value);
  const part = (type: Intl.DateTimeFormatPartTypes) => Number(parts.find((item) => item.type === type)?.value);
  return { year: part("year"), month: part("month"), day: part("day"), hour: part("hour") };
}

function isoDate(year: number, month: number, day: number): string {
  return `${year.toString().padStart(4, "0")}-${month.toString().padStart(2, "0")}-${day.toString().padStart(2, "0")}`;
}

function shiftDays(parts: { year: number; month: number; day: number }, days: number): string {
  const value = new Date(Date.UTC(parts.year, parts.month - 1, parts.day + days));
  return isoDate(value.getUTCFullYear(), value.getUTCMonth() + 1, value.getUTCDate());
}

/**
 * The two dates a Z-read may name right now, and whether the screen has to ask which one. A restaurant that
 * trades to 01:30 takes its read after midnight and means the night that just ended, so before 04:00 there is
 * no default date at all: the console asks, states which date will be locked, and sends what the manager chose.
 */
export interface BusinessDateChoice {
  today: string;
  yesterday: string;
  /** True between midnight and 04:00, when an unnamed date is a refusal rather than a guess. */
  mustChoose: boolean;
  /** The date the console will lock when nobody chooses, or null in the small hours. */
  suggested: string | null;
}

export function businessDateChoice(now: Date = new Date()): BusinessDateChoice {
  const parts = manilaParts(now);
  const today = isoDate(parts.year, parts.month, parts.day);
  const yesterday = shiftDays(parts, -1);
  const mustChoose = parts.hour < DAY_START_HOUR;
  return { today, yesterday, mustChoose, suggested: mustChoose ? null : today };
}

/** One ISO date as the screen spells it out, so a manager reads the day rather than the digits. */
export function businessDateLabel(date: string): string {
  const parsed = Date.parse(`${date}T00:00:00Z`);
  if (Number.isNaN(parsed)) return date;
  return new Intl.DateTimeFormat("en-PH", { timeZone: "UTC", year: "numeric", month: "short", day: "numeric" }).format(parsed);
}

/** The first problem with a typed amount, or undefined when it can be sent. */
export function amountError(centavos: number | undefined, minimum: number, maximum: number): string | undefined {
  if (centavos === undefined) return "Enter an amount in pesos, such as 2000 or 1500.50.";
  if (centavos < minimum) return minimum === 0 ? "Enter zero or more." : "Enter more than zero.";
  if (centavos > maximum) return `Enter ${new Intl.NumberFormat("en-PH", { style: "currency", currency: "PHP", maximumFractionDigits: 0 }).format(maximum / 100)} or less.`;
  return undefined;
}

/** The first problem with a note, or undefined when it can be sent. A reason of OTHER requires one. */
export function noteError(reason: CashMovementReason | undefined, note: string): string | undefined {
  const trimmed = note.trim();
  if (reason === "OTHER" && trimmed === "") return "Say what this movement was for.";
  if (trimmed.length > MAX_NOTE_LENGTH) return "Keep the note to 280 characters.";
  if (/[\u0000-\u001f\u007f]/.test(trimmed)) return "The note must not contain control characters.";
  return undefined;
}

/** The note as the contract takes it: trimmed, and a blank note is no note at all. */
export function normalizeNote(note: string): string | null {
  const trimmed = note.trim();
  return trimmed === "" ? null : trimmed;
}

/** This console's own sentence for a refused shift act. Backend prose is never shown. */
export function shiftRefusal(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "shift-already-open":
      return "A shift is already open on this drawer. Close it before opening another.";
    case "shift-not-open":
      return "No shift is open on this drawer. Open one, then try again.";
    case "register-not-active":
      return "That register has been retired. Choose one that is still in use.";
    case "shift-not-closable":
      return "This shift is already closed. Open the next one to keep trading.";
    case "business-day-locked":
      return "This business day is closed. No shift can be opened for it.";
    case "offline-commands-unsynced":
      return "This drawer still has cash taken offline that hasn't synced. Sync the terminal, then count it.";
    case "cash-count-invalid":
      return "Check the amount and try again.";
    case "variance-not-pending":
      return "There is nothing left to approve on this shift.";
    case "request-key-reused":
      return "That was already recorded. Reload the screen to see it.";
    case "forbidden":
      return "Your account can't do this.";
    default:
      return "We couldn't record that. Try again.";
  }
}

/** This console's own sentence for a refused read. */
export function readRefusal(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "shift-open":
      return "A shift is still open. Count and close it before closing the day.";
    case "offline-commands-unsynced":
      return "A terminal still has cash taken offline that hasn't synced. Sync it, then close the day.";
    case "business-day-locked":
      return "That business day is already closed. Its Z-read cannot be taken again.";
    case "business-date-invalid":
      return "Choose the business date this read closes, then try again.";
    case "forbidden":
      return "Your account can't close a business day.";
    default:
      return "We couldn't take that read. Try again.";
  }
}
