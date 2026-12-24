import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CASHIER_PROFILE, KITCHEN_PROFILE } from "../../test/session-fixtures";
import { navigation } from "../../test/next-mocks";
import { LockScreenButton } from "./LockScreenButton";
import { RoleHome } from "./RoleHome";
import { RoleMenu } from "./RoleMenu";
import { roleHomeScreen } from "./home-tiles";

vi.mock("next/navigation", async () => (await import("../../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();

beforeEach(() => {
  navigation.replace.mockReset();
  navigation.refresh.mockReset();
  fetchMock.mockReset();
  fetchMock.mockImplementation(() => Promise.resolve(new Response(null, { status: 204 })));
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const logoutCalls = () => fetchMock.mock.calls.filter(([url]) => url === "/api/auth/logout");

describe("RoleMenu", () => {
  const menu = () => <RoleMenu role="CASHIER" displayName="Casey Cashier" email="casey@example.com" restaurantSlug="demo-diner" />;

  it("shows the account details only once opened", async () => {
    render(menu());
    const trigger = screen.getByRole("button", { name: "Cashier menu for Casey Cashier" });
    expect(trigger).toHaveAttribute("aria-expanded", "false");
    expect(screen.queryByText("casey@example.com")).not.toBeInTheDocument();
    fireEvent.click(trigger);
    expect(trigger).toHaveAttribute("aria-expanded", "true");
    expect(screen.getByText("casey@example.com")).toBeInTheDocument();
    expect(screen.getByText("demo-diner")).toBeInTheDocument();
  });

  it("closes on Escape and returns focus to the trigger", async () => {
    render(menu());
    const trigger = screen.getByRole("button", { name: /menu for/ });
    fireEvent.click(trigger);
    fireEvent.keyDown(screen.getByRole("group", { name: "Account" }), { key: "Escape" });
    expect(screen.queryByRole("group", { name: "Account" })).not.toBeInTheDocument();
    expect(trigger).toHaveFocus();
  });

  it("closes on a pointer press outside", async () => {
    render(menu());
    fireEvent.click(screen.getByRole("button", { name: /menu for/ }));
    fireEvent.pointerDown(document.body);
    expect(screen.queryByRole("group", { name: "Account" })).not.toBeInTheDocument();
  });

  it("signs out and returns to the login page", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(new Response(null, { status: 204 })));
    render(menu());
    fireEvent.click(screen.getByRole("button", { name: /menu for/ }));
    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));
    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/login"));
    expect(logoutCalls()).toHaveLength(1);
    expect(fetchMock).toHaveBeenCalledWith("/api/auth/logout", { method: "POST", credentials: "same-origin" });
    expect(navigation.refresh).toHaveBeenCalled();
  });

  it("says so and stays on the page when sign-out fails", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(new Response(null, { status: 500 })));
    render(menu());
    fireEvent.click(screen.getByRole("button", { name: /menu for/ }));
    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't sign out");
    expect(navigation.replace).not.toHaveBeenCalled();
    expect(screen.getByRole("button", { name: "Sign out" })).toBeEnabled();
  });
});

describe("LockScreenButton", () => {
  it("covers the screen and keeps the session, naming whose shift is still running", () => {
    render(<LockScreenButton displayName="Dina Santos" />);
    fireEvent.click(screen.getByRole("button", { name: "Lock screen" }));
    expect(screen.getByTestId("terminal-locked")).toBeInTheDocument();
    expect(screen.getByText("Dina Santos")).toBeInTheDocument();
    // A lock is not a sign-out: nothing was revoked and nobody was sent to the login page.
    expect(logoutCalls()).toHaveLength(0);
    expect(navigation.replace).not.toHaveBeenCalled();
  });

  it("still offers sign-out from the locked screen", async () => {
    render(<LockScreenButton displayName="Dina Santos" />);
    fireEvent.click(screen.getByRole("button", { name: "Lock screen" }));
    fireEvent.click(screen.getByRole("button", { name: "Sign out instead" }));
    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/login"));
    expect(logoutCalls()).toHaveLength(1);
  });
});

describe("RoleHome layout", () => {
  it.each([
    ["cashier", CASHIER_PROFILE],
    ["kitchen", KITCHEN_PROFILE],
  ] as const)("renders the %s home without a sidebar or navigation", (id, profile) => {
    render(<RoleHome id={id} profile={profile} restaurantSlug="demo-diner" />);
    expect(screen.queryByRole("navigation")).not.toBeInTheDocument();
    expect(screen.queryByRole("complementary")).not.toBeInTheDocument();
    expect(screen.getByRole("banner")).toBeInTheDocument();
    expect(screen.getByRole("main")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /menu for/ })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Lock screen" })).toBeInTheDocument();
  });

  it("gives every kitchen tile its own kitchen icon", () => {
    const icons = roleHomeScreen("kitchen", ["KITCHEN"]).tiles.map((tile) => tile.icon);
    expect(icons).toEqual(["kitchen-board", "kitchen-new-orders", "kitchen-preparing"]);
  });
});
