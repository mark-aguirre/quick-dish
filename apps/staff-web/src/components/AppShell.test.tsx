import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ADMIN_PROFILE, DEMO_PROFILE, KITCHEN_PROFILE, MANAGER_PROFILE } from "../test/session-fixtures";
import { navigation } from "../test/next-mocks";
import { AppShell } from "./AppShell";

vi.mock("next/navigation", async () => (await import("../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();

class Events {
  static instance: Events;
  listeners = new Map<string, (event: MessageEvent) => void>();
  onerror: (() => void) | null = null;

  constructor(public url: string) { Events.instance = this; }
  addEventListener(type: string, listener: EventListener) { this.listeners.set(type, listener as (event: MessageEvent) => void); }
  close() {}
  emit(type: string, data = "{}") { this.listeners.get(type)?.(new MessageEvent(type, { data })); }
}

const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), {
  status,
  headers: { "content-type": "application/json" },
}));

function kitchenOrders(count: number) {
  return Array.from({ length: count }, (_, index) => ({
    id: `00000000-0000-4000-8000-${String(index + 1).padStart(12, "0")}`,
    orderNumber: `ORDER-${index + 1}`,
    tableNumber: `Table ${index + 1}`,
    chairNumber: `Chair ${index + 1}`,
    status: "NEW",
    version: 1,
    totalCentavos: 10000,
    currency: "PHP",
    releasedAt: "2026-11-27T01:00:00Z",
    statusChangedAt: "2026-11-27T01:00:00Z",
    items: [],
  }));
}

function navigationFetch(input: RequestInfo | URL, init?: RequestInit, counts = { orders: 0, kitchen: 0, discounts: 0 }) {
  const url = String(input);
  if (url.startsWith("/api/orders/list")) {
    return json({ items: [], page: 0, size: 1, totalElements: counts.orders, totalPages: counts.orders ? 1 : 0 });
  }
  if (url.startsWith("/api/discount-claims/list")) {
    return json({ items: [], page: 0, size: 1, totalElements: counts.discounts, totalPages: counts.discounts ? 1 : 0 });
  }
  if (url === "/api/kitchen/orders") return json({ orders: kitchenOrders(counts.kitchen), truncated: false });
  if (url === "/api/auth/logout" && init?.method === "POST") return Promise.resolve(new Response(null, { status: 204 }));
  return json({}, 404);
}

beforeEach(() => {
  navigation.pathname = "/orders";
  navigation.replace.mockReset();
  navigation.refresh.mockReset();
  fetchMock.mockReset();
  fetchMock.mockImplementation((input, init) => navigationFetch(input, init));
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("EventSource", Events);
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function renderShell(profile = ADMIN_PROFILE) {
  return render(
    <AppShell profile={profile} restaurantSlug="casa-verde">
      <h1>Orders</h1>
    </AppShell>,
  );
}

describe("AppShell", () => {
  it("offers an administrator the console areas in order and marks the current one", () => {
    renderShell();
    const links = within(screen.getByRole("navigation", { name: "Primary" })).getAllByRole("link");
    expect(links.map((link) => link.textContent)).toEqual(["Menu", "Categories", "Tables & QR", "Discount claims", "Promotions", "Payments", "Reports", "Audit log", "Privacy", "Staff", "Settings", "Registers", "Printers", "Offline queue"]);
    expect(links.map((link) => link.getAttribute("href"))).toEqual(["/menu", "/categories", "/tables", "/discounts", "/promotions", "/payments", "/reports", "/audit", "/privacy", "/staff", "/settings", "/registers", "/printers", "/offline"]);
    expect(screen.queryByRole("link", { name: "Orders" })).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Menu" })).not.toHaveAttribute("aria-current");
  });

  it("applies the administrator sidebar rule to demo Admin", () => {
    renderShell(DEMO_PROFILE);
    const primaryNavigation = within(screen.getByRole("navigation", { name: "Primary" }));

    expect(primaryNavigation.queryByText("Operations")).not.toBeInTheDocument();
    for (const label of ["New order", "Shift", "Orders", "Tabs", "Kitchen"]) {
      expect(primaryNavigation.queryByRole("link", { name: label })).not.toBeInTheDocument();
    }
  });

  it("bands the areas under their group headings", () => {
    renderShell();
    const lists = within(screen.getByRole("navigation", { name: "Primary" })).getAllByRole("list");
    expect(lists.map((list) => list.getAttribute("aria-label") ?? list.getAttribute("aria-labelledby"))).toEqual([
      "qs-nav-group-setup",
      "qs-nav-group-sales",
      "qs-nav-group-administration",
    ]);
    // Administration carries the drawers, the printers and the offline queue alongside the four it always had.
    expect(lists.map((list) => within(list).getAllByRole("link").length)).toEqual([3, 4, 7]);
    for (const heading of ["Setup", "Sales", "Administration"]) {
      expect(screen.getByText(heading)).toBeInTheDocument();
    }
  });

  it("gives kitchen staff only the band that carries their area", () => {
    navigation.pathname = "/kitchen";
    renderShell(KITCHEN_PROFILE);
    const lists = within(screen.getByRole("navigation", { name: "Primary" })).getAllByRole("list");
    expect(lists).toHaveLength(1);
    expect(screen.getByText("Operations")).toBeInTheDocument();
    expect(screen.queryByText("Setup")).not.toBeInTheDocument();
  });

  it("offers kitchen staff their launcher and the Kitchen only", () => {
    navigation.pathname = "/kitchen";
    renderShell(KITCHEN_PROFILE);
    const links = within(screen.getByRole("navigation", { name: "Primary" })).getAllByRole("link");
    expect(links.map((link) => link.textContent)).toEqual(["Home", "Kitchen"]);
    expect(links.map((link) => link.getAttribute("href"))).toEqual(["/home", "/kitchen"]);
  });

  it("keeps a nested route's parent marked as current", () => {
    navigation.pathname = "/tables/7a1d";
    renderShell();
    expect(screen.getByRole("link", { name: "Tables & QR" })).toHaveAttribute("aria-current", "page");
  });

  it("puts a skip link first and the page inside one main landmark", () => {
    renderShell();
    const skip = screen.getByRole("link", { name: "Skip to content" });
    expect(skip).toHaveAttribute("href", "#main");
    expect(document.body.querySelector("a, button")).toBe(skip);
    expect(screen.getByRole("main")).toHaveAttribute("id", "main");
    expect(within(screen.getByRole("main")).getByRole("heading", { name: "Orders" })).toBeInTheDocument();
  });

  it("identifies the product and the signed-in person", () => {
    renderShell();
    const banner = within(screen.getByRole("banner"));
    expect(banner.getByText("QuickDish")).toBeInTheDocument();
    expect(banner.getByText("Staff console")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Ana Reyes/ })).toBeInTheDocument();
  });

  it("keeps route marks decorative without changing navigation names", () => {
    const { container } = renderShell();
    const navigationLandmark = screen.getByRole("navigation", { name: "Primary" });
    expect(within(navigationLandmark).getAllByRole("link").map((link) => link.textContent)).toEqual([
      "Menu",
      "Categories",
      "Tables & QR",
      "Discount claims",
      "Promotions",
      "Payments",
      "Reports",
      "Audit log",
      "Privacy",
      "Staff",
      "Settings",
      "Registers",
      "Printers",
      "Offline queue",
    ]);
    expect(container.querySelectorAll(".qs-nav__icon svg[aria-hidden='true']")).toHaveLength(14);
    expect(within(navigationLandmark).queryAllByRole("img")).toHaveLength(0);
  });
  it("shows actionable navigation counts and refreshes them from live events", async () => {
    let counts = { orders: 6, kitchen: 3, discounts: 5 };
    fetchMock.mockImplementation((input, init) => navigationFetch(input, init, counts));

    renderShell(MANAGER_PROFILE);

    expect(await screen.findByLabelText("6 new orders")).toHaveTextContent("6");
    expect(screen.getByLabelText("3 kitchen orders")).toHaveTextContent("3");
    expect(screen.getByLabelText("5 pending discount claims")).toHaveTextContent("5");

    counts = { orders: 4, kitchen: 2, discounts: 1 };
    act(() => Events.instance.emit("snapshot-required"));

    expect(await screen.findByLabelText("4 new orders")).toHaveTextContent("4");
    expect(screen.getByLabelText("2 kitchen orders")).toHaveTextContent("2");
    expect(screen.getByLabelText("1 pending discount claim")).toHaveTextContent("1");
  });

  it("hides zero counters and caps large discount counts", async () => {
    fetchMock.mockImplementation((input, init) => navigationFetch(input, init, { orders: 0, kitchen: 0, discounts: 120 }));
    renderShell(MANAGER_PROFILE);
    expect(await screen.findByLabelText("120 pending discount claims")).toHaveTextContent("99+");
    expect(screen.queryByLabelText("0 new orders")).toBeNull();
    expect(screen.queryByLabelText("0 kitchen orders")).toBeNull();
  });
});

describe("UserMenu", () => {
  const trigger = () => screen.getByRole("button", { name: /Ana Reyes/ });

  it("is closed by default and discloses the profile on demand", () => {
    renderShell();
    expect(trigger()).toHaveAttribute("aria-expanded", "false");
    expect(screen.queryByText("owner@casa-verde.test")).not.toBeInTheDocument();
    fireEvent.click(trigger());
    expect(trigger()).toHaveAttribute("aria-expanded", "true");
    const panel = screen.getByRole("group", { name: "Account" });
    expect(within(panel).getByText("owner@casa-verde.test")).toBeInTheDocument();
    expect(within(panel).getByText("Administrator")).toBeInTheDocument();
    expect(within(panel).getByText("casa-verde")).toBeInTheDocument();
    expect(within(panel).getByRole("button", { name: "Sign out" })).toBeInTheDocument();
  });

  it("names the kitchen role for kitchen staff", () => {
    renderShell(KITCHEN_PROFILE);
    fireEvent.click(screen.getByRole("button", { name: /Ben Cruz/ }));
    expect(screen.getByText("Kitchen staff")).toBeInTheDocument();
  });

  it("closes on Escape and returns focus to the trigger", () => {
    renderShell();
    fireEvent.click(trigger());
    screen.getByRole("button", { name: "Sign out" }).focus();
    fireEvent.keyDown(screen.getByRole("group", { name: "Account" }), { key: "Escape" });
    expect(trigger()).toHaveAttribute("aria-expanded", "false");
    expect(trigger()).toHaveFocus();
  });

  it("closes when focus leaves it", () => {
    renderShell();
    fireEvent.click(trigger());
    fireEvent.blur(screen.getByRole("button", { name: "Sign out" }), { relatedTarget: screen.getByRole("main") });
    expect(trigger()).toHaveAttribute("aria-expanded", "false");
  });

  it("signs out through the same-origin BFF and returns to the sign-in page", async () => {
    renderShell();
    fireEvent.click(trigger());
    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));
    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/login"));
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe("/api/auth/logout");
    expect(init).toMatchObject({ method: "POST", credentials: "same-origin" });
    expect(navigation.refresh).toHaveBeenCalled();
  });

  it("stays put and says so when the sign-out request fails", async () => {
    fetchMock.mockImplementation((input, init) => String(input) === "/api/auth/logout"
      ? Promise.reject(new TypeError("offline"))
      : navigationFetch(input, init));
    renderShell();
    fireEvent.click(trigger());
    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't sign out. Check your connection and try again.");
    expect(navigation.replace).not.toHaveBeenCalled();
    expect(screen.getByRole("button", { name: "Sign out" })).not.toHaveAttribute("aria-busy", "true");
  });
});
