import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ADMIN_PROFILE, KITCHEN_PROFILE } from "../test/session-fixtures";
import { navigation } from "../test/next-mocks";
import { AppShell } from "./AppShell";

vi.mock("next/navigation", async () => (await import("../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();

beforeEach(() => {
  navigation.pathname = "/orders";
  navigation.replace.mockReset();
  navigation.refresh.mockReset();
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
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
  it("offers an administrator the six areas in order and marks the current one", () => {
    renderShell();
    const links = within(screen.getByRole("navigation", { name: "Primary" })).getAllByRole("link");
    expect(links.map((link) => link.textContent)).toEqual(["Menu", "Categories", "Tables & QR", "Orders", "Payments", "Kitchen"]);
    expect(links.map((link) => link.getAttribute("href"))).toEqual(["/menu", "/categories", "/tables", "/orders", "/payments", "/kitchen"]);
    expect(screen.getByRole("link", { name: "Orders" })).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("link", { name: "Menu" })).not.toHaveAttribute("aria-current");
  });

  it("offers kitchen staff the Kitchen only", () => {
    navigation.pathname = "/kitchen";
    renderShell(KITCHEN_PROFILE);
    const links = within(screen.getByRole("navigation", { name: "Primary" })).getAllByRole("link");
    expect(links.map((link) => link.textContent)).toEqual(["Kitchen"]);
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
      "Orders",
      "Payments",
      "Kitchen",
    ]);
    expect(container.querySelectorAll(".qs-nav__icon svg[aria-hidden='true']")).toHaveLength(6);
    expect(within(navigationLandmark).queryAllByRole("img")).toHaveLength(0);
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
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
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
    fetchMock.mockRejectedValueOnce(new TypeError("offline"));
    renderShell();
    fireEvent.click(trigger());
    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't sign out. Check your connection and try again.");
    expect(navigation.replace).not.toHaveBeenCalled();
    expect(screen.getByRole("button", { name: "Sign out" })).not.toHaveAttribute("aria-busy", "true");
  });
});
