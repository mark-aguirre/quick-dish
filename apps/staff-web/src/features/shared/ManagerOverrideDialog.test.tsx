import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ManagerOverrideDialog } from "./ManagerOverrideDialog";

const TOKEN = "abcdefghijklmnopqrstuvwxyz0123456789_-ABCDE";
const GRANT = {
  grantId: "4d5e6f70-1111-4222-8333-444455556666",
  permission: "ORDER_REFUND",
  grantedByDisplayName: "Cris Lim",
  expiresAt: "2026-03-15T02:15:00Z",
  token: TOKEN,
};

const fetchMock = vi.fn<typeof fetch>();
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));

function renderDialog(onGranted = vi.fn(), onClose = vi.fn()) {
  render(<ManagerOverrideDialog permission="ORDER_REFUND" action="QD-0042 · Refund ₱250.00" onGranted={onGranted} onClose={onClose} />);
  return { onGranted, onClose };
}

function fillIn(password = "a-manager-password") {
  fireEvent.change(screen.getByLabelText("Manager email"), { target: { value: " Lead@Casa-Verde.test " } });
  fireEvent.change(screen.getByLabelText("Manager password"), { target: { value: password } });
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: () => "11111111-2222-4333-8444-555555555555" });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("ManagerOverrideDialog", () => {
  it("names the act it approves and keeps the password out of the document", () => {
    renderDialog();

    expect(screen.getByRole("heading", { name: "Ask a manager to approve" })).toBeInTheDocument();
    expect(screen.getByText("QD-0042 · Refund ₱250.00")).toBeInTheDocument();
    expect(screen.getByText(/Approves one refund/)).toBeInTheDocument();
    fillIn("a-manager-password");
    expect(screen.getByLabelText("Manager password")).toHaveAttribute("type", "password");
    expect(document.body.textContent).not.toContain("a-manager-password");
  });

  it("asks for a grant on the signed-in terminal and hands the token to its caller", async () => {
    fetchMock.mockResolvedValueOnce(await json(GRANT, 201));
    const { onGranted } = renderDialog();
    fillIn();

    fireEvent.click(screen.getByRole("button", { name: "Approve" }));

    await waitFor(() => expect(onGranted).toHaveBeenCalledWith(TOKEN));
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(String(path)).toBe("/api/overrides");
    expect(JSON.parse(String(init!.body))).toEqual({
      permission: "ORDER_REFUND",
      // Trimmed as typed: the API lowercases before it looks anyone up, so the console does not second-guess it.
      managerEmail: "Lead@Casa-Verde.test",
      managerPassword: "a-manager-password",
      clientRequestId: "11111111-2222-4333-8444-555555555555",
    });
    expect(screen.getByLabelText("Manager password")).toHaveValue("");
  });

  it("explains a wrong credential without naming which half was wrong", async () => {
    fetchMock.mockResolvedValueOnce(await json({ type: "urn:quickdish:problem:invalid-credentials", title: "No." }, 401));
    const { onGranted } = renderDialog();
    fillIn();

    fireEvent.click(screen.getByRole("button", { name: "Approve" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("That email and password don't match a manager here");
    expect(onGranted).not.toHaveBeenCalled();
    expect(screen.getByLabelText("Manager password")).toHaveValue("");
  });

  it("explains a refused approver and a spent budget", async () => {
    fetchMock.mockResolvedValueOnce(await json({ type: "urn:quickdish:problem:forbidden", title: "No." }, 403));
    renderDialog();
    fillIn();
    fireEvent.click(screen.getByRole("button", { name: "Approve" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("That person can't approve this");

    fetchMock.mockResolvedValueOnce(await json({ type: "urn:quickdish:problem:rate-limited", title: "No." }, 429));
    fillIn();
    fireEvent.click(screen.getByRole("button", { name: "Approve" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Too many tries just now");
  });

  it("asks again when the grant comes back without its token", async () => {
    fetchMock.mockResolvedValueOnce(await json({ ...GRANT, token: null }, 200));
    const { onGranted } = renderDialog();
    fillIn();

    fireEvent.click(screen.getByRole("button", { name: "Approve" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("already been used");
    expect(onGranted).not.toHaveBeenCalled();
  });

  it("asks for nothing until both fields are filled in", () => {
    renderDialog();

    expect(screen.getByRole("button", { name: "Approve" })).toBeDisabled();
    fireEvent.change(screen.getByLabelText("Manager email"), { target: { value: "lead@casa-verde.test" } });
    expect(screen.getByRole("button", { name: "Approve" })).toBeDisabled();
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
