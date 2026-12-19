// @vitest-environment node
import { describe, expect, it } from "vitest";
import { STAFF_ROLE_LABELS, STAFF_ROUTE_GROUPS, STAFF_ROUTES, canAccessRoute, groupedRoutesFor, homePathFor, routesFor } from "./staff-access";
import type { StaffRole, StaffRouteId } from "./staff-access";

describe("staff route access policy", () => {
  it("shows an administrator every area, banded by group", () => {
    expect(groupedRoutesFor(["ADMIN"]).map((group) => [group.label, group.routes.map((route) => route.label)])).toEqual([
      ["Setup", ["Menu", "Categories", "Tables & QR"]],
      ["Operations", ["New order", "Shift", "Orders", "Tabs", "Kitchen"]],
      ["Sales", ["Discount claims", "Promotions", "Payments", "Reports"]],
      ["Administration", ["Audit log", "Privacy", "Staff", "Settings"]],
    ]);
    expect(routesFor(["ADMIN"])).toHaveLength(STAFF_ROUTES.length);
  });

  it("gives a manager the floor, the menu, the reports and the audit log, but not staff or settings", () => {
    expect(routesFor(["MANAGER"]).map((route) => route.id)).toEqual([
      "order-entry",
      "shift",
      "orders",
      "tabs",
      "menu",
      "categories",
      "tables",
      "kitchen",
      "discounts",
      "payments",
      "reports",
      "audit",
    ]);
  });

  it("gives a cashier the counter only", () => {
    expect(routesFor(["CASHIER"]).map((route) => route.label)).toEqual(["New order", "Shift", "Orders", "Tabs", "Discount claims", "Payments"]);
  });

  it("shows kitchen staff the Kitchen only", () => {
    expect(routesFor(["KITCHEN"]).map((route) => route.label)).toEqual(["Kitchen"]);
  });

  it("leaves out a band no role of this person can open", () => {
    expect(groupedRoutesFor(["KITCHEN"]).map((group) => [group.id, group.routes.map((route) => route.id)])).toEqual([["operations", ["kitchen"]]]);
    expect(groupedRoutesFor([])).toEqual([]);
  });

  it("gives every area a group heading that exists", () => {
    const groups = new Set(STAFF_ROUTE_GROUPS.map((group) => group.id));

    for (const route of STAFF_ROUTES) expect(groups.has(route.group), `${route.id} names an unknown group`).toBe(true);
  });

  it("combines the routes of every role a person holds without duplicates", () => {
    expect(routesFor(["KITCHEN", "ADMIN"])).toHaveLength(STAFF_ROUTES.length);
    expect(routesFor(["CASHIER", "KITCHEN"]).map((route) => route.id)).toEqual(["order-entry", "shift", "orders", "tabs", "kitchen", "discounts", "payments"]);
  });

  it("shows nothing to a profile without a recognised role", () => {
    expect(routesFor([])).toEqual([]);
    expect(homePathFor([])).toBeNull();
  });

  it("keeps the audit log, the team screen and settings to the roles that can act on them", () => {
    const audit = STAFF_ROUTES.find((route) => route.id === "audit");

    expect(audit).toMatchObject({ href: "/audit", label: "Audit log", group: "administration", roles: ["ADMIN", "MANAGER"] });
    const ids = STAFF_ROUTES.map((route) => route.id);
    expect(ids.indexOf("audit")).toBeLessThan(ids.indexOf("privacy"));
    expect(ids.indexOf("privacy")).toBeLessThan(ids.indexOf("staff"));
    for (const id of ["privacy", "staff", "settings", "promotions"] as const) {
      expect(STAFF_ROUTES.find((route) => route.id === id)?.roles, id).toEqual(["ADMIN"]);
    }
  });

  it("refuses a cashier and a cook every area their role cannot act on", () => {
    const refusedToCashier: readonly StaffRouteId[] = ["menu", "categories", "tables", "kitchen", "promotions", "reports", "audit", "privacy", "staff", "settings"];
    for (const id of refusedToCashier) {
      expect(canAccessRoute(["CASHIER"], id), id).toBe(false);
      expect(canAccessRoute(["ADMIN"], id), id).toBe(true);
    }
    expect(canAccessRoute(["KITCHEN"], "kitchen")).toBe(true);
    expect(canAccessRoute(["KITCHEN"], "orders")).toBe(false);
    expect(canAccessRoute(["MANAGER"], "audit")).toBe(true);
    expect(canAccessRoute(["MANAGER"], "privacy")).toBe(false);
    expect(canAccessRoute(["MANAGER"], "staff")).toBe(false);
  });

  it("starts the counter on New order and the kitchen on its board", () => {
    expect(homePathFor(["ADMIN"])).toBe("/order-entry");
    expect(homePathFor(["MANAGER"])).toBe("/order-entry");
    expect(homePathFor(["CASHIER"])).toBe("/order-entry");
    expect(homePathFor(["KITCHEN"])).toBe("/kitchen");
    expect(homePathFor(["CASHIER", "KITCHEN"])).toBe("/order-entry");
  });

  it("gives the counter screen to the three roles that sell, and never to the kitchen", () => {
    const route = STAFF_ROUTES.find((candidate) => candidate.id === "order-entry");

    expect(route).toMatchObject({ href: "/order-entry", label: "New order", group: "operations", roles: ["ADMIN", "MANAGER", "CASHIER"] });
    expect(canAccessRoute(["CASHIER"], "order-entry")).toBe(true);
    expect(canAccessRoute(["KITCHEN"], "order-entry")).toBe(false);
  });

  it("gives the shift screen to the counter and puts it after New order", () => {
    const route = STAFF_ROUTES.find((candidate) => candidate.id === "shift");

    expect(route).toMatchObject({ href: "/shift", label: "Shift", group: "operations", roles: ["ADMIN", "MANAGER", "CASHIER"] });
    const ids = STAFF_ROUTES.map((candidate) => candidate.id);
    expect(ids.indexOf("order-entry")).toBeLessThan(ids.indexOf("shift"));
    expect(canAccessRoute(["CASHIER"], "shift")).toBe(true);
    expect(canAccessRoute(["KITCHEN"], "shift")).toBe(false);
    // A cashier still lands on New order, because a counter terminal opens on selling.
    expect(homePathFor(["CASHIER"])).toBe("/order-entry");
  });

  it("names all four roles the API issues", () => {
    const roles: readonly StaffRole[] = ["ADMIN", "MANAGER", "CASHIER", "KITCHEN"];

    expect(Object.keys(STAFF_ROLE_LABELS)).toEqual([...roles]);
    expect(roles.map((role) => STAFF_ROLE_LABELS[role])).toEqual(["Administrator", "Manager", "Cashier", "Kitchen staff"]);
  });
});
