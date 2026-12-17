// @vitest-environment node
import { describe, expect, it } from "vitest";
import { canAccessRoute, groupedRoutesFor, homePathFor, routesFor, STAFF_ROUTE_GROUPS, STAFF_ROUTES } from "./staff-access";

describe("staff route access policy", () => {
  it("shows an administrator Menu, Categories, Tables & QR, Orders, Tabs, Kitchen, Discount claims, Promotions, Payments, Reports, Staff and Settings, in that order", () => {
    expect(routesFor(["ADMIN"]).map((route) => route.label)).toEqual(["Menu", "Categories", "Tables & QR", "Orders", "Tabs", "Kitchen", "Discount claims", "Promotions", "Payments", "Reports", "Staff", "Settings"]);
  });

  it("bands an administrator's areas into Setup, Operations, Sales and Administration", () => {
    expect(groupedRoutesFor(["ADMIN"]).map((group) => [group.label, group.routes.map((route) => route.label)])).toEqual([
      ["Setup", ["Menu", "Categories", "Tables & QR"]],
      ["Operations", ["Orders", "Tabs", "Kitchen"]],
      ["Sales", ["Discount claims", "Promotions", "Payments", "Reports"]],
      ["Administration", ["Staff", "Settings"]],
    ]);
  });

  it("leaves out a band no role of this person can open", () => {
    expect(groupedRoutesFor(["KITCHEN"]).map((group) => [group.id, group.routes.map((route) => route.id)])).toEqual([["operations", ["kitchen"]]]);
    expect(groupedRoutesFor([])).toEqual([]);
  });

  it("gives every area a group heading that exists", () => {
    const groups = new Set(STAFF_ROUTE_GROUPS.map((group) => group.id));

    for (const route of STAFF_ROUTES) expect(groups.has(route.group), `${route.id} names an unknown group`).toBe(true);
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
    for (const id of ["menu", "categories", "tables", "orders", "tabs", "discounts", "promotions", "payments", "reports", "staff", "settings"] as const) {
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
