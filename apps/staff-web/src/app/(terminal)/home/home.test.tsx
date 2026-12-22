import { cleanup, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { homePathFor, roleHomeFor } from "../../../lib/staff-access";
import { ADMIN_PROFILE, CASHIER_PROFILE, KITCHEN_PROFILE, MANAGER_PROFILE, sessionCookies, useStaffEnvironment } from "../../../test/session-fixtures";
import { ForbiddenSignal, navigation, setRequestCookies } from "../../../test/next-mocks";
import RoleHomePage from "./page";

vi.mock("next/navigation", async () => (await import("../../../test/next-mocks")).navigationModule());
vi.mock("next/headers", async () => (await import("../../../test/next-mocks")).headersModule());

const fetchMock = vi.fn<typeof fetch>();

/** No drawer is open: `GET /shifts/current` answers 204, which the pill reads as a closed shift. */
const noOpenShift = () => Promise.resolve(new Response(null, { status: 204 }));

beforeEach(() => {
  useStaffEnvironment();
  navigation.pathname = "/home";
  navigation.replace.mockReset();
  navigation.refresh.mockReset();
  fetchMock.mockReset();
  fetchMock.mockImplementation(() => noOpenShift());
  vi.stubGlobal("fetch", fetchMock);
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

function tiles() {
  return within(screen.getByRole("list")).getAllByRole("link");
}

describe("role home routing", () => {
  it("starts the counter and the kitchen on their launcher and leaves the other roles alone", () => {
    expect(homePathFor(["CASHIER"])).toBe("/home");
    expect(homePathFor(["KITCHEN"])).toBe("/home");
    expect(homePathFor(["ADMIN"])).toBe("/order-entry");
    expect(homePathFor(["MANAGER"])).toBe("/order-entry");
  });

  it("picks the launcher each role gets", () => {
    expect(roleHomeFor(["CASHIER"])).toBe("cashier");
    expect(roleHomeFor(["KITCHEN"])).toBe("kitchen");
    expect(roleHomeFor(["CASHIER", "KITCHEN"])).toBe("cashier");
    expect(roleHomeFor(["ADMIN"])).toBeNull();
    expect(roleHomeFor(["MANAGER"])).toBeNull();
    expect(roleHomeFor([])).toBeNull();
  });

  it.each([
    ["an administrator", ADMIN_PROFILE],
    ["a manager", MANAGER_PROFILE],
  ])("answers 403 to %s opening the launcher directly", async (_who, profile) => {
    setRequestCookies(sessionCookies(profile));
    await expect(RoleHomePage()).rejects.toBeInstanceOf(ForbiddenSignal);
  });
});

describe("cashier home", () => {
  it("offers the six counter jobs as tiles over the pages that do them", async () => {
    setRequestCookies(sessionCookies(CASHIER_PROFILE));
    render(await RoleHomePage());

    expect(screen.getByText("Point of sale")).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 1, name: "Cashier home" })).toBeInTheDocument();
    expect(screen.getByText("What would you like to do?")).toBeInTheDocument();
    expect(tiles().map((tile) => tile.textContent)).toEqual([
      "New orderStart an order",
      "Open tabsResume a table order",
      "OrdersView order status",
      "PaymentsView transactions",
      "Discount claimsReview SC / PWD claims",
      "My shiftManage your shift",
    ]);
    expect(tiles().map((tile) => tile.getAttribute("href"))).toEqual(["/order-entry", "/tabs", "/orders", "/payments", "/discounts", "/shift"]);
    expect(tiles()[0]).toHaveClass("qh-tile--primary");
    expect(screen.getByRole("button", { name: "Lock screen" })).toBeInTheDocument();
  });

  it("reports the drawer the shift screen reports", async () => {
    setRequestCookies(sessionCookies(CASHIER_PROFILE));
    render(await RoleHomePage());

    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("No shift open"));
    expect(fetchMock.mock.calls[0][0]).toBe("/api/shifts/current");
  });
});

describe("kitchen home", () => {
  it("offers the board the kitchen role may open, and no counter tile", async () => {
    setRequestCookies(sessionCookies(KITCHEN_PROFILE));
    render(await RoleHomePage());

    expect(screen.getByRole("heading", { level: 1, name: "Kitchen home" })).toBeInTheDocument();
    expect(tiles().map((tile) => tile.textContent)).toEqual([
      "Kitchen boardSee every active order",
      "New ordersOpen the board on what just arrived",
      "PreparingOpen the board on what is cooking",
    ]);
    expect(tiles().map((tile) => tile.getAttribute("href"))).toEqual(["/kitchen", "/kitchen#column-new", "/kitchen#column-preparing"]);
    expect(tiles()[0]).toHaveClass("qh-tile--primary");
  });

  it("leaves out the shift pill, because the kitchen has no drawer", async () => {
    setRequestCookies(sessionCookies(KITCHEN_PROFILE));
    render(await RoleHomePage());

    expect(screen.queryByRole("status")).not.toBeInTheDocument();
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
