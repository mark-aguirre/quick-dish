import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ACCESS_TOKEN, ADMIN_PROFILE, KITCHEN_PROFILE, REFRESH_TOKEN, sessionCookies, useStaffEnvironment } from "../../test/session-fixtures";
import { RedirectSignal, setRequestCookies } from "../../test/next-mocks";
import LoginPage from "./page";

vi.mock("next/navigation", async () => (await import("../../test/next-mocks")).navigationModule());
vi.mock("next/headers", async () => (await import("../../test/next-mocks")).headersModule());

beforeEach(() => {
  useStaffEnvironment();
  setRequestCookies("");
});
afterEach(() => {
  cleanup();
  vi.unstubAllEnvs();
});

const props = (search: Record<string, string> = {}) => ({ searchParams: Promise.resolve(search) });

describe("Staff sign-in page", () => {
  it("identifies QuickDish and asks for the restaurant code, email and password", async () => {
    const { container } = render(await LoginPage(props()));
    expect(container.querySelector('img[src*="quickdish-icon"]')).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 1, name: "Sign in to QuickDish" })).toBeInTheDocument();
    expect(screen.getByText("STAFF PORTAL")).toBeInTheDocument();
    expect(screen.getByText("Enter your details to open your restaurant workspace.")).toBeInTheDocument();
    expect(screen.getByLabelText(/Restaurant code/)).toBeInTheDocument();
    expect(screen.getByLabelText(/^Email/)).toBeInTheDocument();
    expect(screen.getByLabelText(/^Password/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Sign in" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Create a restaurant account" })).toHaveAttribute("href", "/signup");
    expect(screen.getAllByRole("main")).toHaveLength(1);
  });

  it("prefills the configured local E2E account", async () => {
    vi.stubEnv("QUICKDISH_PROFILE", "local-e2e");
    vi.stubEnv("QUICKDISH_E2E_STAFF_RESTAURANT_CODE", "e2e-a-mwy9yfl5");
    vi.stubEnv("QUICKDISH_E2E_STAFF_EMAIL", "admin-a-mwy9yfl5@quickdish.test");
    vi.stubEnv("QUICKDISH_E2E_STAFF_PASSWORD", "E2e-Password-Only-123!");

    render(await LoginPage(props()));

    expect(screen.getByLabelText(/Restaurant code/)).toHaveValue("e2e-a-mwy9yfl5");
    expect(screen.getByLabelText(/^Email/)).toHaveValue("admin-a-mwy9yfl5@quickdish.test");
    expect(screen.getByLabelText(/^Password/)).toHaveValue("E2e-Password-Only-123!");
  });

  it("shows the ended-session notice only when asked", async () => {
    const { unmount } = render(await LoginPage(props({ session: "ended" })));
    expect(screen.getByRole("status")).toHaveTextContent("Your session ended");
    unmount();
    render(await LoginPage(props({ session: "something-else" })));
    expect(screen.queryByRole("status")).not.toBeInTheDocument();
  });

  it("does not trust a stale or tampered cookie to skip the form", async () => {
    setRequestCookies(sessionCookies(ADMIN_PROFILE, { session: "v1.AAAA.BBBB.CCCC" }));
    render(await LoginPage(props({ session: "ended" })));
    expect(screen.getByLabelText(/^Password/)).toBeInTheDocument();
  });

  it.each([
    [ADMIN_PROFILE, "/order-entry"],
    [KITCHEN_PROFILE, "/home"],
  ])("sends a visitor who is already signed in to their role's first route", async (profile, location) => {
    setRequestCookies(sessionCookies(profile));
    await expect(LoginPage(props())).rejects.toEqual(expect.objectContaining({ location }));
    await expect(LoginPage(props())).rejects.toBeInstanceOf(RedirectSignal);
  });

  it("ships no demo markup at all when the deployment has the demo off", async () => {
    const { container } = render(await LoginPage(props()));

    expect(container.querySelector(".qs-demo-start")).toBeNull();
    expect(screen.queryByText("Admin dashboard")).not.toBeInTheDocument();
    expect(container.innerHTML).not.toContain("/api/auth/demo");
  });

  it("offers only the demo experiences this deployment configured", async () => {
    vi.stubEnv("QUICKDISH_DEMO_LOGIN_ENABLED", "true");
    vi.stubEnv("QUICKDISH_DEMO_VISITOR_EMAIL", "demo-visitor@quickdish.test");
    vi.stubEnv("QUICKDISH_DEMO_VISITOR_PASSWORD", "a-demo-visitor-password");
    vi.stubEnv("QUICKDISH_DEMO_KITCHEN_EMAIL", "demo-kitchen@quickdish.test");
    vi.stubEnv("QUICKDISH_DEMO_KITCHEN_PASSWORD", "a-demo-kitchen-password");

    const { container } = render(await LoginPage(props()));

    // The cashier account is not configured here, so that choice is never rendered rather than rendered broken.
    expect([...container.querySelectorAll(".qs-demo-start__choice")].map((choice) => choice.textContent)).toEqual([
      "Admin dashboardExplore menus, orders, reports, and settings.",
      "Kitchen displayExplore incoming orders and food preparation.",
    ]);
  });

  it("never renders credentials", async () => {
    setRequestCookies(sessionCookies(ADMIN_PROFILE, { session: "v1.AAAA.BBBB.CCCC" }));
    const { container } = render(await LoginPage(props()));
    expect(container.innerHTML).not.toContain(ACCESS_TOKEN);
    expect(container.innerHTML).not.toContain(REFRESH_TOKEN);
  });
});
