import { ApiClientError, ApiHttpError, createApiClient } from "@quickdish/api-client";
import type { ApiRawResult, ClientPath, HttpMethod, paths } from "@quickdish/api-client";
import { NextResponse } from "next/server";
import { clientAddress, isSameOriginMutation, parseRetryAfter, problemResponse, readBoundedBody, safeRequestId } from "./request-guards";
import { refreshSession, withValidSessionRefreshLease } from "./session-refresh";
import type { SessionRefreshLease } from "./session-refresh";
import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE, isDemoRole } from "./staff-access";
import type { StaffRole } from "./staff-access";
import { StaffConfigError, staffApiBaseUrl } from "./staff-env";
import { ACCESS_COOKIE, REFRESH_COOKIE, clearSessionCookies, readCookie, readRequestSession, setSessionCookies } from "./staff-session";
import type { StaffCredentials } from "./staff-session";

/**
 * The one path under `/auth` this proxy may reach. Every other auth route is handled by its own BFF route,
 * because the caller proves itself with the body and the answer carries tokens this proxy must never relay.
 * Unlocking a locked terminal is the opposite: it needs the session cookie this proxy already holds, it returns
 * the profile that session already had, and no token changes hands.
 */
type SessionAuthPath = "/api/staff/v1/auth/unlock";
type StaffResourcePath = Exclude<
  Extract<ClientPath, `/api/staff/v1/${string}`>,
  Exclude<Extract<ClientPath, `/api/staff/v1/auth/${string}`>, SessionAuthPath>
>;
type MethodsOf<P extends StaffResourcePath> = { [M in HttpMethod]: [NonNullable<paths[P][M]>] extends [never] ? never : M }[HttpMethod];

interface OperationSpec<P extends StaffResourcePath = StaffResourcePath, M extends HttpMethod = HttpMethod> {
  method: M;
  path: P;
  /** Roles that may use the operation through this console. A person needs at least one. */
  roles: readonly StaffRole[];
  /** What the browser sends: nothing, a JSON document or a multipart upload. */
  body: "none" | "json" | "multipart";
  /** What the backend answers with: JSON, a binary file, a CSV download or a live event stream. */
  response: "json" | "binary" | "stream" | "csv";
}

/** Type-checks that the method exists for the path in the generated contract; regenerating the contract breaks the build, not production. */
function operation<P extends StaffResourcePath, M extends MethodsOf<P>>(spec: OperationSpec<P, M>): OperationSpec<P, M> {
  return spec;
}

const ADMIN: readonly StaffRole[] = ["ADMIN"];
const ADMIN_OR_MANAGER: readonly StaffRole[] = ["ADMIN", "MANAGER"];
/** Whoever works a ticket: the board, its transitions and its stream. */
const KITCHEN_LINE: readonly StaffRole[] = ["ADMIN", "MANAGER", "KITCHEN"];
/** Whoever serves a diner at the counter. */
const COUNTER: readonly StaffRole[] = ["ADMIN", "MANAGER", "CASHIER"];
const ANY_STAFF: readonly StaffRole[] = ["ADMIN", "MANAGER", "CASHIER", "KITCHEN"];

/**
 * The closed set of backend operations the console may reach, keyed by the contract's operation ids. A route
 * handler names one of these; nothing in a request can choose another path, method or host.
 *
 * An operation's roles are the union of the roles that hold its permission outright and the roles that may
 * exercise it only under a manager override: the proxy admits the attempt and the API decides. Without that a
 * cashier's refund would be refused here, the API would never answer `override-required`, and the override
 * prompt could never open.
 */
export const STAFF_OPERATIONS = {
  listCategories: operation({ method: "get", path: "/api/staff/v1/categories", roles: COUNTER, body: "none", response: "json" }),
  createCategory: operation({ method: "post", path: "/api/staff/v1/categories", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  getCategory: operation({ method: "get", path: "/api/staff/v1/categories/{categoryId}", roles: COUNTER, body: "none", response: "json" }),
  updateCategory: operation({ method: "put", path: "/api/staff/v1/categories/{categoryId}", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  deleteCategory: operation({ method: "delete", path: "/api/staff/v1/categories/{categoryId}", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  listProducts: operation({ method: "get", path: "/api/staff/v1/products", roles: COUNTER, body: "none", response: "json" }),
  createProduct: operation({ method: "post", path: "/api/staff/v1/products", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  getProduct: operation({ method: "get", path: "/api/staff/v1/products/{productId}", roles: COUNTER, body: "none", response: "json" }),
  updateProduct: operation({ method: "put", path: "/api/staff/v1/products/{productId}", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  deleteProduct: operation({ method: "delete", path: "/api/staff/v1/products/{productId}", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  setProductAvailability: operation({ method: "patch", path: "/api/staff/v1/products/{productId}/availability", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  restockProduct: operation({ method: "post", path: "/api/staff/v1/products/{productId}/restock", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  uploadProductImage: operation({ method: "post", path: "/api/staff/v1/product-images", roles: ADMIN_OR_MANAGER, body: "multipart", response: "json" }),
  getProductImage: operation({ method: "get", path: "/api/staff/v1/product-images/{imageId}", roles: COUNTER, body: "none", response: "binary" }),
  listTables: operation({ method: "get", path: "/api/staff/v1/tables", roles: COUNTER, body: "none", response: "json" }),
  createTable: operation({ method: "post", path: "/api/staff/v1/tables", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  updateTable: operation({ method: "patch", path: "/api/staff/v1/tables/{tableId}", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  listTableChairs: operation({ method: "get", path: "/api/staff/v1/tables/{tableId}/chairs", roles: COUNTER, body: "none", response: "json" }),
  addTableChair: operation({ method: "post", path: "/api/staff/v1/tables/{tableId}/chairs", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  updateTableChair: operation({ method: "patch", path: "/api/staff/v1/tables/{tableId}/chairs/{chairId}", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  reorderTableChairs: operation({ method: "post", path: "/api/staff/v1/tables/{tableId}/chairs/reorder", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  archiveTableChairs: operation({ method: "post", path: "/api/staff/v1/tables/{tableId}/chairs/archive", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  regenerateChairToken: operation({ method: "post", path: "/api/staff/v1/tables/{tableId}/chairs/{chairId}/regenerate-token", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  downloadChairQr: operation({ method: "get", path: "/api/staff/v1/tables/{tableId}/chairs/{chairId}/qr.svg", roles: COUNTER, body: "none", response: "binary" }),
  getChairOrderingLink: operation({ method: "get", path: "/api/staff/v1/tables/{tableId}/chairs/{chairId}/ordering-link", roles: COUNTER, body: "none", response: "json" }),
  regenerateTableToken: operation({ method: "post", path: "/api/staff/v1/tables/{tableId}/regenerate-token", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  downloadTableQr: operation({ method: "get", path: "/api/staff/v1/tables/{tableId}/qr.svg", roles: COUNTER, body: "none", response: "binary" }),
  listKitchenOrders: operation({ method: "get", path: "/api/staff/v1/kitchen/orders", roles: KITCHEN_LINE, body: "none", response: "json" }),
  getKitchenOrder: operation({ method: "get", path: "/api/staff/v1/kitchen/orders/{orderId}", roles: KITCHEN_LINE, body: "none", response: "json" }),
  listKitchenStations: operation({ method: "get", path: "/api/staff/v1/kitchen/stations", roles: KITCHEN_LINE, body: "none", response: "json" }),
  createKitchenStation: operation({ method: "post", path: "/api/staff/v1/kitchen/stations", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  updateKitchenStation: operation({ method: "put", path: "/api/staff/v1/kitchen/stations/{stationId}", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  deleteKitchenStation: operation({ method: "delete", path: "/api/staff/v1/kitchen/stations/{stationId}", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  transitionKitchenOrder: operation({ method: "post", path: "/api/staff/v1/kitchen/orders/{orderId}/transitions", roles: KITCHEN_LINE, body: "json", response: "json" }),
  streamKitchenEvents: operation({ method: "get", path: "/api/staff/v1/kitchen/events", roles: KITCHEN_LINE, body: "none", response: "stream" }),
  listStaffOrders: operation({ method: "get", path: "/api/staff/v1/orders", roles: ANY_STAFF, body: "none", response: "json" }),
  createStaffOrder: operation({ method: "post", path: "/api/staff/v1/orders", roles: COUNTER, body: "json", response: "json" }),
  collectOrderCash: operation({ method: "post", path: "/api/staff/v1/orders/{orderId}/cash-payment", roles: COUNTER, body: "json", response: "json" }),
  getStaffOrder: operation({ method: "get", path: "/api/staff/v1/orders/{orderId}", roles: ANY_STAFF, body: "none", response: "json" }),
  cancelStaffOrder: operation({ method: "post", path: "/api/staff/v1/orders/{orderId}/cancel", roles: COUNTER, body: "json", response: "json" }),
  createOrderRefund: operation({ method: "post", path: "/api/staff/v1/orders/{orderId}/refunds", roles: COUNTER, body: "json", response: "json" }),
  // Correcting an unpaid counter sale: one act that cancels the original and creates the successor. It is the
  // counter's, and it needs no manager, because nobody has paid anything yet.
  correctStaffOrder: operation({ method: "post", path: "/api/staff/v1/orders/{orderId}/correction", roles: COUNTER, body: "json", response: "json" }),
  // Carts parked at the counter. Holding, listing, recalling and discarding one charges nobody and reserves
  // nothing, so they are the counter's own acts under the permission that creates an order.
  listHeldCarts: operation({ method: "get", path: "/api/staff/v1/held-carts", roles: COUNTER, body: "none", response: "json" }),
  holdCart: operation({ method: "post", path: "/api/staff/v1/held-carts", roles: COUNTER, body: "json", response: "json" }),
  recallCart: operation({ method: "post", path: "/api/staff/v1/held-carts/{cartId}/recall", roles: COUNTER, body: "json", response: "json" }),
  discardHeldCart: operation({ method: "post", path: "/api/staff/v1/held-carts/{cartId}/discard", roles: COUNTER, body: "json", response: "json" }),
  getStaffOrderReceipt: operation({ method: "get", path: "/api/staff/v1/orders/{orderId}/receipt", roles: COUNTER, body: "none", response: "json" }),
  recordReceiptPrint: operation({ method: "post", path: "/api/staff/v1/orders/{orderId}/receipt/prints", roles: COUNTER, body: "json", response: "json" }),
  listDiscountClaims: operation({ method: "get", path: "/api/staff/v1/discount-claims", roles: COUNTER, body: "none", response: "json" }),
  getDiscountClaim: operation({ method: "get", path: "/api/staff/v1/discount-claims/{claimId}", roles: COUNTER, body: "none", response: "json" }),
  verifyDiscountClaim: operation({ method: "post", path: "/api/staff/v1/discount-claims/{claimId}/verify", roles: COUNTER, body: "json", response: "json" }),
  rejectDiscountClaim: operation({ method: "post", path: "/api/staff/v1/discount-claims/{claimId}/reject", roles: COUNTER, body: "json", response: "json" }),
  listStaffPayments: operation({ method: "get", path: "/api/staff/v1/payments", roles: COUNTER, body: "none", response: "json" }),
  // The payments nobody has resolved, and the three safe acts on one. Each act is admitted here and decided by
  // the API, which holds the permission the chosen act actually needs; no act here marks anything paid.
  listPaymentAttention: operation({ method: "get", path: "/api/staff/v1/payments/attention", roles: COUNTER, body: "none", response: "json" }),
  actOnPaymentAttention: operation({ method: "post", path: "/api/staff/v1/payments/{paymentId}/attention-action", roles: COUNTER, body: "json", response: "json" }),
  // Settling one bill across several tenders. Reading the balance is the counter's, and so is each allocation:
  // the API holds PAYMENT_READ for the read and PAYMENT_CASH_COLLECT for both allocations, and nothing here
  // marks a bill paid — a cash allocation is money in the drawer and an online one waits for its webhook.
  getSubjectSettlement: operation({ method: "get", path: "/api/staff/v1/settlements/{subjectKind}/{subjectId}", roles: COUNTER, body: "none", response: "json" }),
  addCashAllocation: operation({ method: "post", path: "/api/staff/v1/settlements/{subjectKind}/{subjectId}/cash-allocations", roles: COUNTER, body: "json", response: "json" }),
  startOnlineAllocation: operation({ method: "post", path: "/api/staff/v1/settlements/{subjectKind}/{subjectId}/online-allocations", roles: COUNTER, body: "json", response: "json" }),
  // The drawer is the counter's: a cashier opens a shift, moves cash in and out of it, counts it and takes an
  // X-read. Closing a business day is a manager's act, so the Z-reads and a variance approval stop at the
  // counter even though they are read from the same screen.
  // Which drawers the restaurant runs. Everyone at the counter reads them, to choose the one they are opening;
  // naming, renaming and retiring one is floor configuration, so it stops at the shift lead.
  listRegisters: operation({ method: "get", path: "/api/staff/v1/registers", roles: COUNTER, body: "none", response: "json" }),
  saveRegister: operation({ method: "post", path: "/api/staff/v1/registers", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  // Which printers a drawer has, and the documents sent to them. Everyone at the counter reads the pairings,
  // because a receipt path has to know whether a device is there at all; pairing one is floor configuration.
  // Queueing is admitted for every station — the API holds RECEIPT_REPRINT for a receipt copy and KITCHEN_BOARD
  // for a ticket, and decides which the body asked for — while reporting an outcome and retrying stay at the
  // counter, which is where the printers are.
  listRegisterPrinters: operation({ method: "get", path: "/api/staff/v1/registers/{registerId}/printers", roles: COUNTER, body: "none", response: "json" }),
  saveRegisterPrinter: operation({ method: "post", path: "/api/staff/v1/registers/{registerId}/printers", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  queuePrintJob: operation({ method: "post", path: "/api/staff/v1/print-jobs", roles: ANY_STAFF, body: "json", response: "json" }),
  reportPrintJobResult: operation({ method: "post", path: "/api/staff/v1/print-jobs/{printJobId}/result", roles: COUNTER, body: "json", response: "json" }),
  retryPrintJob: operation({ method: "post", path: "/api/staff/v1/print-jobs/{printJobId}/retry", roles: COUNTER, body: "json", response: "json" }),
  // Trading for cash while the network is down. Loading the stored catalog and replaying what a terminal queued
  // are counter work, because the counter is who is standing at the till when the line drops; deciding what
  // happens to an act the server refused is a correction, so it stays with the owner and the shift lead.
  getCatalogSnapshot: operation({ method: "get", path: "/api/staff/v1/offline/catalog-snapshot", roles: COUNTER, body: "none", response: "json" }),
  syncOfflineCommands: operation({ method: "post", path: "/api/staff/v1/offline/commands", roles: COUNTER, body: "json", response: "json" }),
  listOfflineConflicts: operation({ method: "get", path: "/api/staff/v1/offline/conflicts", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  openShift: operation({ method: "post", path: "/api/staff/v1/shifts", roles: COUNTER, body: "json", response: "json" }),
  listShifts: operation({ method: "get", path: "/api/staff/v1/shifts", roles: COUNTER, body: "none", response: "json" }),
  getCurrentShift: operation({ method: "get", path: "/api/staff/v1/shifts/current", roles: COUNTER, body: "none", response: "json" }),
  getShift: operation({ method: "get", path: "/api/staff/v1/shifts/{shiftId}", roles: COUNTER, body: "none", response: "json" }),
  closeShift: operation({ method: "post", path: "/api/staff/v1/shifts/{shiftId}/close", roles: COUNTER, body: "json", response: "json" }),
  recordCashMovement: operation({ method: "post", path: "/api/staff/v1/shifts/{shiftId}/cash-movements", roles: COUNTER, body: "json", response: "json" }),
  takeXRead: operation({ method: "post", path: "/api/staff/v1/shifts/{shiftId}/x-reads", roles: COUNTER, body: "none", response: "json" }),
  approveShiftVariance: operation({ method: "post", path: "/api/staff/v1/shifts/{shiftId}/variance-approval", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  takeZRead: operation({ method: "post", path: "/api/staff/v1/z-reads", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  listZReads: operation({ method: "get", path: "/api/staff/v1/z-reads", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  getZRead: operation({ method: "get", path: "/api/staff/v1/z-reads/{zReadId}", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  listStaffTabs: operation({ method: "get", path: "/api/staff/v1/tabs", roles: COUNTER, body: "none", response: "json" }),
  getStaffTab: operation({ method: "get", path: "/api/staff/v1/tabs/{tabId}", roles: COUNTER, body: "none", response: "json" }),
  // Serving a table from the counter: open or join its tab, key a round on it, prepare its bill.
  openStaffTab: operation({ method: "post", path: "/api/staff/v1/tabs", roles: COUNTER, body: "json", response: "json" }),
  addStaffTabRound: operation({ method: "post", path: "/api/staff/v1/tabs/{tabId}/rounds", roles: COUNTER, body: "json", response: "json" }),
  createStaffTabSplit: operation({ method: "post", path: "/api/staff/v1/tabs/{tabId}/splits", roles: COUNTER, body: "json", response: "json" }),
  closeTab: operation({ method: "post", path: "/api/staff/v1/tabs/{tabId}/close", roles: COUNTER, body: "json", response: "json" }),
  moveTab: operation({ method: "post", path: "/api/staff/v1/tabs/{tabId}/move", roles: COUNTER, body: "json", response: "json" }),
  voidTabShare: operation({ method: "post", path: "/api/staff/v1/tabs/{tabId}/shares/{shareId}/void", roles: COUNTER, body: "json", response: "json" }),
  refundTabShare: operation({ method: "post", path: "/api/staff/v1/tabs/{tabId}/shares/{shareId}/refunds", roles: COUNTER, body: "json", response: "json" }),
  collectShareCash: operation({ method: "post", path: "/api/staff/v1/tabs/{tabId}/shares/{shareId}/cash-payment", roles: COUNTER, body: "json", response: "json" }),
  getStaffShareReceipt: operation({ method: "get", path: "/api/staff/v1/tabs/{tabId}/shares/{shareId}/receipt", roles: COUNTER, body: "none", response: "json" }),
  recordShareReceiptPrint: operation({ method: "post", path: "/api/staff/v1/tabs/{tabId}/shares/{shareId}/receipt/prints", roles: COUNTER, body: "json", response: "json" }),
  listPromotions: operation({ method: "get", path: "/api/staff/v1/promotions", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  createPromotion: operation({ method: "post", path: "/api/staff/v1/promotions", roles: ADMIN, body: "json", response: "json" }),
  getPromotion: operation({ method: "get", path: "/api/staff/v1/promotions/{promotionId}", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  updatePromotion: operation({ method: "put", path: "/api/staff/v1/promotions/{promotionId}", roles: ADMIN, body: "json", response: "json" }),
  publishPromotion: operation({ method: "post", path: "/api/staff/v1/promotions/{promotionId}/publish", roles: ADMIN, body: "json", response: "json" }),
  pausePromotion: operation({ method: "post", path: "/api/staff/v1/promotions/{promotionId}/pause", roles: ADMIN, body: "json", response: "json" }),
  resumePromotion: operation({ method: "post", path: "/api/staff/v1/promotions/{promotionId}/resume", roles: ADMIN, body: "json", response: "json" }),
  archivePromotion: operation({ method: "post", path: "/api/staff/v1/promotions/{promotionId}/archive", roles: ADMIN, body: "json", response: "json" }),
  getPromotionAnalytics: operation({ method: "get", path: "/api/staff/v1/promotions/{promotionId}/analytics", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  listStaff: operation({ method: "get", path: "/api/staff/v1/staff", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  inviteStaff: operation({ method: "post", path: "/api/staff/v1/staff", roles: ADMIN, body: "json", response: "json" }),
  resendStaffInvitation: operation({ method: "post", path: "/api/staff/v1/staff/{staffId}/invitation", roles: ADMIN, body: "none", response: "json" }),
  setStaffRoles: operation({ method: "put", path: "/api/staff/v1/staff/{staffId}/roles", roles: ADMIN, body: "json", response: "json" }),
  deactivateStaff: operation({ method: "post", path: "/api/staff/v1/staff/{staffId}/deactivate", roles: ADMIN, body: "none", response: "json" }),
  reactivateStaff: operation({ method: "post", path: "/api/staff/v1/staff/{staffId}/reactivate", roles: ADMIN, body: "none", response: "json" }),
  sendStaffPasswordReset: operation({ method: "post", path: "/api/staff/v1/staff/{staffId}/password-reset", roles: ADMIN, body: "none", response: "json" }),
  // A terminal re-entry code. Any role at a terminal may set their own, which grants them nothing they do not
  // already hold; the API refuses somebody else's code to anyone but an administrator.
  setTerminalPin: operation({ method: "post", path: "/api/staff/v1/staff/{staffId}/terminal-pin", roles: ANY_STAFF, body: "json", response: "json" }),
  // Reopening a locked terminal. The session is kept through the lock, so this returns the same identity and the
  // same roles it already had; it is a credential-checking operation, so a wrong code is relayed as the refusal
  // it is rather than ending the session.
  unlockTerminal: operation({ method: "post", path: "/api/staff/v1/auth/unlock", roles: COUNTER, body: "json", response: "json" }),
  getSalesReport: operation({ method: "get", path: "/api/staff/v1/reports/sales", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  exportSalesReport: operation({ method: "get", path: "/api/staff/v1/reports/sales/export.csv", roles: ADMIN_OR_MANAGER, body: "none", response: "csv" }),
  getSalesBreakdown: operation({ method: "get", path: "/api/staff/v1/reports/breakdown", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  exportSalesBreakdown: operation({ method: "get", path: "/api/staff/v1/reports/breakdown/export.csv", roles: ADMIN_OR_MANAGER, body: "none", response: "csv" }),
  getPaymentReport: operation({ method: "get", path: "/api/staff/v1/reports/payments", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  exportPaymentReport: operation({ method: "get", path: "/api/staff/v1/reports/payments/export.csv", roles: ADMIN_OR_MANAGER, body: "none", response: "csv" }),
  getStatutoryReport: operation({ method: "get", path: "/api/staff/v1/reports/statutory-discounts", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  exportStatutoryReport: operation({ method: "get", path: "/api/staff/v1/reports/statutory-discounts/export.csv", roles: ADMIN_OR_MANAGER, body: "none", response: "csv" }),
  listAuditEvents: operation({ method: "get", path: "/api/staff/v1/audit-events", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  // The privacy register and the notice. Every one of these is the administrator's: DSR_HANDLE and
  // PRIVACY_WRITE are ADMIN-only permissions, and the access pack is the one document in the product that
  // carries a decrypted name, so no wider role reaches any of it through this console.
  getPrivacyNotice: operation({ method: "get", path: "/api/staff/v1/privacy/notice", roles: ADMIN, body: "none", response: "json" }),
  publishPrivacyNotice: operation({ method: "post", path: "/api/staff/v1/privacy/notice/publish", roles: ADMIN, body: "none", response: "json" }),
  listDataSubjectRequests: operation({ method: "get", path: "/api/staff/v1/privacy/requests", roles: ADMIN, body: "none", response: "json" }),
  createDataSubjectRequest: operation({ method: "post", path: "/api/staff/v1/privacy/requests", roles: ADMIN, body: "json", response: "json" }),
  getDataSubjectRequest: operation({ method: "get", path: "/api/staff/v1/privacy/requests/{requestId}", roles: ADMIN, body: "none", response: "json" }),
  verifyRequesterIdentity: operation({ method: "post", path: "/api/staff/v1/privacy/requests/{requestId}/identity", roles: ADMIN, body: "json", response: "json" }),
  linkRequestClaims: operation({ method: "post", path: "/api/staff/v1/privacy/requests/{requestId}/claims", roles: ADMIN, body: "json", response: "json" }),
  fulfilDataSubjectRequest: operation({ method: "post", path: "/api/staff/v1/privacy/requests/{requestId}/fulfilment", roles: ADMIN, body: "json", response: "json" }),
  closeDataSubjectRequest: operation({ method: "post", path: "/api/staff/v1/privacy/requests/{requestId}/closure", roles: ADMIN, body: "json", response: "json" }),
  getSubjectAccessPack: operation({ method: "get", path: "/api/staff/v1/privacy/requests/{requestId}/access-pack", roles: ADMIN, body: "none", response: "json" }),
  searchClaimsForRequest: operation({ method: "get", path: "/api/staff/v1/privacy/claim-search", roles: ADMIN, body: "none", response: "json" }),
  requestManagerOverride: operation({ method: "post", path: "/api/staff/v1/overrides", roles: ANY_STAFF, body: "json", response: "json" }),
  getRestaurantSettings: operation({ method: "get", path: "/api/staff/v1/settings", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
  updateRestaurantSettings: operation({ method: "put", path: "/api/staff/v1/settings", roles: ADMIN, body: "json", response: "json" }),
  pauseOrdering: operation({ method: "post", path: "/api/staff/v1/settings/ordering/pause", roles: ADMIN_OR_MANAGER, body: "json", response: "json" }),
  resumeOrdering: operation({ method: "post", path: "/api/staff/v1/settings/ordering/resume", roles: ADMIN_OR_MANAGER, body: "none", response: "json" }),
} as const;

export type StaffOperation = keyof typeof STAFF_OPERATIONS;

const PROMOTION_OPERATIONS: ReadonlySet<StaffOperation> = new Set([
  "listPromotions",
  "createPromotion",
  "getPromotion",
  "updatePromotion",
  "publishPromotion",
  "pausePromotion",
  "resumePromotion",
  "archivePromotion",
  "getPromotionAnalytics",
]);

/**
 * Operations that check credentials carried in their own body. A `401` from one of these is the body's
 * credentials failing, not the signed-in member's session, so it is relayed as the refusal it is instead of
 * refreshing and then ending the session: a manager who mistypes their password must not sign the cashier out.
 */
const CREDENTIAL_CHECKING_OPERATIONS: ReadonlySet<StaffOperation> = new Set(["requestManagerOverride", "unlockTerminal"]);

export interface ProxyParams {
  /** Values for the `{placeholders}` of the operation's path. The generated client encodes them as single segments. */
  pathParams?: Record<string, string>;
}

const MAX_JSON_BYTES = 1024 * 1024;
/** Contract: one image of at most 5 MiB, plus multipart framing. */
const MAX_UPLOAD_BYTES = 6 * 1024 * 1024;
const REQUEST_TIMEOUT_MS = 30_000;
const ACCEPT: Record<OperationSpec["response"], string> = {
  json: "application/json, application/problem+json",
  binary: "image/svg+xml, image/png, image/jpeg, image/webp",
  stream: "text/event-stream",
  csv: "text/csv",
};
const RELAYED_CONTENT_TYPES = new Set(["application/json", "image/svg+xml", "image/png", "image/jpeg", "image/webp", "text/event-stream", "text/csv"]);
const PROBLEM_TYPE = /^urn:quickdish:problem:[a-z0-9-]{1,64}$/;
const MAX_TITLE_LENGTH = 200;
const CLIENT_ERROR_TITLE = "The request couldn't be completed.";

type Input = { kind: "ready"; body?: unknown; formData?: FormData } | { kind: "refused"; response: Response };

type Upstream =
  | { kind: "answered"; result: ApiRawResult }
  | { kind: "failed"; error: ApiHttpError }
  | { kind: "invalid-request" }
  | { kind: "unreachable" };

/** The generated client, typed loosely: the operation is chosen at runtime from the closed table above. */
interface DynamicClient {
  requestRaw(
    method: HttpMethod,
    path: string,
    options: {
      pathParams?: Record<string, string>;
      query?: Record<string, string | string[]>;
      body?: unknown;
      formData?: FormData;
      requestId: string;
      clientIp?: string;
      signal: AbortSignal;
      accept: string;
    },
  ): Promise<ApiRawResult>;
}

function noStoreFetch(input: Parameters<typeof fetch>[0], init?: Parameters<typeof fetch>[1]): Promise<Response> {
  return fetch(input, { ...init, cache: "no-store" });
}

function unauthorized(requestId: string): NextResponse {
  const response = problemResponse(401, "session-expired", "Your session has ended. Sign in again.", requestId);
  clearSessionCookies(response);
  return response;
}

function unavailable(requestId: string, status = 502): NextResponse {
  return problemResponse(status, "staff-unavailable", "The restaurant service is unavailable right now. Try again in a moment.", requestId);
}

async function readInput(request: Request, spec: OperationSpec, requestId: string): Promise<Input> {
  if (spec.body === "none") return { kind: "ready" };
  const maxBytes = spec.body === "multipart" ? MAX_UPLOAD_BYTES : MAX_JSON_BYTES;
  const body = await readBoundedBody(request, maxBytes);
  if (body.kind === "too-large") {
    const title = spec.body === "multipart" ? "That file is too large." : "That request is too large.";
    return { kind: "refused", response: problemResponse(413, "payload-too-large", title, requestId) };
  }
  if (body.kind === "invalid") return { kind: "refused", response: problemResponse(400, "invalid-request", CLIENT_ERROR_TITLE, requestId) };

  if (spec.body === "multipart") {
    try {
      const contentType = request.headers.get("content-type");
      if (contentType === null) throw new TypeError("Missing content type");
      const parsed = new Response(body.bytes, { headers: { "Content-Type": contentType } });
      return { kind: "ready", formData: await parsed.formData() };
    } catch {
      return { kind: "refused", response: problemResponse(400, "invalid-request", CLIENT_ERROR_TITLE, requestId) };
    }
  }

  let text: string;
  try {
    text = new TextDecoder("utf-8", { fatal: true }).decode(body.bytes);
  } catch {
    return { kind: "refused", response: problemResponse(400, "invalid-request", CLIENT_ERROR_TITLE, requestId) };
  }
  if (text.trim() === "") return { kind: "ready" };
  try {
    return { kind: "ready", body: JSON.parse(text) as unknown };
  } catch {
    return { kind: "refused", response: problemResponse(400, "invalid-request", CLIENT_ERROR_TITLE, requestId) };
  }
}

function readQuery(request: Request): Record<string, string | string[]> {
  const query: Record<string, string | string[]> = {};
  for (const [name, value] of new URL(request.url).searchParams) {
    const existing = query[name];
    if (existing === undefined) query[name] = value;
    else query[name] = Array.isArray(existing) ? [...existing, value] : [existing, value];
  }
  return query;
}

async function callUpstream(
  baseUrl: string,
  spec: OperationSpec,
  request: Request,
  params: ProxyParams,
  input: Extract<Input, { kind: "ready" }>,
  accessToken: string,
  requestId: string,
  clientIp: string | undefined,
): Promise<Upstream> {
  const client = createApiClient({ baseUrl, fetchImpl: noStoreFetch, getAccessToken: () => accessToken }) as unknown as DynamicClient;
  const signal = spec.response === "stream" ? request.signal : AbortSignal.any([request.signal, AbortSignal.timeout(REQUEST_TIMEOUT_MS)]);
  try {
    const result = await client.requestRaw(spec.method, spec.path, {
      pathParams: params.pathParams,
      query: readQuery(request),
      body: input.body,
      formData: input.formData,
      requestId,
      clientIp,
      signal,
      accept: ACCEPT[spec.response],
    });
    return { kind: "answered", result };
  } catch (error) {
    if (error instanceof ApiHttpError) return { kind: "failed", error };
    if (error instanceof ApiClientError && (error.code === "invalid_path_param" || error.code === "invalid_query")) return { kind: "invalid-request" };
    return { kind: "unreachable" };
  }
}

function relay(upstream: Extract<Upstream, { kind: "answered" }>, spec: OperationSpec): NextResponse {
  const { result } = upstream;
  const contentType = result.headers.get("content-type")?.split(";")[0]?.trim().toLowerCase() ?? "";
  const hasBody = result.response.body !== null && result.status !== 204;
  if (hasBody && !RELAYED_CONTENT_TYPES.has(contentType)) {
    void result.response.body?.cancel();
    return unavailable(result.requestId);
  }
  const headers = new Headers({ "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff", "X-Request-ID": result.requestId });
  if (hasBody) headers.set("Content-Type", contentType);
  if (spec.response !== "json") headers.set("Content-Security-Policy", "default-src 'none'; sandbox");
  if (spec.response === "stream") headers.set("X-Accel-Buffering", "no");
  // A download needs its filename, which the API builds from the report and its date range and never from request
  // text. Only this operation kind forwards the header, and only a value that matches the shape the API sends.
  if (spec.response === "csv") {
    const disposition = result.headers.get("content-disposition");
    if (disposition && /^attachment; filename="[A-Za-z0-9_.-]{1,120}"$/.test(disposition)) {
      headers.set("Content-Disposition", disposition);
    }
  }
  return new NextResponse(hasBody ? result.response.body : null, { status: result.status, headers });
}

const PROMOTION_SAFE_DETAILS = new Set([
  "page must be 0 or more and size between 1 and 100.",
  "Archived promotions cannot be edited.",
  "Archived promotions cannot be published.",
  "The promotion has no draft changes to publish.",
  "Only a published promotion can be paused.",
  "Only a paused promotion can be resumed.",
  "The promotion is already archived.",
  "name must be 1-120 characters without control characters.",
  "endsAt must be after startsAt.",
  "A percentage promotion requires percentageBasisPoints from 1 to 10000 only.",
  "A fixed promotion requires fixedDiscountCentavos only.",
  "Only percentage and fixed amount promotions can be published.",
  "Promo-code activation requires one code; automatic promotions cannot have a code.",
  "Recurring schedules must start before they end on the same day.",
  "maximumRedemptions must be positive.",
  "minimumSpendCentavos must be between 0 and 100000000 centavos.",
  "fixedDiscountCentavos must be between 0 and 100000000 centavos.",
  "maximumDiscountCentavos must be between 0 and 100000000 centavos.",
  "Compliance validUntil must not precede validFrom.",
  "Promotion targets must not contain duplicates.",
  "Promotion schedules must not contain duplicates.",
  "code must be 1-64 characters without control characters.",
  "The promotion changed. Refresh and try again.",
  "Another active promotion already uses this code.",
  "from must not be after to.",
]);

function promotionFailure(error: ApiHttpError, operation: StaffOperation): NextResponse | undefined {
  if (!PROMOTION_OPERATIONS.has(operation) || (error.status !== 400 && error.status !== 409)) return undefined;
  const detail = error.problem?.detail;
  if (!detail || !PROMOTION_SAFE_DETAILS.has(detail)) return undefined;
  const stale = detail === "The promotion changed. Refresh and try again.";
  const codeConflict = detail === "Another active promotion already uses this code.";
  const code = stale ? "promotion-stale" : codeConflict ? "promotion-code-conflict" : error.status === 400 ? "promotion-invalid" : "promotion-conflict";
  const title = stale ? "Promotion changed." : codeConflict ? "Promotion code unavailable." : error.status === 400 ? "Promotion details are invalid." : "Promotion action unavailable.";
  return problemResponse(error.status, code, title, error.requestId, {
    errors: [{ field: codeConflict ? "code" : "promotion", message: detail }],
  });
}

function failure(error: ApiHttpError, operation: StaffOperation): NextResponse {
  const promotionResponse = promotionFailure(error, operation);
  if (promotionResponse) return promotionResponse;
  const { status, requestId, problem } = error;
  if (status < 400 || status >= 500) return unavailable(requestId);
  const code = problem && PROBLEM_TYPE.test(problem.type) ? problem.type.slice("urn:quickdish:problem:".length) : "request-refused";
  const title = problem ? problem.title.slice(0, MAX_TITLE_LENGTH) : CLIENT_ERROR_TITLE;
  const errors = (status === 400 || status === 422) && problem?.errors ? problem.errors : undefined;
  return problemResponse(status, code, title, requestId, { errors, retryAfterSeconds: status === 429 ? parseRetryAfter(error.headers.get("Retry-After")) : undefined });
}

async function refreshOrStop(
  restaurantSlug: string,
  refreshToken: string,
  requestId: string,
  clientIp: string | undefined,
): Promise<{ credentials: StaffCredentials; lease: SessionRefreshLease } | { stop: NextResponse }> {
  const outcome = await refreshSession(restaurantSlug, refreshToken, requestId, clientIp);
  if (outcome.kind === "rejected" || outcome.kind === "logged-out") return { stop: unauthorized(requestId) };
  if (outcome.kind === "unavailable") return { stop: unavailable(requestId) };
  return { credentials: outcome.credentials, lease: outcome.lease };
}

/**
 * Forwards one console request to the QuickDish API on behalf of the signed-in staff member.
 *
 * The caller names an operation from `STAFF_OPERATIONS`; the path, method and host come from that table and
 * server configuration, never from the request. A mutation must come from this origin. The staff member must
 * hold a role the operation allows. The access token comes from the HttpOnly cookie and is sent as the only
 * credential; no browser header, cookie or CORS header is forwarded in either direction. When the backend
 * answers 401 (or the access cookie has expired) the session is refreshed once, the cookies are replaced
 * and the request is retried once. A second 401 ends the session.
 */
export async function backendProxy(request: Request, allowedOperation: StaffOperation, params: ProxyParams = {}): Promise<Response> {
  const spec: OperationSpec | undefined = Object.hasOwn(STAFF_OPERATIONS, allowedOperation) ? STAFF_OPERATIONS[allowedOperation] : undefined;
  if (!spec) throw new Error(`"${String(allowedOperation)}" is not an allowed staff operation.`);

  const requestId = safeRequestId(request);
  if (!isSameOriginMutation(request)) return problemResponse(403, "origin-not-allowed", "This request didn't come from the QuickDish console.", requestId);
  // Read once and forward on every hop, so the API's limits count this staff member and not this container.
  const clientIp = clientAddress(request);

  let session: ReturnType<typeof readRequestSession>;
  let baseUrl: string;
  try {
    session = readRequestSession(request);
    baseUrl = staffApiBaseUrl();
  } catch (error) {
    if (error instanceof StaffConfigError) return unavailable(requestId, 503);
    throw error;
  }
  const refreshToken = readCookie(request, REFRESH_COOKIE);
  if (!session || !refreshToken) return unauthorized(requestId);
  // The public demo session reads every area and writes nothing. Deciding that by method, here, rather than by
  // adding "DEMO" to the sixty-odd `roles` lists below, is what keeps an operation added next month covered:
  // a new write is refused the day it is written, and a new read needs no edit. The API enforces the same rule
  // independently in `DemoReadOnlyFilter`, and its permission matrix still decides what may actually be read.
  if (isDemoRole(session.profile.roles)) {
    if (spec.method !== "get") {
      return problemResponse(403, DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE, requestId);
    }
  } else if (!spec.roles.some((role) => session.profile.roles.includes(role))) {
    return problemResponse(403, "forbidden", "Your account can't do this.", requestId);
  }

  const input = await readInput(request, spec, requestId);
  if (input.kind === "refused") return input.response;

  let refreshed: { credentials: StaffCredentials; lease: SessionRefreshLease } | undefined;
  let accessToken = readCookie(request, ACCESS_COOKIE);
  if (!accessToken) {
    const outcome = await refreshOrStop(session.restaurantSlug, refreshToken, requestId, clientIp);
    if ("stop" in outcome) return outcome.stop;
    refreshed = outcome;
    accessToken = refreshed.credentials.accessToken;
  }

  let upstream = await callUpstream(baseUrl, spec, request, params, input, accessToken, requestId, clientIp);
  if (upstream.kind === "failed" && upstream.error.status === 401 && !CREDENTIAL_CHECKING_OPERATIONS.has(allowedOperation)) {
    if (refreshed) {
      withValidSessionRefreshLease(refreshed.lease, () => undefined);
      return unauthorized(requestId);
    }
    const outcome = await refreshOrStop(session.restaurantSlug, refreshToken, requestId, clientIp);
    if ("stop" in outcome) return outcome.stop;
    refreshed = outcome;
    upstream = await callUpstream(baseUrl, spec, request, params, input, refreshed.credentials.accessToken, requestId, clientIp);
    if (upstream.kind === "failed" && upstream.error.status === 401) {
      withValidSessionRefreshLease(refreshed.lease, () => undefined);
      return unauthorized(requestId);
    }
  }

  let response: NextResponse;
  switch (upstream.kind) {
    case "answered":
      response = relay(upstream, spec);
      break;
    case "failed":
      response = failure(upstream.error, allowedOperation);
      break;
    case "invalid-request":
      response = problemResponse(400, "invalid-request", CLIENT_ERROR_TITLE, requestId);
      break;
    case "unreachable":
      response = unavailable(requestId);
      break;
  }
  if (refreshed) {
    const committed = withValidSessionRefreshLease(refreshed.lease, () => setSessionCookies(response, refreshed.credentials, session.restaurantSlug));
    if (!committed) clearSessionCookies(response);
  }
  return response;
}