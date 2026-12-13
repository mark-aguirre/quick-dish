import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import InvitePage from "../app/invite/page";
import ResetPasswordPage from "../app/reset-password/page";
import { navigation } from "../test/next-mocks";
import { SetPasswordForm } from "./SetPasswordForm";

vi.mock("next/navigation", async () => (await import("../test/next-mocks")).navigationModule());

const fetchMock = vi.fn<typeof fetch>();
const TOKEN = "A".repeat(43);
const PASSWORD = "a brand new passphrase";
const INVALID_LINK = "This invitation link is invalid or has expired. Ask an administrator to send a new one.";

function atLink(query: string) {
  window.history.replaceState(null, "", `/invite${query}`);
}

function renderInviteForm() {
  return render(
    <SetPasswordForm
      endpoint="/api/auth/invitation/accept"
      nextFlag="welcome"
      submitLabel="Set password"
      invalidLinkMessage={INVALID_LINK}
    />,
  );
}

function fill(password = PASSWORD, confirmation = password) {
  fireEvent.change(screen.getByLabelText(/New password/), { target: { value: password } });
  fireEvent.change(screen.getByLabelText(/Confirm password/), { target: { value: confirmation } });
}

const submit = (label = "Set password") => fireEvent.click(screen.getByRole("button", { name: label }));

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  navigation.replace.mockReset();
  navigation.refresh.mockReset();
  localStorage.clear();
  sessionStorage.clear();
  atLink(`?code=casa-verde&token=${TOKEN}`);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("the set-password form", () => {
  it("takes the token out of the address bar before anything else happens on the page", async () => {
    renderInviteForm();

    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());
    expect(window.location.search).toBe("?code=casa-verde");
    expect(window.location.href).not.toContain(TOKEN);
    expect(document.body.innerHTML).not.toContain(TOKEN);
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });

  it("posts the link's token with the chosen password and lands on the sign-in form", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    renderInviteForm();
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit();

    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/login?code=casa-verde&welcome=1"));
    expect(navigation.refresh).toHaveBeenCalled();
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(path).toBe("/api/auth/invitation/accept");
    expect(init).toMatchObject({ method: "POST", credentials: "same-origin" });
    expect(JSON.parse(String(init?.body)))
      .toEqual({ restaurantSlug: "casa-verde", token: TOKEN, password: PASSWORD });
  });

  it("sends the reset page's own flag and endpoint", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    render(
      <SetPasswordForm
        endpoint="/api/auth/password-reset/confirm"
        nextFlag="reset"
        submitLabel="Save password"
        invalidLinkMessage="This reset link is invalid or has expired. Ask for a new one."
      />,
    );
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit("Save password");

    await waitFor(() => expect(navigation.replace).toHaveBeenCalledWith("/login?code=casa-verde&reset=1"));
    expect(String(fetchMock.mock.calls[0]![0])).toBe("/api/auth/password-reset/confirm");
  });

  it("catches a mismatched confirmation in the browser", async () => {
    renderInviteForm();
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill(PASSWORD, "a different passphrase");
    submit();

    expect(screen.getByLabelText(/New password/)).toHaveAccessibleDescription(/Both passwords must match/);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("catches a short password in the browser", async () => {
    renderInviteForm();
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill("01234567890");
    submit();

    expect(screen.getByLabelText(/New password/))
      .toHaveAccessibleDescription(/Use a password of at least 12 characters/);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ["no code", `?token=${TOKEN}`],
    ["no token", "?code=casa-verde"],
    ["a token of the wrong shape", `?code=casa-verde&token=${"A".repeat(42)}`],
    ["nothing at all", ""],
  ])("refuses to collect a password when the link has %s", async (_name, query) => {
    atLink(query);

    renderInviteForm();

    expect(await screen.findByRole("alert")).toHaveTextContent(INVALID_LINK);
    expect(screen.getByLabelText(/New password/)).toBeDisabled();
    expect(screen.getByRole("button", { name: "Set password" })).toBeDisabled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("shows the one fixed message when the server refuses the link, and stops offering the form", async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ title: "backend text" }), {
      status: 401,
      headers: { "Content-Type": "application/problem+json" },
    }));
    renderInviteForm();
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit();

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(INVALID_LINK);
    expect(alert).not.toHaveTextContent("backend text");
    await waitFor(() => expect(alert).toHaveFocus());
    expect(screen.getByRole("button", { name: "Set password" })).toBeDisabled();
  });

  it("asks for a longer password when the server refuses the one chosen", async () => {
    fetchMock.mockResolvedValueOnce(new Response("{}", { status: 400, headers: { "Content-Type": "application/problem+json" } }));
    renderInviteForm();
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit();

    await waitFor(() => expect(screen.getByLabelText(/New password/))
      .toHaveAccessibleDescription(/Use a password of at least 12 characters/));
    expect(screen.getByRole("button", { name: "Set password" })).toBeEnabled();
    expect(navigation.replace).not.toHaveBeenCalled();
  });

  it.each([
    [429, "Too many attempts. Wait a few minutes, then try again."],
    [502, "We couldn't save your password right now. Try again in a moment."],
    [503, "We couldn't save your password right now. Try again in a moment."],
  ])("explains a %i answer in the product's words", async (status, message) => {
    fetchMock.mockResolvedValueOnce(new Response("{}", { status, headers: { "Content-Type": "application/problem+json" } }));
    renderInviteForm();
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit();

    expect(await screen.findByRole("alert")).toHaveTextContent(message);
    expect(navigation.replace).not.toHaveBeenCalled();
  });

  it("explains a network failure", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("Failed to fetch"));
    renderInviteForm();
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit();

    expect(await screen.findByRole("alert"))
      .toHaveTextContent("We couldn't save your password right now. Try again in a moment.");
  });

  it("ignores a second submit while the first is in flight", async () => {
    let finish!: (response: Response) => void;
    fetchMock.mockReturnValueOnce(new Promise<Response>((resolve) => (finish = resolve)));
    renderInviteForm();
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit();
    const busy = await screen.findByRole("button", { name: "Saving" });
    fireEvent.click(busy);

    expect(fetchMock).toHaveBeenCalledTimes(1);
    finish(new Response(null, { status: 204 }));
    await waitFor(() => expect(navigation.replace).toHaveBeenCalled());
  });

  it("keeps the password out of browser storage and out of the address bar", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    renderInviteForm();
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit();

    await waitFor(() => expect(navigation.replace).toHaveBeenCalled());
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
    expect(window.location.href).not.toContain(PASSWORD);
    expect(navigation.replace.mock.calls.flat().join(" ")).not.toContain(PASSWORD);
  });

  it("uses new-password autocomplete on both fields so no manager offers the old one", async () => {
    renderInviteForm();

    expect(screen.getByLabelText(/New password/)).toHaveAttribute("autocomplete", "new-password");
    expect(screen.getByLabelText(/Confirm password/)).toHaveAttribute("autocomplete", "new-password");
    expect(screen.getByLabelText(/New password/)).toHaveAttribute("type", "password");
    expect(screen.getByLabelText(/Confirm password/)).toHaveAttribute("type", "password");
  });
});

describe("the two pages that carry the form", () => {
  it("sends an invited person to the accept route and tells them what they are joining", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    render(<InvitePage />);
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit();

    await waitFor(() => expect(String(fetchMock.mock.calls[0]![0])).toBe("/api/auth/invitation/accept"));
    expect(screen.getByRole("heading", { level: 1, name: "Set your password" })).toBeInTheDocument();
    expect(navigation.replace).toHaveBeenCalledWith("/login?code=casa-verde&welcome=1");
  });

  it("sends someone with a reset link to the confirm route and says it ends their other sessions", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    render(<ResetPasswordPage />);
    await waitFor(() => expect(screen.getByLabelText(/New password/)).toBeEnabled());

    fill();
    submit("Save password");

    await waitFor(() => expect(String(fetchMock.mock.calls[0]![0])).toBe("/api/auth/password-reset/confirm"));
    expect(screen.getByRole("heading", { level: 1, name: "Choose a new password" })).toBeInTheDocument();
    expect(screen.getByText("Saving it signs you out everywhere else.")).toBeInTheDocument();
    expect(navigation.replace).toHaveBeenCalledWith("/login?code=casa-verde&reset=1");
  });
});
