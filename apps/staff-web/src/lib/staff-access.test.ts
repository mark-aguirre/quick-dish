// @vitest-environment node
import { describe, expect, it } from "vitest";
import { STAFF_ROLE_LABELS, STAFF_ROUTE_GROUPS, STAFF_ROUTES, canAccessRoute, groupedRoutesFor, homePathFor, roleHomeFor, routesFor } from "./staff-access";
import type { StaffRole, StaffRouteId } from "./staff-access";

describe("staff route access policy", () => {
  it("shows an administrator every band except Operations", () => {
    expect(groupedRoutesFor(["ADMIN"]).map((group) => [group.label, group.routes.map((route) => route.label)])).toEqual([
      ["Setup", ["Menu", "Categories", "Tables & QR"]],
      ["Sales", ["Discount claims", "Promotions", "Payments", "Reports"]],
      ["Administration", ["Audit log", "Privacy", "Staff", "Settings", "Registers", "Printers", "Offline queue"]],
    ]);
    // Every area but the launcher, which belongs to the two roles that work a terminal.
    expect(routesFor(["ADMIN"])).toHaveLength(STAFF_ROUTES.length - 1);
  });

  it("hides Operations from demo Admin navigation without revoking route access", () => {
    expect(groupedRoutesFor(["DEMO"]).map((group) => group.id)).toEqual(["setup", "sales", "administration"]);
    expect(routesFor(["DEMO"])).toHaveLength(STAFF_ROUTES.length);
    expect(homePathFor(["DEMO"])).toBe("/orders");
  });

  it("keeps Operations navigation for the two station demos", () => {
    expect(groupedRoutesFor(["DEMO", "CASHIER"]).map((group) => group.id)).toContain("operations");
    expect(groupedRoutesFor(["DEMO", "KITCHEN"]).map((group) => group.id)).toContain("operations");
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
      // The drawers, the printers and the offline queue: floor setup and floor corrections, which is why a shift
      // lead holds them beside the owner while the counter holds neither.
      "registers",
      "printers",
      "offline",
    ]);
  });

  it("gives a cashier their launcher and the counter only", () => {
    expect(routesFor(["CASHIER"]).map((route) => route.label)).toEqual(["Home", "New order", "Shift", "Orders", "Tabs", "Discount claims", "Payments"]);
  });

  it("shows kitchen staff their launcher and the Kitchen only", () => {
    expect(routesFor(["KITCHEN"]).map((route) => route.label)).toEqual(["Home", "Kitchen"]);
  });

  it("leaves out a band no role of this person can open", () => {
    expect(groupedRoutesFor(["KITCHEN"]).map((group) => [group.id, group.routes.map((route) => route.id)])).toEqual([["operations", ["home", "kitchen"]]]);
    expect(groupedRoutesFor([])).toEqual([]);
  });

  it("gives every area a group heading that exists", () => {
    const groups = new Set(STAFF_ROUTE_GROUPS.map((group) => group.id));

    for (const route of STAFF_ROUTES) expect(groups.has(route.group), `${route.id} names an unknown group`).toBe(true);
  });

  it("combines the routes of every role a person holds without duplicates", () => {
    expect(routesFor(["KITCHEN", "ADMIN"])).toHaveLength(STAFF_ROUTES.length);
    expect(routesFor(["CASHIER", "KITCHEN"]).map((route) => route.id)).toEqual(["home", "order-entry", "shift", "orders", "tabs", "kitchen", "discounts", "payments"]);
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
    const refusedToCashier: readonly StaffRouteId[] = ["menu", "categories", "tables", "kitchen", "promotions", "reports", "audit", "privacy", "staff", "settings", "registers", "printers", "offline"];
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

  it("starts the terminal roles on their launcher and the console roles on New order", () => {
    expect(homePathFor(["ADMIN"])).toBe("/order-entry");
    expect(homePathFor(["MANAGER"])).toBe("/order-entry");
    expect(homePathFor(["CASHIER"])).toBe("/home");
    expect(homePathFor(["KITCHEN"])).toBe("/home");
    expect(homePathFor(["CASHIER", "KITCHEN"])).toBe("/home");
  });

  it("starts a demo visitor where the experience they chose starts", () => {
    // A visitor with no station works the sidebar, so they land on an area inside the console shell; one who
    // chose a station lands on that station's launcher, which is the screen the demo is of.
    expect(homePathFor(["DEMO"])).toBe("/orders");
    expect(roleHomeFor(["DEMO"])).toBeNull();
    expect(homePathFor(["DEMO", "CASHIER"])).toBe("/home");
    expect(roleHomeFor(["DEMO", "CASHIER"])).toBe("cashier");
    expect(homePathFor(["DEMO", "KITCHEN"])).toBe("/home");
    expect(roleHomeFor(["DEMO", "KITCHEN"])).toBe("kitchen");
  });

  it("keeps the launcher to the two roles that work a terminal", () => {
    const route = STAFF_ROUTES.find((candidate) => candidate.id === "home");

    expect(route).toMatchObject({ href: "/home", label: "Home", group: "operations", roles: ["CASHIER", "KITCHEN"] });
    expect(STAFF_ROUTES[0]).toBe(route);
    expect(canAccessRoute(["ADMIN"], "home")).toBe(false);
    expect(canAccessRoute(["MANAGER"], "home")).toBe(false);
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
    // A cashier lands on the launcher, whose primary tile is New order: a counter terminal still opens on selling.
    expect(homePathFor(["CASHIER"])).toBe("/home");
  });

  it("names every role the API issues, the demo visitor included", () => {
    // DEMO is last on purpose: it is not a job in a restaurant, it is the public read-only session.
    const roles: readonly StaffRole[] = ["ADMIN", "MANAGER", "CASHIER", "KITCHEN", "DEMO"];

    expect(Object.keys(STAFF_ROLE_LABELS)).toEqual([...roles]);
    expect(roles.map((role) => STAFF_ROLE_LABELS[role])).toEqual(["Administrator", "Manager", "Cashier", "Kitchen staff", "Demo (read-only)"]);
  });
});
