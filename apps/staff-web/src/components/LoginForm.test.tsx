import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { navigation } from "../test/next-mocks";
import { LoginForm } from "./LoginForm";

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

function fill(slug = "Casa-Verde", email = "owner@casa-verde.test", password = "correct horse") {
  fireEvent.change(screen.getByLabelText(/Restaurant code/), { target: { value: slug } });
  fireEvent.change(screen.getByLabelText(/^Email/), { target: { value: email } });
  fireEvent.change(screen.getByLabelText(/^Password/), { target: { value: password } });
}

const submit = () => fireEvent.click(screen.getByRole("button", { name: "Sign in" }));

describe("LoginForm", () => {
  it("labels the three fields with the right input behaviour and never posts through the URL", () => {
    const { container } = render(<LoginForm />);
    const slug = screen.getByLabelText(/Restaurant code/);
    expect(slug).toHaveAttribute("autocapitalize", "none");
    expect(slug).toHaveAttribute("spellcheck", "false");
    expect(slug).toBeRequired();
    expect(screen.getByLabelText(/^Email/)).toHaveAttribute("type", "email");
    expect(screen.getByLabelText(/^Email/)).toHaveAttribute("autocomplete", "username");
    expect(screen.getByLabelText(/^Password/)).toHaveAttribute("type", "password");
    expect(screen.getByLabelText(/^Password/)).toHaveAttribute("autocomplete", "current-password");
    expect(container.querySelector("form")).toHaveAttribute("method", "post");
  });

  it("guides each field with a placeholder", () => {
    render(<LoginForm />);
    expect(screen.getByLabelText(/Restaurant code/)).toHaveAttribute("placeholder", "e.g. casa-verde");
    expect(screen.getByLabelText(/^Email/)).toHaveAttribute("placeholder", "you@restaurant.com");
    expect(screen.getByLabelText(/^Password/)).toHaveAttribute("placeholder", "Enter your password");
  });

  it("reveals and hides the password from a labelled toggle without touching the value", () => {
    render(<LoginForm />);
    const password = screen.getByLabelText(/^Password/);
    fireEvent.change(password, { target: { value: "correct horse" } });
    const toggle = screen.getByRole("button", { name: "Show password" });
    expect(toggle).toHaveAttribute("aria-pressed", "false");
    expect(password).toHaveAttribute("type", "password");

    fireEvent.click(toggle);

    expect(screen.getByLabelText(/^Password/)).toHaveAttribute("type", "text");
    const hide = screen.getByRole("button", { name: "Hide password" });
    expect(hide).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByLabelText(/^Password/)).toHaveValue("correct horse");

    fireEvent.click(hide);

    expect(screen.getByLabelText(/^Password/)).toHaveAttribute("type", "password");
  });

  it("prefills local E2E defaults without writing them to storage", () => {
    render(<LoginForm initialValues={{ restaurantSlug: "e2e-a-mwy9yfl5", email: "admin-a-mwy9yfl5@quickdish.test", password: "E2e-Password-Only-123!" }} />);

    expect(screen.getByLabelText(/Restaurant code/)).toHaveValue("e2e-a-mwy9yfl5");
    expect(screen.getByLabelText(/^Email/)).toHaveValue("admin-a-mwy9yfl5@quickdish.test");
    expect(screen.getByLabelText(/^Password/)).toHaveValue("E2e-Password-Only-123!");
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });

  it("posts the credentials once to the same-origin BFF and goes to the role home", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    render(<LoginForm />);
    fill();
    submit();

    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/"));
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe("/api/auth/login");
    expect(init).toMatchObject({ method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/json" } });
    expect(JSON.parse(String(init?.body))).toEqual({ restaurantSlug: "Casa-Verde", email: "owner@casa-verde.test", password: "correct horse" });
    expect(navigation.refresh).toHaveBeenCalled();
  });

  it("keeps nothing in browser storage", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    render(<LoginForm />);
    fill();
    submit();
    await waitFor(() => expect(navigation.replace).toHaveBeenCalled());
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });

  it("shows a busy state and ignores a second submit while signing in", async () => {
    let finish!: (response: Response) => void;
    fetchMock.mockReturnValueOnce(new Promise<Response>((resolve) => (finish = resolve)));
    render(<LoginForm />);
    fill();
    submit();
    const button = await screen.findByRole("button", { name: "Signing in..." });
    expect(button).toHaveAttribute("aria-busy", "true");
    fireEvent.click(button);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    finish(new Response(null, { status: 204 }));
    await waitFor(() => expect(navigation.replace).toHaveBeenCalled());
  });

  it("validates before sending, names each missing field and focuses the first", () => {
    render(<LoginForm />);
    submit();
    expect(fetchMock).not.toHaveBeenCalled();
    expect(screen.getByLabelText(/Restaurant code/)).toHaveAccessibleDescription(/Enter your restaurant code/);
    expect(screen.getByLabelText(/^Email/)).toHaveAccessibleDescription(/Enter your email address/);
    expect(screen.getByLabelText(/^Password/)).toHaveAccessibleDescription(/Enter your password/);
    expect(screen.getByLabelText(/Restaurant code/)).toHaveFocus();
    expect(screen.getByLabelText(/Restaurant code/)).toBeInvalid();
  });

  it.each([
    [401, "We couldn't sign you in. Check the restaurant code, email and password, then try again."],
    [429, "Too many sign-in attempts. Wait a few minutes, then try again."],
    [403, "Sign-in couldn't be completed from this page. Reload it and try again."],
    [502, "Sign-in is unavailable right now. Try again in a moment."],
    [503, "Sign-in is unavailable right now. Try again in a moment."],
  ])("explains a %i answer in the product's words, keeps the input and moves focus to the message", async (status, message) => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ title: "backend text that must not show" }), { status, headers: { "Content-Type": "application/problem+json" } }));
    render(<LoginForm />);
    fill();
    submit();
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(message);
    expect(alert).not.toHaveTextContent("backend text");
    await waitFor(() => expect(alert).toHaveFocus());
    expect(screen.getByLabelText(/^Password/)).toHaveValue("correct horse");
    expect(screen.getByRole("button", { name: "Sign in" })).not.toHaveAttribute("aria-busy", "true");
    expect(navigation.replace).not.toHaveBeenCalled();
  });

  it("explains a network failure", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("Failed to fetch"));
    render(<LoginForm />);
    fill();
    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent("Sign-in is unavailable right now. Try again in a moment.");
  });

  it("announces an ended session politely", () => {
    render(<LoginForm sessionEnded />);
    expect(screen.getByRole("status")).toHaveTextContent("Your session ended. Sign in again to continue.");
  });

  it("carries the typed restaurant code to the forgot-password page so it is not typed twice", () => {
    render(<LoginForm />);
    const forgot = () => screen.getByRole("link", { name: "Forgot password?" });

    expect(forgot()).toHaveAttribute("href", "/forgot-password");

    fireEvent.change(screen.getByLabelText(/Restaurant code/), { target: { value: "  Casa-Verde " } });
    expect(forgot()).toHaveAttribute("href", "/forgot-password?code=Casa-Verde");

    fireEvent.change(screen.getByLabelText(/Restaurant code/), { target: { value: "casa verde&next=/x" } });
    expect(forgot()).toHaveAttribute("href", "/forgot-password?code=casa%20verde%26next%3D%2Fx");
  });

  it("renders the confirmation the page a mailed link finished on asked for", () => {
    render(<LoginForm confirmation="Your password is set. Sign in to get started." />);

    expect(screen.getByRole("status")).toHaveTextContent("Your password is set. Sign in to get started.");
    expect(screen.queryByRole("alert")).toBeNull();
  });

  it("shows an ended session and a confirmation together without one hiding the other", () => {
    render(<LoginForm sessionEnded confirmation="Your password is changed. Sign in again." />);

    const notices = screen.getAllByRole("status").map((node) => node.textContent);
    expect(notices).toEqual([
      "Your session ended. Sign in again to continue.",
      "Your password is changed. Sign in again.",
    ]);
  });
});
