import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SplitPlanDialog } from "./SplitPlanDialog";
import type { StaffTabDetail, StaffTabRound } from "./tabs-view";

const fetchMock = vi.fn<typeof fetch>();
const REQUEST_KEY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const TAB = "55555555-5555-4555-8555-555555555555";
const ROUND_ONE = "11111111-1111-4111-8111-111111111111";
const ROUND_TWO = "22222222-2222-4222-8222-222222222222";
const ADOBO = "33333333-3333-4333-8333-333333333333";
const SISIG = "44444444-4444-4444-8444-444444444444";

const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const problem = (code: string, status = 409) =>
  Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Refused", status }), { status, headers: { "content-type": "application/problem+json" } }));

function line(orderItemId: string, name: string, quantity: number, unitPriceCentavos: number) {
  return {
    orderItemId,
    name,
    quantity,
    unitPriceCentavos,
    note: null,
    lineTotalCentavos: unitPriceCentavos * quantity,
    merchantDiscountCentavos: 0,
    netLineTotalCentavos: unitPriceCentavos * quantity,
    promotionLabel: null,
    bundleLabel: null,
    modifiers: [],
    cancelledQuantity: 0,
  };
}

function round(sequence: number, publicId: string, chairLabel: string | null, lines: StaffTabRound["lines"], overrides: Partial<StaffTabRound> = {}): StaffTabRound {
  return {
    orderId: `9999999${sequence}-9999-4999-8999-999999999999`,
    publicId,
    orderNumber: `A-00${sequence}`,
    roundSequence: sequence,
    chairLabel,
    status: "NEW",
    placedAt: "2026-03-23T12:00:00Z",
    netCentavos: lines.reduce((total, item) => total + item.netLineTotalCentavos, 0),
    lines,
    cancellable: true,
    ...overrides,
  };
}

/** Two seated rounds: Chair 01 ordered two Adobo, Chair 02 one Sisig. */
function detail(overrides: Partial<StaffTabDetail> = {}): StaffTabDetail {
  return {
    id: TAB,
    tabNumber: 7,
    tableLabel: "Table 12",
    status: "OPEN",
    closedReason: null,
    openedAt: "2026-03-23T12:00:00Z",
    closedAt: null,
    flaggedAt: null,
    roundCount: 2,
    shareCount: 0,
    paidShareCount: 0,
    serviceChargeRateBasisPoints: 0,
    serviceChargeCentavos: 0,
    grossCentavos: 70000,
    merchantDiscountCentavos: 0,
    payableCentavos: 70000,
    amountDueCentavos: 70000,
    paidCentavos: 0,
    unpaidCentavos: 0,
    currency: "PHP",
    rounds: [
      round(1, ROUND_ONE, "Chair 01", [line(ADOBO, "Adobo", 2, 20000)]),
      round(2, ROUND_TWO, "Chair 02", [line(SISIG, "Sisig", 1, 30000)]),
    ],
    shares: [],
    split: null,
    ...overrides,
  };
}

function open(tab: StaffTabDetail = detail(), onDone = vi.fn(), onClose = vi.fn()) {
  render(<SplitPlanDialog detail={tab} onClose={onClose} onDone={onDone} />);
  return { onDone, onClose };
}

function bodyOf(call = -1) {
  return JSON.parse(String(fetchMock.mock.calls.at(call)?.[1]?.body)) as Record<string, unknown>;
}

function chooseMode(label: string) {
  fireEvent.click(screen.getByRole("radio", { name: label }));
}

function prepare() {
  fireEvent.click(screen.getByRole("button", { name: "Prepare bill" }));
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => REQUEST_KEY) });
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("preparing a tab's bill at the counter", () => {
  it("names the tab and what it owes, and warns that preparing it stops the ordering", () => {
    open();

    expect(screen.getByRole("dialog", { name: "Prepare the bill" })).toBeInTheDocument();
    expect(screen.getByText("Tab 7 · Table 12 · ₱700.00")).toBeInTheDocument();
    expect(screen.getByText(/stops ordering once the bill is prepared/)).toBeInTheDocument();
  });

  it("sends the whole bill as one share, with the key the dialog opened with and no amount of its own", async () => {
    const { onDone, onClose } = open();
    fetchMock.mockReturnValueOnce(json(detail({ status: "SETTLING" }), 201));

    prepare();

    await waitFor(() => expect(onDone).toHaveBeenCalledOnce());
    expect(String(fetchMock.mock.calls[0]?.[0])).toBe(`/api/tabs/${TAB}/splits`);
    expect(bodyOf()).toEqual({ clientRequestId: REQUEST_KEY, mode: "FULL" });
    expect(onClose).toHaveBeenCalledOnce();
  });

  it("sends an even split with the share count the cashier chose", async () => {
    open();
    chooseMode("Split evenly");
    fireEvent.change(screen.getByLabelText("How many shares?"), { target: { value: "4" } });
    fetchMock.mockReturnValueOnce(json(detail({ status: "SETTLING" }), 201));

    prepare();

    await waitFor(() => expect(fetchMock).toHaveBeenCalledOnce());
    expect(bodyOf()).toEqual({ clientRequestId: REQUEST_KEY, mode: "EVEN", shareCount: 4 });
  });

  it("keeps the share count inside the bounds the API accepts", () => {
    open();
    chooseMode("Split evenly");
    const shares = screen.getByLabelText("How many shares?");

    fireEvent.change(shares, { target: { value: "1" } });
    expect(shares).toHaveValue(2);

    fireEvent.change(shares, { target: { value: "40" } });
    expect(shares).toHaveValue(20);
  });

  it("names each round and line of a by-item split and refuses to send an incomplete assignment", async () => {
    open();
    chooseMode("Split by item");

    // Every unit starts on share 1, which is where the cashier moves them from.
    expect(screen.getByLabelText("Adobo, share 1")).toHaveValue(2);
    expect(screen.getByLabelText("Sisig, share 1")).toHaveValue(1);
    expect(screen.getByRole("rowheader", { name: "Round 1 · Adobo" })).toBeInTheDocument();
    // Share 2 pays for nothing yet, so the plan cannot be sent.
    expect(screen.getByRole("button", { name: "Prepare bill" })).toBeDisabled();
    expect(screen.getByText("Every share has to pay for something. Give each one at least one unit.")).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText("Sisig, share 1"), { target: { value: "0" } });
    expect(screen.getByText("Assign every unit exactly once before the bill can be prepared.")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Prepare bill" })).toBeDisabled();

    fireEvent.change(screen.getByLabelText("Sisig, share 2"), { target: { value: "1" } });
    fetchMock.mockReturnValueOnce(json(detail({ status: "SETTLING" }), 201));

    prepare();

    await waitFor(() => expect(fetchMock).toHaveBeenCalledOnce());
    expect(bodyOf()).toEqual({
      clientRequestId: REQUEST_KEY,
      mode: "ITEMS",
      assignments: [
        { roundPublicId: ROUND_ONE, orderItemId: ADOBO, quantity: 2, shareIndex: 0 },
        { roundPublicId: ROUND_TWO, orderItemId: SISIG, quantity: 1, shareIndex: 1 },
      ],
    });
  });

  it("sends a seat split and names the seats that ordered", async () => {
    open();
    chooseMode("Split by seat");

    expect(screen.getByText("One share per seat that ordered: Chair 01, Chair 02.")).toBeInTheDocument();
    fetchMock.mockReturnValueOnce(json(detail({ status: "SETTLING" }), 201));

    prepare();

    await waitFor(() => expect(fetchMock).toHaveBeenCalledOnce());
    expect(bodyOf()).toEqual({ clientRequestId: REQUEST_KEY, mode: "SEATS" });
  });

  it("refuses a seat split on its own when a round a cashier keyed belongs to no seat", () => {
    open(detail({ rounds: [round(1, ROUND_ONE, null, [line(ADOBO, "Adobo", 2, 20000)])] }));
    chooseMode("Split by seat");

    expect(screen.getByRole("alert")).toHaveTextContent("This tab has a round with no seat, so split it by item or evenly.");
    expect(screen.getByRole("button", { name: "Prepare bill" })).toBeDisabled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("attaches a Senior claim to the share the cashier picked and sends the trimmed identification once", async () => {
    open();
    chooseMode("Split evenly");

    fireEvent.click(screen.getByRole("button", { name: "Add Senior or PWD discount" }));
    fireEvent.click(screen.getByRole("radio", { name: "Senior Citizen" }));
    fireEvent.change(screen.getByLabelText("Full name on the ID"), { target: { value: "  Lola Nena  " } });
    fireEvent.change(screen.getByLabelText(/Senior Citizen ID number/), { target: { value: " SC-000111 " } });
    fireEvent.click(screen.getByRole("checkbox"));
    fireEvent.click(screen.getByRole("button", { name: "Add discount" }));

    expect(screen.getByRole("button", { name: "Senior Citizen discount added" })).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("Which share claims it?"), { target: { value: "1" } });
    fetchMock.mockReturnValueOnce(json(detail({ status: "SETTLING" }), 201));

    prepare();

    await waitFor(() => expect(fetchMock).toHaveBeenCalledOnce());
    const body = bodyOf();
    expect(body.mode).toBe("EVEN");
    expect(body.statutoryClaim).toEqual({
      type: "SENIOR_CITIZEN",
      preference: "BEST",
      consent: { noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0", acknowledged: true },
      customerName: "Lola Nena",
      idType: "NCSC",
      idReference: "SC-000111",
      shareIndex: 1,
    });
  });

  it("offers the seat labels, not share numbers, as the share a seat split's claim belongs to", () => {
    open();
    chooseMode("Split by seat");
    fireEvent.click(screen.getByRole("button", { name: "Add Senior or PWD discount" }));
    fireEvent.click(screen.getByRole("radio", { name: "PWD" }));
    fireEvent.change(screen.getByLabelText("Full name on the ID"), { target: { value: "Mario Cruz" } });
    fireEvent.change(screen.getByLabelText(/PWD ID number/), { target: { value: "PWD-4455" } });
    fireEvent.click(screen.getByRole("checkbox"));
    fireEvent.click(screen.getByRole("button", { name: "Add discount" }));

    const picker = screen.getByLabelText("Which share claims it?");
    expect([...picker.querySelectorAll("option")].map((option) => option.textContent)).toEqual(["Chair 01", "Chair 02"]);
  });

  it("keeps one request key for the whole dialog, so a retry is the replay the API defines", async () => {
    open();
    // The first attempt never reached the server, which is exactly when a cashier taps again.
    fetchMock.mockReturnValueOnce(Promise.reject(new Error("offline")));
    prepare();
    await waitFor(() => expect(screen.getByRole("alert")).toBeInTheDocument());

    fetchMock.mockReturnValueOnce(json(detail({ status: "SETTLING" }), 201));
    prepare();

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
    for (const call of fetchMock.mock.calls) {
      expect(JSON.parse(String(call[1]?.body)).clientRequestId).toBe(REQUEST_KEY);
    }
    expect(vi.mocked(crypto.randomUUID)).toHaveBeenCalledOnce();
  });

  it("will not send a second plan while the first is in flight", async () => {
    let settle: ((value: Response) => void) | undefined;
    open();
    fetchMock.mockReturnValueOnce(new Promise<Response>((resolve) => { settle = resolve; }));

    prepare();

    await waitFor(() => expect(screen.getByRole("button", { name: "Preparing…" })).toBeDisabled());
    fireEvent.click(screen.getByRole("button", { name: "Preparing…" }));
    expect(fetchMock).toHaveBeenCalledOnce();
    settle?.(new Response(JSON.stringify(detail({ status: "SETTLING" })), { status: 201, headers: { "content-type": "application/json" } }));
  });

  it("says a refusal in the console's own words and leaves the plan on the screen", async () => {
    const { onDone, onClose } = open();
    fetchMock.mockReturnValueOnce(problem("tab-split-exists"));

    prepare();

    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent("This bill is already split. Refresh to see the shares."));
    expect(onDone).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByRole("button", { name: "Prepare bill" })).toBeEnabled();
  });

  it("explains an unpriceable assignment rather than showing the backend's 422", async () => {
    // An unprocessable plan carries no problem code of its own, so the console sees the status slug.
    open();
    fetchMock.mockReturnValueOnce(problem("http-422", 422));

    prepare();

    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent("This split can't be priced as asked."));
  });
});
