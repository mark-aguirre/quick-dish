import type { paths } from "./generated/schema";

export type HttpMethod = "get" | "put" | "post" | "delete" | "patch";

/**
 * Contract paths this client may call. Operator-only (`/api/internal`) and PayMongo (`/api/webhooks`)
 * operations are server-to-server concerns of other callers and are deliberately not reachable here.
 */
export type ClientPath = Exclude<keyof paths, `/api/internal/${string}` | `/api/webhooks/${string}`>;

type DefinedMethods<P extends ClientPath> = {
  [M in HttpMethod as [NonNullable<paths[P][M]>] extends [never] ? never : M]: true;
};

type OperationAllowlist = { readonly [P in ClientPath]: DefinedMethods<P> };

/**
 * Runtime allowlist of every callable operation. The `satisfies` clause ties it to the generated
 * schema: regenerating the schema with a path or method added, removed or renamed fails type-checking
 * until this table is updated.
 */
export const ALLOWED_OPERATIONS = {
  "/api/staff/v1/auth/signup": { post: true },
  "/api/staff/v1/auth/login": { post: true },
  "/api/staff/v1/auth/refresh": { post: true },
  "/api/staff/v1/auth/logout": { post: true },
  "/api/staff/v1/auth/invitation/accept": { post: true },
  "/api/staff/v1/auth/password-reset": { post: true },
  "/api/staff/v1/auth/password-reset/confirm": { post: true },
  "/api/staff/v1/categories": { get: true, post: true },
  "/api/staff/v1/categories/{categoryId}": { get: true, put: true, delete: true },
  "/api/staff/v1/products": { get: true, post: true },
  "/api/staff/v1/products/{productId}": { get: true, put: true, delete: true },
  "/api/staff/v1/products/{productId}/availability": { patch: true },
  "/api/staff/v1/products/{productId}/restock": { post: true },
  "/api/staff/v1/product-images": { post: true },
  "/api/staff/v1/product-images/{imageId}": { get: true },
  "/api/staff/v1/tables": { get: true, post: true },
  "/api/staff/v1/tables/{tableId}": { patch: true },
  "/api/staff/v1/tables/{tableId}/chairs": { get: true, post: true },
  "/api/staff/v1/tables/{tableId}/chairs/{chairId}": { patch: true },
  "/api/staff/v1/tables/{tableId}/chairs/reorder": { post: true },
  "/api/staff/v1/tables/{tableId}/chairs/archive": { post: true },
  "/api/staff/v1/tables/{tableId}/chairs/{chairId}/regenerate-token": { post: true },
  "/api/staff/v1/tables/{tableId}/chairs/{chairId}/qr.svg": { get: true },
  "/api/staff/v1/tables/{tableId}/chairs/{chairId}/ordering-link": { get: true },
  "/api/staff/v1/tables/{tableId}/regenerate-token": { post: true },
  "/api/staff/v1/tables/{tableId}/qr.svg": { get: true },
  "/api/public/v1/tables/{scene}/menu": { get: true },
  "/api/public/v1/tables/{scene}/product-images/{imageId}": { get: true },
  "/api/public/v1/tables/{scene}/quote": { post: true },
  "/api/public/v1/tables/{scene}/checkout": { post: true },
  "/api/public/v1/orders/{publicId}": { get: true },
  "/api/public/v1/orders/{publicId}/payment": { post: true },
  "/api/public/v1/orders/{publicId}/receipt": { get: true },
  "/api/public/v1/tables/{scene}/tab": { post: true },
  "/api/public/v1/tables/{scene}/rounds": { post: true },
  "/api/public/v1/tabs/{publicId}": { get: true },
  "/api/public/v1/tabs/{publicId}/splits": { post: true },
  "/api/public/v1/tabs/{publicId}/splits/{splitId}/cancel": { post: true },
  "/api/public/v1/tabs/{publicId}/shares/{shareId}/payment": { post: true },
  "/api/public/v1/tabs/{publicId}/shares/{shareId}/receipt": { get: true },
  "/api/staff/v1/tabs": { get: true, post: true },
  "/api/staff/v1/tabs/{tabId}": { get: true },
  "/api/staff/v1/tabs/{tabId}/rounds": { post: true },
  "/api/staff/v1/tabs/{tabId}/splits": { post: true },
  "/api/staff/v1/tabs/{tabId}/close": { post: true },
  "/api/staff/v1/tabs/{tabId}/move": { post: true },
  "/api/staff/v1/tabs/{tabId}/shares/{shareId}/void": { post: true },
  "/api/staff/v1/tabs/{tabId}/shares/{shareId}/refunds": { post: true },
  "/api/staff/v1/tabs/{tabId}/shares/{shareId}/cash-payment": { post: true },
  "/api/staff/v1/tabs/{tabId}/shares/{shareId}/receipt": { get: true },
  "/api/staff/v1/discount-claims": { get: true },
  "/api/staff/v1/discount-claims/{claimId}": { get: true },
  "/api/staff/v1/discount-claims/{claimId}/verify": { post: true },
  "/api/staff/v1/discount-claims/{claimId}/reject": { post: true },
  "/api/staff/v1/kitchen/orders": { get: true },
  "/api/staff/v1/kitchen/orders/{orderId}": { get: true },
  "/api/staff/v1/kitchen/orders/{orderId}/transitions": { post: true },
  "/api/staff/v1/kitchen/stations": { get: true, post: true },
  "/api/staff/v1/kitchen/stations/{stationId}": { put: true, delete: true },
  "/api/staff/v1/kitchen/events": { get: true },
  "/api/staff/v1/orders": { get: true, post: true },
  "/api/staff/v1/orders/{orderId}": { get: true },
  "/api/staff/v1/orders/{orderId}/cancel": { post: true },
  "/api/staff/v1/orders/{orderId}/refunds": { post: true },
  "/api/staff/v1/orders/{orderId}/cash-payment": { post: true },
  "/api/staff/v1/orders/{orderId}/receipt": { get: true },
  "/api/staff/v1/orders/{orderId}/receipt/prints": { post: true },
  "/api/staff/v1/payments": { get: true },
  "/api/staff/v1/shifts": { get: true, post: true },
  "/api/staff/v1/shifts/current": { get: true },
  "/api/staff/v1/shifts/{shiftId}": { get: true },
  "/api/staff/v1/shifts/{shiftId}/close": { post: true },
  "/api/staff/v1/shifts/{shiftId}/cash-movements": { post: true },
  "/api/staff/v1/shifts/{shiftId}/variance-approval": { post: true },
  "/api/staff/v1/shifts/{shiftId}/x-reads": { post: true },
  "/api/staff/v1/z-reads": { get: true, post: true },
  "/api/staff/v1/z-reads/{zReadId}": { get: true },
  "/api/staff/v1/reports/sales": { get: true },
  "/api/staff/v1/reports/sales/export.csv": { get: true },
  "/api/staff/v1/reports/breakdown": { get: true },
  "/api/staff/v1/reports/breakdown/export.csv": { get: true },
  "/api/staff/v1/reports/payments": { get: true },
  "/api/staff/v1/reports/payments/export.csv": { get: true },
  "/api/staff/v1/reports/statutory-discounts": { get: true },
  "/api/staff/v1/reports/statutory-discounts/export.csv": { get: true },
  "/api/staff/v1/promotions": { get: true, post: true },
  "/api/staff/v1/promotions/{promotionId}": { get: true, put: true },
  "/api/staff/v1/promotions/{promotionId}/publish": { post: true },
  "/api/staff/v1/promotions/{promotionId}/pause": { post: true },
  "/api/staff/v1/promotions/{promotionId}/resume": { post: true },
  "/api/staff/v1/promotions/{promotionId}/archive": { post: true },
  "/api/staff/v1/promotions/{promotionId}/analytics": { get: true },
  "/api/staff/v1/audit-events": { get: true },
  "/api/staff/v1/privacy/notice": { get: true },
  "/api/staff/v1/privacy/notice/publish": { post: true },
  "/api/staff/v1/privacy/requests": { get: true, post: true },
  "/api/staff/v1/privacy/requests/{requestId}": { get: true },
  "/api/staff/v1/privacy/requests/{requestId}/identity": { post: true },
  "/api/staff/v1/privacy/requests/{requestId}/claims": { post: true },
  "/api/staff/v1/privacy/requests/{requestId}/fulfilment": { post: true },
  "/api/staff/v1/privacy/requests/{requestId}/closure": { post: true },
  "/api/staff/v1/privacy/requests/{requestId}/access-pack": { get: true },
  "/api/staff/v1/privacy/claim-search": { get: true },
  "/api/staff/v1/overrides": { post: true },
  "/api/staff/v1/settings": { get: true, put: true },
  "/api/staff/v1/settings/ordering/pause": { post: true },
  "/api/staff/v1/settings/ordering/resume": { post: true },
  "/api/staff/v1/staff": { get: true, post: true },
  "/api/staff/v1/staff/{staffId}": { get: true },
  "/api/staff/v1/staff/{staffId}/invitation": { post: true },
  "/api/staff/v1/staff/{staffId}/roles": { put: true },
  "/api/staff/v1/staff/{staffId}/deactivate": { post: true },
  "/api/staff/v1/staff/{staffId}/reactivate": { post: true },
  "/api/staff/v1/staff/{staffId}/password-reset": { post: true },
} satisfies OperationAllowlist;

const allowlist: Readonly<Record<string, Readonly<Partial<Record<HttpMethod, true>>>>> = ALLOWED_OPERATIONS;

/** True only for a method and path template that the contract defines and this client exposes. */
export function isAllowedOperation(method: string, path: string): boolean {
  if (!Object.hasOwn(allowlist, path)) return false;
  return Object.hasOwn(allowlist[path] as object, method);
}
