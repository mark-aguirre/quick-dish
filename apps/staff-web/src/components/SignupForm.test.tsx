import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { navigation } from "../test/next-mocks";
import { SignupForm } from "./SignupForm";

vi.mock("next/navigation", async () => (await import("../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();

beforeEach(() => {
  navigation.replace.mockReset();
  navigation.refresh.mockReset();
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  localStorage.clear();
  sessionStorage.clear();
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function fill(values: Partial<Record<"restaurantName" | "restaurantSlug" | "displayName" | "email" | "password" | "confirmPassword", string>> = {}) {
  const complete = {
    restaurantName: "Casa Verde",
    restaurantSlug: "casa-verde",
    displayName: "Ana Reyes",
    email: "owner@casa-verde.test",
    password: "correct horse battery staple",
    confirmPassword: "correct horse battery staple",
    ...values,
  };
  fireEvent.change(screen.getByLabelText(/^Restaurant name/), { target: { value: complete.restaurantName } });
  fireEvent.change(screen.getByLabelText(/^Restaurant code/), { target: { value: complete.restaurantSlug } });
  fireEvent.change(screen.getByLabelText(/^Your name/), { target: { value: complete.displayName } });
  fireEvent.change(screen.getByLabelText(/^Work email/), { target: { value: complete.email } });
  fireEvent.change(screen.getByLabelText(/^Password/), { target: { value: complete.password } });
  fireEvent.change(screen.getByLabelText(/^Confirm password/), { target: { value: complete.confirmPassword } });
}

const submit = () => fireEvent.click(screen.getByRole("button", { name: "Create restaurant" }));

describe("SignupForm", () => {
  it("groups and labels the restaurant and administrator details with appropriate autocomplete", () => {
    const { container } = render(<SignupForm />);

    expect(within(screen.getByRole("group", { name: "Restaurant details" })).getByLabelText(/^Restaurant name/)).toHaveAttribute("autocomplete", "organization");
    expect(screen.getByLabelText(/^Restaurant code/)).toHaveAttribute("autocapitalize", "none");
    expect(screen.getByLabelText(/^Your name/)).toHaveAttribute("autocomplete", "name");
    expect(screen.getByLabelText(/^Work email/)).toHaveAttribute("autocomplete", "email");
    expect(screen.getByLabelText(/^Password/)).toHaveAttribute("autocomplete", "new-password");
    expect(screen.getByLabelText(/^Confirm password/)).toHaveAttribute("autocomplete", "new-password");
    expect(container.querySelector("form")).toHaveAttribute("method", "post");
  });

  it("posts signup details once, omits confirmation, stores nothing, and enters the console", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    render(<SignupForm />);
    fill();
    submit();

    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/"));
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(fetchMock.mock.calls[0][0]).toBe("/api/auth/signup");
    expect(fetchMock.mock.calls[0][1]).toMatchObject({ method: "POST", credentials: "same-origin" });
    const { idempotencyKey, ...details } = JSON.parse(String(fetchMock.mock.calls[0][1]?.body));
    expect(details).toEqual({
      restaurantName: "Casa Verde",
      restaurantSlug: "casa-verde",
      displayName: "Ana Reyes",
      email: "owner@casa-verde.test",
      password: "correct horse battery staple",
    });
    expect(idempotencyKey).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    expect(navigation.refresh).toHaveBeenCalled();
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });

  it("names missing fields and focuses the first one before sending", () => {
    render(<SignupForm />);
    submit();

    expect(fetchMock).not.toHaveBeenCalled();
    expect(screen.getByLabelText(/^Restaurant name/)).toHaveAccessibleDescription(/Enter your restaurant name/);
    expect(screen.getByLabelText(/^Restaurant code/)).toHaveAccessibleDescription(/Enter a restaurant code/);
    expect(screen.getByLabelText(/^Work email/)).toHaveAccessibleDescription(/Enter your email address/);
    expect(screen.getByLabelText(/^Restaurant name/)).toHaveFocus();
    expect(screen.getByLabelText(/^Restaurant name/)).toBeInvalid();
  });

  it("rejects an invalid code, short password, and mismatched confirmation", () => {
    render(<SignupForm />);
    fill({ restaurantSlug: "-bad code", password: "short", confirmPassword: "different password" });
    submit();

    expect(fetchMock).not.toHaveBeenCalled();
    expect(screen.getByLabelText(/^Restaurant code/)).toHaveAccessibleDescription(/letters, numbers and single hyphens/);
    expect(screen.getByLabelText(/^Password/)).toHaveAccessibleDescription(/at least 12 characters/);
    expect(screen.getByLabelText(/^Confirm password/)).toHaveAccessibleDescription(/Passwords must match/);
    expect(screen.getByLabelText(/^Restaurant code/)).toHaveFocus();
  });

  it("reuses an idempotency key for an unchanged retry and rotates it after an edit", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("connection lost"));
    render(<SignupForm />);
    fill();
    submit();
    await screen.findByRole("alert");
    const first = JSON.parse(String(fetchMock.mock.calls[0][1]?.body)).idempotencyKey;

    fetchMock.mockResolvedValueOnce(new Response("{}", { status: 502 }));
    submit();
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
    const second = JSON.parse(String(fetchMock.mock.calls[1][1]?.body)).idempotencyKey;

    fireEvent.change(screen.getByLabelText(/^Restaurant name/), { target: { value: "Casa Verde Updated" } });
    fetchMock.mockResolvedValueOnce(new Response("{}", { status: 502 }));
    submit();
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(3));
    const third = JSON.parse(String(fetchMock.mock.calls[2][1]?.body)).idempotencyKey;

    expect(first).toMatch(/^[0-9a-f-]{36}$/);
    expect(second).toBe(first);
    expect(third).not.toBe(first);
  });

  it("shows a busy state and ignores a second submit", async () => {
    let finish!: (response: Response) => void;
    fetchMock.mockReturnValueOnce(new Promise<Response>((resolve) => (finish = resolve)));
    render(<SignupForm />);
    fill();
    submit();

    const button = await screen.findByRole("button", { name: "Creating restaurant" });
    expect(button).toHaveAttribute("aria-busy", "true");
    fireEvent.click(button);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    finish(new Response(null, { status: 204 }));
    await waitFor(() => expect(navigation.replace).toHaveBeenCalled());
  });

  it.each([
    [400, "Check your details and try again."],
    [409, "That restaurant code is already in use. Choose another code or sign in."],
    [429, "Too many signup attempts. Wait a while, then try again."],
    [502, "Signup is unavailable right now. Try again in a moment."],
    [503, "Signup is unavailable right now. Try again in a moment."],
  ])("explains a %i response without showing backend text and focuses the alert", async (status, message) => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ title: "backend secret" }), {
      status,
      headers: { "Content-Type": "application/problem+json" },
    }));
    render(<SignupForm />);
    fill();
    submit();

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(message);
    expect(alert).not.toHaveTextContent("backend secret");
    await waitFor(() => expect(alert).toHaveFocus());
    expect(screen.getByLabelText(/^Password/)).toHaveValue("correct horse battery staple");
    expect(navigation.replace).not.toHaveBeenCalled();
  });

  it("explains a network failure and keeps the entered details", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("Failed to fetch"));
    render(<SignupForm />);
    fill();
    submit();

    expect(await screen.findByRole("alert")).toHaveTextContent("Signup is unavailable right now. Try again in a moment.");
    expect(screen.getByLabelText(/^Restaurant name/)).toHaveValue("Casa Verde");
  });
});
