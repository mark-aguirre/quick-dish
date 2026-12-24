import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ACCESS_TOKEN, ADMIN_PROFILE, KITCHEN_PROFILE, REFRESH_TOKEN, sessionCookies, useStaffEnvironment } from "../../test/session-fixtures";
import { ForbiddenSignal, RedirectSignal, navigation, setRequestCookies } from "../../test/next-mocks";
import { sealStaffSession } from "../../lib/staff-session";
import ProtectedLayout from "./layout";
import HomePage from "./page";
import CategoriesPage from "./categories/page";
import DiscountsPage from "./discounts/page";
import KitchenPage from "./kitchen/page";
import MenuPage from "./menu/page";
import OrderEntryPage from "./order-entry/page";
import OrdersPage from "./orders/page";
import PaymentsPage from "./payments/page";
import PromotionsPage from "./promotions/page";
import ReportsPage from "./reports/page";
import TablesPage from "./tables/page";

vi.mock("next/navigation", async () => (await import("../../test/next-mocks")).navigationModule());
vi.mock("next/headers", async () => (await import("../../test/next-mocks")).headersModule());

const pages = [
  ["menu", MenuPage, "Your menu"],
  ["categories", CategoriesPage, "Your categories"],
  ["tables", TablesPage, "Your tables & QR"],
  ["order-entry", OrderEntryPage, "New order"],
  ["orders", OrdersPage, "Your orders"],
  ["discounts", DiscountsPage, "Discount claims"],
  ["promotions", PromotionsPage, "Promotions"],
  ["payments", PaymentsPage, "Your payments"],
  ["reports", ReportsPage, "Your reports"],
  ["kitchen", KitchenPage, "Your kitchen"],
] as const;

beforeEach(() => {
  useStaffEnvironment();
  navigation.pathname = "/menu";
});
afterEach(() => {
  cleanup();
  vi.unstubAllEnvs();
});

describe("protected layout", () => {
  it("renders the shell with the verified profile and the routes of its role", async () => {
    setRequestCookies(sessionCookies(ADMIN_PROFILE));
    render(await ProtectedLayout({ children: <p>Page body</p> }));
    expect(screen.getByRole("banner")).toHaveTextContent("QuickDish");
    // The console areas an administrator gets, which `AppShell.test.tsx` names one by one. The Operations band
    // belongs to the two roles that work a terminal and is not in this sidebar.
    expect(within(screen.getByRole("navigation", { name: "Primary" })).getAllByRole("link")).toHaveLength(14);
    expect(screen.getByRole("main")).toHaveTextContent("Page body");
  });

  it("never renders a token or the sealed session into the page", async () => {
    const cookies = sessionCookies(ADMIN_PROFILE);
    setRequestCookies(cookies);
    const { container } = render(await ProtectedLayout({ children: <p>Page body</p> }));
    const sealed = /qd_staff_session=([^;]+)/.exec(cookies)?.[1] ?? "";
    expect(sealed).not.toBe("");
    for (const secret of [ACCESS_TOKEN, REFRESH_TOKEN, sealed]) expect(container.innerHTML).not.toContain(secret);
    expect(document.documentElement.innerHTML).not.toContain("qd_staff");
  });

  it.each([
    ["has no cookies", () => ""],
    ["has a tampered profile cookie", () => sessionCookies(ADMIN_PROFILE, { session: "v1.AAAA.BBBB.CCCC" })],
    ["lost its refresh cookie", () => sessionCookies(ADMIN_PROFILE, { refresh: null })],
    [
      "has an expired profile cookie",
      () => sessionCookies(ADMIN_PROFILE, { session: sealStaffSession({ profile: ADMIN_PROFILE, restaurantSlug: "casa-verde", expiresAt: Math.floor(Date.now() / 1000) - 1 }) }),
    ],
  ])("sends a visitor whose session %s to the sign-in page", async (_name, cookies) => {
    setRequestCookies(cookies());
    await expect(ProtectedLayout({ children: null })).rejects.toEqual(expect.objectContaining({ location: "/login?session=ended" }));
    await expect(ProtectedLayout({ children: null })).rejects.toBeInstanceOf(RedirectSignal);
  });

  it("keeps working when the access cookie has expired, because the BFF refreshes it", async () => {
    setRequestCookies(sessionCookies(ADMIN_PROFILE, { access: null }));
    render(await ProtectedLayout({ children: <p>Page body</p> }));
    expect(screen.getByRole("main")).toBeInTheDocument();
  });
});

describe("home route", () => {
  it.each([
    ["ADMIN", ADMIN_PROFILE, "/order-entry"],
    ["KITCHEN", KITCHEN_PROFILE, "/home"],
  ])("starts %s on its first route", async (_role, profile, location) => {
    setRequestCookies(sessionCookies(profile));
    await expect(HomePage()).rejects.toEqual(expect.objectContaining({ location }));
  });

  it("answers 403 to a profile without a staff role", async () => {
    setRequestCookies(sessionCookies({ ...ADMIN_PROFILE, roles: [] }));
    await expect(HomePage()).rejects.toBeInstanceOf(ForbiddenSignal);
  });
});

describe("direct route access", () => {
  it.each(pages)("lets an administrator open %s", async (_id, Page, heading) => {
    setRequestCookies(sessionCookies(ADMIN_PROFILE));
    render(await Page());
    expect(screen.getByRole("heading", { level: 1, name: heading })).toBeInTheDocument();
  });

  it("uses one page introduction on the tables route", async () => {
    setRequestCookies(sessionCookies(ADMIN_PROFILE));
    render(await TablesPage());

    expect(screen.getAllByRole("heading")).toEqual([
      screen.getByRole("heading", { level: 1, name: "Your tables & QR" }),
    ]);
    expect(screen.getByText("A seat for every guest. A scan to get started.")).toBeInTheDocument();
  });

  it.each(pages.filter(([id]) => id !== "kitchen"))("answers 403 to kitchen staff opening %s directly", async (_id, Page) => {
    setRequestCookies(sessionCookies(KITCHEN_PROFILE));
    await expect(Page()).rejects.toBeInstanceOf(ForbiddenSignal);
  });

  it("lets kitchen staff open the kitchen", async () => {
    setRequestCookies(sessionCookies(KITCHEN_PROFILE));
    render(await KitchenPage());
    expect(screen.getByRole("heading", { level: 1, name: "Your kitchen" })).toBeInTheDocument();
  });

  it.each(pages)("sends a visitor without a session away from %s", async (_id, Page) => {
    setRequestCookies("");
    await expect(Page()).rejects.toBeInstanceOf(RedirectSignal);
  });
});
