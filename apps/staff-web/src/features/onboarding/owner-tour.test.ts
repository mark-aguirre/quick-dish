import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { STAFF_ROUTES } from "../../lib/staff-access";
import { OWNER_TOUR_STEPS, isOwner, markTourSeen, readTourSeen, resetTourSession, tourStorageKey } from "./owner-tour";

beforeEach(() => {
  localStorage.clear();
  resetTourSession();
});
afterEach(() => localStorage.clear());

describe("owner tour storage", () => {
  it("has six steps and treats only ADMIN as owner", () => {
    expect(OWNER_TOUR_STEPS).toHaveLength(6);
    expect(isOwner(["ADMIN"])).toBe(true);
    expect(isOwner(["MANAGER", "CASHIER", "KITCHEN"])).toBe(false);
  });

  it("points each nav step at a real console area", () => {
    const targeted = OWNER_TOUR_STEPS.filter((step) => step.target?.startsWith(".qs-nav__link"));
    expect(targeted.map((step) => step.id)).toEqual(["menu", "tables", "payments", "staff"]);
    for (const step of targeted) {
      const href = step.target?.match(/href="([^"]+)"/)?.[1];
      expect(STAFF_ROUTES.some((route) => route.href === href), `${step.id} points at ${href}`).toBe(true);
    }
  });

  it("remembers completion per user", () => {
    expect(readTourSeen("a")).toBe(false);
    markTourSeen("a");
    expect(localStorage.getItem(tourStorageKey("a"))).toBe("done");
    resetTourSession();
    expect(readTourSeen("a")).toBe(true);
    expect(readTourSeen("b")).toBe(false);
  });

  it("does not throw when storage is blocked and still remembers for the session", () => {
    const original = Storage.prototype;
    const get = original.getItem;
    const set = original.setItem;
    original.getItem = () => { throw new Error("blocked"); };
    original.setItem = () => { throw new Error("blocked"); };
    try {
      expect(readTourSeen("a")).toBe(false);
      expect(() => markTourSeen("a")).not.toThrow();
      expect(readTourSeen("a")).toBe(true);
    } finally {
      original.getItem = get;
      original.setItem = set;
    }
  });
});
