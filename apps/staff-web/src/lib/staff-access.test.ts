// @vitest-environment node
import { describe, expect, it } from "vitest";
import { canAccessRoute, homePathFor, routesFor, STAFF_ROUTES } from "./staff-access";

describe("staff route access policy", () => {
  it("shows an administrator Menu, Categories, Tables & QR, Orders, Discount claims, Promotions, Payments, Reports, Kitchen, Staff and Settings, in that order", () => {
    expect(routesFor(["ADMIN"]).map((route) => route.label)).toEqual(["Menu", "Categories", "Tables & QR", "Orders", "Discount claims", "Promotions", "Payments", "Reports", "Kitchen", "Staff", "Settings"]);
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
    for (const id of ["menu", "categories", "tables", "orders", "discounts", "promotions", "payments", "reports", "staff", "settings"] as const) {
      expect(canAccessRoute(["KITCHEN"], id)).toBe(false);
      expect(canAccessRoute(["ADMIN"], id)).toBe(true);
    }
  });

  it("keeps the team screen for administrators and puts it before Settings", () => {
    const staff = STAFF_ROUTES.find((route) => route.id === "staff");

    expect(staff).toMatchObject({ href: "/staff", label: "Staff", roles: ["ADMIN"] });
    const labels = STAFF_ROUTES.map((route) => route.id);
    expect(labels.indexOf("staff")).toBeLessThan(labels.indexOf("settings"));
    expect(labels.indexOf("staff")).toBeGreaterThan(labels.indexOf("kitchen"));
  });

  it("starts each role on its first visible route, which the team screen does not change", () => {
    expect(homePathFor(["ADMIN"])).toBe("/menu");
    expect(homePathFor(["KITCHEN"])).toBe("/kitchen");
    expect(homePathFor(["ADMIN", "KITCHEN"])).toBe("/menu");
  });
});
