/**
 * Roles the QuickDish API issues to staff (`StaffProfile.roles` in the contract).
 *
 * `DEMO` is the public read-only demo visitor. It is not assignable by a restaurant — the API answers `400` to
 * an invitation or role change naming it, and it is absent from the contract's `StaffRoleName` so no role
 * picker offers it. The only `DEMO` account is the one the operator-only seed route creates in the demo tenant.
 */
export type StaffRole = "ADMIN" | "MANAGER" | "CASHIER" | "KITCHEN" | "DEMO";

/** The non-secret profile the console shows. It is only ever read from the verified session cookie. */
export interface StaffProfile {
  id: string;
  restaurantId: string;
  email: string;
  displayName: string;
  roles: StaffRole[];
}

export type StaffRouteId = "home" | "order-entry" | "shift" | "menu" | "categories" | "tables" | "orders" | "tabs" | "discounts" | "promotions" | "payments" | "reports" | "audit" | "privacy" | "kitchen" | "staff" | "settings" | "registers" | "printers" | "offline";

/** The tile launchers, one per role that starts its shift on a terminal rather than in the console. */
export type RoleHomeId = "cashier" | "kitchen";

/** The bands the navigation groups its areas into, in the order they appear. */
export type StaffRouteGroupId = "setup" | "operations" | "sales" | "administration";

export interface StaffRouteGroup {
  id: StaffRouteGroupId;
  label: string;
}

export interface StaffRoute {
  id: StaffRouteId;
  href: `/${string}`;
  label: string;
  group: StaffRouteGroupId;
  roles: readonly StaffRole[];
}

/** Group headings, in navigation order. A group only appears when a role grants one of its areas. */
export const STAFF_ROUTE_GROUPS: readonly StaffRouteGroup[] = [
  { id: "setup", label: "Setup" },
  { id: "operations", label: "Operations" },
  { id: "sales", label: "Sales" },
  { id: "administration", label: "Administration" },
];

/**
 * Every console area, in navigation order, and the roles that may open it. The same table drives the
 * navigation, the page guards and the first screen after sign-in, so hiding a link and refusing a route
 * cannot drift apart. The backend still enforces its own roles on every call.
 */
export const STAFF_ROUTES: readonly StaffRoute[] = [
  // Declaration order decides where each role lands. The counter and the kitchen work a terminal rather than the
  // console, so they start on their tile launcher; it is granted to nobody else, which is why a shift lead and the
  // owner still open on New order. A role is listed when it can do something useful on the screen, not merely
  // read one number on it.
  { id: "home", href: "/home", label: "Home", group: "operations", roles: ["CASHIER", "KITCHEN"] },
  { id: "order-entry", href: "/order-entry", label: "New order", group: "operations", roles: ["ADMIN", "MANAGER", "CASHIER"] },
  // The drawer screen comes straight after New order: a cashier opens a shift before taking the first peso, and
  // the same screen is where a manager counts the day out. It is never the first screen, so nobody lands on a
  // day close when they meant to serve a customer.
  { id: "shift", href: "/shift", label: "Shift", group: "operations", roles: ["ADMIN", "MANAGER", "CASHIER"] },
  { id: "orders", href: "/orders", label: "Orders", group: "operations", roles: ["ADMIN", "MANAGER", "CASHIER"] },
  { id: "tabs", href: "/tabs", label: "Tabs", group: "operations", roles: ["ADMIN", "MANAGER", "CASHIER"] },
  { id: "menu", href: "/menu", label: "Menu", group: "setup", roles: ["ADMIN", "MANAGER"] },
  { id: "categories", href: "/categories", label: "Categories", group: "setup", roles: ["ADMIN", "MANAGER"] },
  { id: "tables", href: "/tables", label: "Tables & QR", group: "setup", roles: ["ADMIN", "MANAGER"] },
  { id: "kitchen", href: "/kitchen", label: "Kitchen", group: "operations", roles: ["ADMIN", "MANAGER", "KITCHEN"] },
  { id: "discounts", href: "/discounts", label: "Discount claims", group: "sales", roles: ["ADMIN", "MANAGER", "CASHIER"] },
  { id: "promotions", href: "/promotions", label: "Promotions", group: "sales", roles: ["ADMIN"] },
  { id: "payments", href: "/payments", label: "Payments", group: "sales", roles: ["ADMIN", "MANAGER", "CASHIER"] },
  { id: "reports", href: "/reports", label: "Reports", group: "sales", roles: ["ADMIN", "MANAGER"] },
  { id: "audit", href: "/audit", label: "Audit log", group: "administration", roles: ["ADMIN", "MANAGER"] },
  // Data-subject requests are answered by the person who can also erase a team member and read a claim's
  // evidence, which is the administrator and nobody else.
  { id: "privacy", href: "/privacy", label: "Privacy", group: "administration", roles: ["ADMIN"] },
  { id: "staff", href: "/staff", label: "Staff", group: "administration", roles: ["ADMIN"] },
  { id: "settings", href: "/settings", label: "Settings", group: "administration", roles: ["ADMIN"] },
  // Last in declaration order, so adding them moves nobody's landing screen. A shift lead is listed beside the
  // owner on both: naming the drawers and pairing the printers is floor work, and a manager is who does it when
  // a device is swapped mid-service.
  { id: "registers", href: "/registers", label: "Registers", group: "administration", roles: ["ADMIN", "MANAGER"] },
  { id: "printers", href: "/printers", label: "Printers", group: "administration", roles: ["ADMIN", "MANAGER"] },
  // Deciding what happens to an act a terminal took offline and the server refused is a correction rather than a
  // sale, which is why the counter is not listed: a cashier keeps selling for cash while the line is down, and a
  // shift lead settles whatever could not be applied afterwards.
  { id: "offline", href: "/offline", label: "Offline queue", group: "administration", roles: ["ADMIN", "MANAGER"] },
];

export const STAFF_ROLE_LABELS: Readonly<Record<StaffRole, string>> = {
  ADMIN: "Administrator",
  MANAGER: "Manager",
  CASHIER: "Cashier",
  KITCHEN: "Kitchen staff",
  DEMO: "Demo (read-only)",
};

/** True when these roles are the public read-only demo visitor's. */
export function isDemoRole(roles: readonly StaffRole[]): boolean {
  return roles.includes("DEMO");
}

/**
 * The problem slug the API and the BFF both answer a demo write with, and the one sentence every console
 * screen maps it to. Kept beside the role so the refusal and its wording cannot drift apart.
 */
export const DEMO_READ_ONLY_CODE = "demo-read-only";
export const DEMO_READ_ONLY_MESSAGE = "Demo is read-only. Create a restaurant account to make changes.";

/**
 * Where a demo visitor lands. It must be an area inside the console shell, so the first screen of the demo
 * carries the sidebar, the account menu and the read-only banner. Orders is the one every demo tenant has
 * something to show on.
 */
export const DEMO_HOME_PATH = "/orders";

function holdsAny(held: readonly StaffRole[], allowed: readonly StaffRole[]): boolean {
  // The demo session reads every area. Stating that once here, rather than adding "DEMO" to all seventeen
  // rows of STAFF_ROUTES, is what keeps a route added next month reachable without anyone remembering this
  // feature — the same reason the API refuses writes by method rather than by an allowlist of paths. What a
  // demo session may actually read is still the API's decision, through the permission matrix.
  if (isDemoRole(held)) return true;
  return held.some((role) => allowed.includes(role));
}

/** The routes a person with these roles may see, in navigation order. */
export function routesFor(roles: readonly StaffRole[]): StaffRoute[] {
  return STAFF_ROUTES.filter((route) => holdsAny(roles, route.roles));
}

/** The same routes as `routesFor`, banded by group. Groups a role cannot open at all are left out. */
export function groupedRoutesFor(roles: readonly StaffRole[]): Array<StaffRouteGroup & { routes: StaffRoute[] }> {
  const granted = routesFor(roles);
  // Administrators and the demo Admin experience do not work the floor, so Operations stays out of their
  // navigation. Station demos keep the band for their role-specific workflow. Routes stay granted: only the
  // sidebar band is hidden, and the first screen after sign-in is unchanged.
  const hidesOperations = roles.includes("ADMIN") || (roles.length === 1 && isDemoRole(roles));
  const hidden: StaffRouteGroupId | null = hidesOperations ? "operations" : null;
  return STAFF_ROUTE_GROUPS.filter((group) => group.id !== hidden)
    .map((group) => ({ ...group, routes: granted.filter((route) => route.group === group.id) }))
    .filter((group) => group.routes.length > 0);
}

export function canAccessRoute(roles: readonly StaffRole[], id: StaffRouteId): boolean {
  return routesFor(roles).some((route) => route.id === id);
}

/** Where a person lands after signing in, or `null` when no role grants any area. */
export function homePathFor(roles: readonly StaffRole[]): string | null {
  // A demo visitor is granted every route, so the first one in declaration order would be the tile launcher
  // at /home — a screen with no sidebar and no way back into the console. Name their landing area instead,
  // unless they chose a station demo, which is the launcher by definition.
  if (isDemoRole(roles)) return roleHomeFor(roles) ? "/home" : DEMO_HOME_PATH;
  return routesFor(roles)[0]?.href ?? null;
}

/**
 * The launcher these roles start on, or `null` when they land on an area instead. A person who both sells and
 * cooks gets the cashier launcher, because it is the larger of the two jobs and the kitchen board is one tap away.
 */
export function roleHomeFor(roles: readonly StaffRole[]): RoleHomeId | null {
  // A demo visitor who chose a station demo holds that station's role alongside DEMO, and starts where the
  // real station does. One who chose the console belongs to neither: they work the sidebar, and visit /home
  // to see what both terminals look like.
  if (isDemoRole(roles)) {
    if (roles.includes("CASHIER")) return "cashier";
    if (roles.includes("KITCHEN")) return "kitchen";
    return null;
  }
  if (!canAccessRoute(roles, "home")) return null;
  return roles.includes("CASHIER") ? "cashier" : "kitchen";
}

export function routeLabel(id: StaffRouteId): string {
  const route = STAFF_ROUTES.find((candidate) => candidate.id === id);
  if (!route) throw new Error(`Unknown staff route ${id}.`);
  return route.label;
}
