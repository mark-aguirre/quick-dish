import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { navigation } from "../test/next-mocks";
import { DemoBanner } from "./DemoBanner";

vi.mock("next/navigation", async () => (await import("../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  navigation.replace.mockReset();
  navigation.refresh.mockReset();
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("the demo banner", () => {
  it("keeps the read-only status and exit paths visible without explanatory copy", () => {
    render(<DemoBanner />);

    expect(screen.getByText("Demo mode")).toBeInTheDocument();
    expect(screen.getByText("Read-only")).toBeInTheDocument();
    expect(screen.queryByText(/sample data/i)).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Create account" })).toHaveAttribute("href", "/signup");
    expect(screen.getByRole("button", { name: "Sign out" })).toBeEnabled();
  });

  it("signs out through the existing route and returns to login", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    render(<DemoBanner />);

    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));

    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/login"));
    expect(navigation.refresh).toHaveBeenCalledOnce();
    expect(fetchMock).toHaveBeenCalledWith("/api/auth/logout", { method: "POST", credentials: "same-origin" });
  });

  it("shows a disabled busy action while sign-out is pending", async () => {
    fetchMock.mockReturnValueOnce(new Promise<Response>(() => undefined));
    render(<DemoBanner />);

    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));

    const action = await screen.findByRole("button", { name: "Signing out" });
    expect(action).toBeDisabled();
    expect(action).toHaveAttribute("aria-busy", "true");
  });

  it("restores sign-out and announces a failed request", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 503 }));
    render(<DemoBanner />);

    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't sign out. Check your connection and try again.");
    expect(screen.getByRole("button", { name: "Sign out" })).toBeEnabled();
  });
});
