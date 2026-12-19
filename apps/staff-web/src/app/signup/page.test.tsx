import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ACCESS_TOKEN, ADMIN_PROFILE, REFRESH_TOKEN, sessionCookies, useStaffEnvironment } from "../../test/session-fixtures";
import { RedirectSignal, setRequestCookies } from "../../test/next-mocks";
import SignupPage from "./page";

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

describe("Restaurant signup page", () => {
  it("explains the setup, renders the signup form, and links back to sign in", async () => {
    const { container } = render(await SignupPage());

    expect(container.querySelector('img[src="/assets/quickdish/brand/quickdish-mascot.webp"]')).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 1, name: "Create your QuickDish restaurant" })).toBeInTheDocument();
    expect(screen.getByText(/restaurant and administrator account/i)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Create restaurant" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Sign in" })).toHaveAttribute("href", "/login");
    expect(screen.getAllByRole("main")).toHaveLength(1);
  });

  it("redirects a signed-in administrator to the console", async () => {
    setRequestCookies(sessionCookies(ADMIN_PROFILE));
    await expect(SignupPage()).rejects.toEqual(expect.objectContaining({ location: "/order-entry" }));
    await expect(SignupPage()).rejects.toBeInstanceOf(RedirectSignal);
  });

  it("never renders session credentials", async () => {
    setRequestCookies(sessionCookies(ADMIN_PROFILE, { session: "v1.AAAA.BBBB.CCCC" }));
    const { container } = render(await SignupPage());
    expect(container.innerHTML).not.toContain(ACCESS_TOKEN);
    expect(container.innerHTML).not.toContain(REFRESH_TOKEN);
  });
});
