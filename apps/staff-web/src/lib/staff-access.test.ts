// @vitest-environment node
import { describe, expect, it } from "vitest";
import { canAccessRoute, homePathFor, routesFor, STAFF_ROUTES } from "./staff-access";

describe("staff route access policy", () => {
  it("shows an administrator Menu, Categories, Tables & QR, Orders, Discount claims, Promotions, Payments, Kitchen, Staff and Settings, in that order", () => {
    expect(routesFor(["ADMIN"]).map((route) => route.label)).toEqual(["Menu", "Categories", "Tables & QR", "Orders", "Discount claims", "Promotions", "Payments", "Kitchen", "Staff", "Settings"]);
  });

  it("shows kitchen staff the Kitchen only", () => {
    expect(routesFor(["KITCHEN"]).map((route) => route.label)).toEqual(["Kitchen"]);
  });

  it("combines the routes of every role a person holds without duplicates", () => {
    expect(routesFor(["KITCHEN", "ADMIN"])).toHaveLength(STAFF_ROUTES.length);
  });

  it("shows nothing to a profile without a recognised role", () => {
    expect(routesFor([])).toEqual([]);
    expect(homePathFor([])).toBeNull();
  });

  it("refuses every route except the kitchen to kitchen staff", () => {
    expect(canAccessRoute(["KITCHEN"], "kitchen")).toBe(true);
    for (const id of ["menu", "categories", "tables", "orders", "discounts", "promotions", "payments"] as const) {
      expect(canAccessRoute(["KITCHEN"], id)).toBe(false);
      expect(canAccessRoute(["ADMIN"], id)).toBe(true);
    }
  });

  it("starts each role on its first visible route", () => {
    expect(homePathFor(["ADMIN"])).toBe("/menu");
    expect(homePathFor(["KITCHEN"])).toBe("/kitchen");
  });
});
