import type { StaffRole } from "../../lib/staff-access";
import type { TourPlacement } from "./popover-position";

/**
 * The owner's first-login tour. Owners are the `ADMIN` role. Completion is remembered per user in
 * localStorage (no server preference exists), so a new device shows the tour once more and "Replay tour"
 * in the account menu covers any repeat.
 */
export interface TourStep {
  id: string;
  title: string;
  body: string;
  /** CSS selector for the element the step points at. Without one the step is shown centred. */
  target?: string;
  /** Side the popover prefers; it moves when that side has no room. */
  placement?: TourPlacement;
  /** Move on as soon as the reader does the step's action, which here is opening the highlighted area. */
  advanceOnTargetClick?: boolean;
}

/** Nav links carry their route in the href, which is the steadiest handle the console offers. */
const navLink = (href: string) => `.qs-nav__link[href="${href}"]`;

export const OWNER_TOUR_STEPS: readonly TourStep[] = [
  { id: "welcome", title: "Welcome to QuickDish", body: "This quick tour shows what to set up first. It takes under a minute." },
  { id: "menu", title: "Add your menu", body: "Menu and Categories are under Setup. Add dishes, prices and photos first.", target: navLink("/menu"), placement: "right", advanceOnTargetClick: true },
  { id: "tables", title: "Set up tables and QR codes", body: "Open Tables & QR to add tables and chairs, then print the QR codes diners scan.", target: navLink("/tables"), placement: "right", advanceOnTargetClick: true },
  { id: "payments", title: "Choose how diners pay", body: "Open Settings to pick payment methods. You can also set opening hours, tax and service charge.", target: navLink("/settings"), placement: "right", advanceOnTargetClick: true },
  { id: "staff", title: "Invite your team", body: "Open Staff. Invite cashiers and kitchen staff by email. They set their own password.", target: navLink("/staff"), placement: "right", advanceOnTargetClick: true },
  { id: "ready", title: "You're ready", body: "To see this tour again, choose Replay tour in the account menu.", target: ".qs-user__trigger", placement: "right" },
];

export const REPLAY_TOUR_EVENT = "qd:replay-owner-tour";

const KEY_PREFIX = "qd.onboarding.owner.v1:";
const DONE = "done";

export function isOwner(roles: readonly StaffRole[]): boolean {
  return roles.includes("ADMIN");
}

export function tourStorageKey(userId: string): string {
  return `${KEY_PREFIX}${userId}`;
}

function storage(): Storage | null {
  try {
    return window.localStorage;
  } catch {
    return null;
  }
}

/** Kept for the session when storage is blocked, so the owner is not nagged on every page. */
const sessionSeen = new Set<string>();
const listeners = new Set<() => void>();

export function readTourSeen(userId: string): boolean {
  if (sessionSeen.has(userId)) return true;
  try {
    return storage()?.getItem(tourStorageKey(userId)) === DONE;
  } catch {
    return false;
  }
}

export function markTourSeen(userId: string): void {
  sessionSeen.add(userId);
  try {
    storage()?.setItem(tourStorageKey(userId), DONE);
  } catch {
    // Blocked or full storage: the in-memory flag above still covers this session.
  }
  listeners.forEach((listener) => listener());
}

export function subscribeTour(listener: () => void): () => void {
  listeners.add(listener);
  window.addEventListener("storage", listener);
  return () => {
    listeners.delete(listener);
    window.removeEventListener("storage", listener);
  };
}

/** Test helper: forget the in-memory flags. */
export function resetTourSession(): void {
  sessionSeen.clear();
}
