import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ForgotPasswordForm } from "./ForgotPasswordForm";

const fetchMock = vi.fn<typeof fetch>();
const CONFIRMATION = "If that account exists, we've sent a reset link. Check your email.";

function fill(code = "Casa-Verde", email = "cook@casa-verde.test") {
  fireEvent.change(screen.getByLabelText(/Restaurant code/), { target: { value: code } });
  fireEvent.change(screen.getByLabelText(/^Email/), { target: { value: email } });
}

const submit = () => fireEvent.click(screen.getByRole("button", { name: "Send reset link" }));

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("the forgot-password form", () => {
  it("carries over the restaurant code the sign-in form already had", () => {
    render(<ForgotPasswordForm initialCode="casa-verde" />);

    expect(screen.getByLabelText(/Restaurant code/)).toHaveValue("casa-verde");
  });

  it("posts the trimmed pair to the same-origin route once", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 202 }));
    render(<ForgotPasswordForm />);

    fill("  Casa-Verde  ", "  cook@casa-verde.test ");
    submit();

    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent(CONFIRMATION));
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(path).toBe("/api/auth/password-reset");
    expect(init).toMatchObject({ method: "POST", credentials: "same-origin" });
    expect(JSON.parse(String(init?.body)))
      .toEqual({ restaurantSlug: "Casa-Verde", email: "cook@casa-verde.test" });
  });

  it.each([202, 204, 200])("shows the same confirmation whatever the backend answered (%i)", async (status) => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status }));
    render(<ForgotPasswordForm />);

    fill();
    submit();

    expect(await screen.findByRole("status")).toHaveTextContent(CONFIRMATION);
    expect(screen.queryByLabelText(/^Email/)).toBeNull();
  });

  it("names each missing field without sending anything", () => {
    render(<ForgotPasswordForm />);

    submit();

    expect(screen.getByLabelText(/Restaurant code/)).toHaveAccessibleDescription(/Enter your restaurant code/);
    expect(screen.getByLabelText(/^Email/)).toHaveAccessibleDescription(/Enter your email address/);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("explains a throttled request and keeps the form open", async () => {
    fetchMock.mockResolvedValueOnce(new Response("{}", {
      status: 429,
      headers: { "Content-Type": "application/problem+json", "Retry-After": "600" },
    }));
    render(<ForgotPasswordForm />);

    fill();
    submit();

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Too many reset requests. Wait a few minutes, then try again.");
    await waitFor(() => expect(alert).toHaveFocus());
    expect(screen.getByLabelText(/^Email/)).toHaveValue("cook@casa-verde.test");
  });

  it.each([400, 502, 503])("explains a %i answer without backend prose", async (status) => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ title: "backend text that must not show" }), {
      status,
      headers: { "Content-Type": "application/problem+json" },
    }));
    render(<ForgotPasswordForm />);

    fill();
    submit();

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Password reset is unavailable right now. Try again in a moment.");
    expect(alert).not.toHaveTextContent("backend text");
  });

  it("explains a network failure", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("Failed to fetch"));
    render(<ForgotPasswordForm />);

    fill();
    submit();

    expect(await screen.findByRole("alert"))
      .toHaveTextContent("Password reset is unavailable right now. Try again in a moment.");
  });

  it("ignores a second submit while the first is in flight", async () => {
    let finish!: (response: Response) => void;
    fetchMock.mockReturnValueOnce(new Promise<Response>((resolve) => (finish = resolve)));
    render(<ForgotPasswordForm />);

    fill();
    submit();
    const busy = await screen.findByRole("button", { name: "Sending" });
    fireEvent.click(busy);

    expect(fetchMock).toHaveBeenCalledTimes(1);
    finish(new Response(null, { status: 202 }));
    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent(CONFIRMATION));
  });

  it("keeps the address it was given out of browser storage", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 202 }));
    render(<ForgotPasswordForm />);

    fill();
    submit();

    await waitFor(() => expect(screen.getByRole("status")).toBeInTheDocument());
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });

  it("asks for the code and the address with input behaviour that suits them", () => {
    render(<ForgotPasswordForm />);

    const code = screen.getByLabelText(/Restaurant code/);
    expect(code).toHaveAttribute("autocapitalize", "none");
    expect(code).toHaveAttribute("spellcheck", "false");
    expect(code).toBeRequired();
    expect(screen.getByLabelText(/^Email/)).toHaveAttribute("type", "email");
    expect(screen.getByLabelText(/^Email/)).toHaveAttribute("autocomplete", "username");
  });
});
