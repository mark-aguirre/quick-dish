/** Roles the QuickDish API issues to staff (`StaffProfile.roles` in the contract). */
export type StaffRole = "ADMIN" | "KITCHEN";

/** The non-secret profile the console shows. It is only ever read from the verified session cookie. */
export interface StaffProfile {
  id: string;
  restaurantId: string;
  email: string;
  displayName: string;
  roles: StaffRole[];
}

export type StaffRouteId = "menu" | "categories" | "tables" | "orders" | "discounts" | "promotions" | "payments" | "reports" | "kitchen" | "staff" | "settings";

export interface StaffRoute {
  id: StaffRouteId;
  href: `/${string}`;
  label: string;
  roles: readonly StaffRole[];
}

/**
 * Every console area, in navigation order, and the roles that may open it. The same table drives the
 * navigation, the page guards and the first screen after sign-in, so hiding a link and refusing a route
 * cannot drift apart. The backend still enforces its own roles on every call.
 */
export const STAFF_ROUTES: readonly StaffRoute[] = [
  { id: "menu", href: "/menu", label: "Menu", roles: ["ADMIN"] },
  { id: "categories", href: "/categories", label: "Categories", roles: ["ADMIN"] },
  { id: "tables", href: "/tables", label: "Tables & QR", roles: ["ADMIN"] },
  { id: "orders", href: "/orders", label: "Orders", roles: ["ADMIN"] },
  { id: "discounts", href: "/discounts", label: "Discount claims", roles: ["ADMIN"] },
  { id: "promotions", href: "/promotions", label: "Promotions", roles: ["ADMIN"] },
  { id: "payments", href: "/payments", label: "Payments", roles: ["ADMIN"] },
  { id: "reports", href: "/reports", label: "Reports", roles: ["ADMIN"] },
  { id: "kitchen", href: "/kitchen", label: "Kitchen", roles: ["ADMIN", "KITCHEN"] },
  { id: "staff", href: "/staff", label: "Staff", roles: ["ADMIN"] },
  { id: "settings", href: "/settings", label: "Settings", roles: ["ADMIN"] },
];

export const STAFF_ROLE_LABELS: Readonly<Record<StaffRole, string>> = {
  ADMIN: "Administrator",
  KITCHEN: "Kitchen staff",
};

function holdsAny(held: readonly StaffRole[], allowed: readonly StaffRole[]): boolean {
  return held.some((role) => allowed.includes(role));
}

/** The routes a person with these roles may see, in navigation order. */
export function routesFor(roles: readonly StaffRole[]): StaffRoute[] {
  return STAFF_ROUTES.filter((route) => holdsAny(roles, route.roles));
}

export function canAccessRoute(roles: readonly StaffRole[], id: StaffRouteId): boolean {
  return routesFor(roles).some((route) => route.id === id);
}

/** Where a person lands after signing in, or `null` when no role grants any area. */
export function homePathFor(roles: readonly StaffRole[]): string | null {
  return routesFor(roles)[0]?.href ?? null;
}

export function routeLabel(id: StaffRouteId): string {
  const route = STAFF_ROUTES.find((candidate) => candidate.id === id);
  if (!route) throw new Error(`Unknown staff route ${id}.`);
  return route.label;
}
