import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { DrawerMovementDialog } from "./DrawerMovementDialog";
import { SHIFT_ID, movement } from "./shift-fixtures";

const fetchMock = vi.fn<typeof fetch>();
const onClose = vi.fn();
const onRecorded = vi.fn();
const REQUEST_KEY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const GRANT_TOKEN = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFG";

const json = (body: unknown, status = 201) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const problem = (code: string, status = 403) =>
  Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Refused", status }), { status, headers: { "content-type": "application/problem+json" } }));

function openDialog() {
  return render(<DrawerMovementDialog shiftId={SHIFT_ID} onRecorded={onRecorded} onClose={onClose} />);
}

function bodyOf(call = -1) {
  return JSON.parse(String(fetchMock.mock.calls.at(call)?.[1]?.body)) as Record<string, unknown>;
}

beforeEach(() => {
  fetchMock.mockReset();
  onClose.mockReset();
  onRecorded.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => REQUEST_KEY) });
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("DrawerMovementDialog", () => {
  it("records money out with its reason, and carries the direction rather than a sign", async () => {
    fetchMock.mockReturnValueOnce(json(movement()));
    openDialog();

    fireEvent.change(screen.getByLabelText(/Amount/), { target: { value: "500" } });
    fireEvent.click(screen.getByRole("button", { name: "Record movement" }));

    await waitFor(() => expect(onRecorded).toHaveBeenCalledWith(movement()));
    expect(fetchMock.mock.calls[0][0]).toBe(`/api/shifts/${SHIFT_ID}/cash-movements`);
    expect(bodyOf()).toEqual({
      clientRequestId: REQUEST_KEY,
      kind: "PAID_OUT",
      amountCentavos: 50_000,
      reasonCode: "BANK_DEPOSIT",
      note: null,
    });
  });

  it("will not record a movement of nothing, and asks for a note when the reason is something else", () => {
    openDialog();
    const record = screen.getByRole("button", { name: "Record movement" });

    expect(record).toBeDisabled();

    fireEvent.change(screen.getByLabelText(/Amount/), { target: { value: "0" } });
    expect(record).toBeDisabled();
    expect(screen.getByText("Enter more than zero.")).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText(/Amount/), { target: { value: "500" } });
    expect(record).toBeEnabled();

    fireEvent.change(screen.getByLabelText(/Reason/), { target: { value: "OTHER" } });
    expect(record).toBeDisabled();
    expect(screen.getByText("Say what this movement was for.")).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText(/^Note/), { target: { value: "Paid the fishmonger" } });
    expect(record).toBeEnabled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("asks a manager to approve when the API says the cashier cannot do this alone, then spends the grant once", async () => {
    fetchMock
      .mockReturnValueOnce(problem("override-required"))
      .mockReturnValueOnce(json({ grantId: "44444444-5555-4666-8777-888888888888", permission: "CASH_DRAWER_ADJUST", grantedByDisplayName: "Cris Lim", expiresAt: "2026-03-23T12:35:00Z", token: GRANT_TOKEN }))
      .mockReturnValueOnce(json(movement()));
    openDialog();

    fireEvent.change(screen.getByLabelText(/Amount/), { target: { value: "500" } });
    fireEvent.click(screen.getByRole("button", { name: "Record movement" }));

    await waitFor(() => expect(screen.getByRole("heading", { name: "Ask a manager to approve" })).toBeInTheDocument());
    expect(screen.getByText("Approves one drawer adjustment. The manager signs in here; you stay signed in.")).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText("Manager email"), { target: { value: "lead@casa-verde.test" } });
    fireEvent.change(screen.getByLabelText("Manager password"), { target: { value: "a-manager-password" } });
    fireEvent.click(screen.getByRole("button", { name: "Approve" }));

    await waitFor(() => expect(onRecorded).toHaveBeenCalledWith(movement()));
    expect(bodyOf()).toMatchObject({ managerOverrideToken: GRANT_TOKEN, amountCentavos: 50_000 });
    // The first attempt carried no token at all: a member who holds the permission is never prompted.
    expect(bodyOf(0)).not.toHaveProperty("managerOverrideToken");
  });

  it("explains a drawer that is no longer open rather than retrying", async () => {
    fetchMock.mockReturnValueOnce(problem("shift-not-open", 409));
    openDialog();

    fireEvent.change(screen.getByLabelText(/Amount/), { target: { value: "500" } });
    fireEvent.click(screen.getByRole("button", { name: "Record movement" }));

    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent("No shift is open on this drawer."));
    expect(onRecorded).not.toHaveBeenCalled();
  });
});
